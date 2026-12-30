package com.mini.drivelog.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.Manifest
import android.content.pm.PackageManager
import android.webkit.GeolocationPermissions
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import com.mini.drivelog.data.LocalDashboardApi
import java.io.ByteArrayInputStream

/** 자동 테스트가 화면 내용을 읽을 수 있게 열어 둔 참조 (앱 동작에는 쓰지 않는다) */
object DashboardDebug {
    @Volatile var webView: WebView? = null
    val consoleErrors: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
}

/**
 * PC 앱의 주행 기록 화면(index.html)을 폰 안에서 그대로 띄운다.
 * 주소: https://appassets.androidplatform.net/assets/dashboard/index.html (폰 밖으로 나가지 않음)
 * api/... 요청은 LocalDashboardApi가 폰 안 기록으로 대답한다.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun DashboardScreen(onOpenSettings: () -> Unit) {
    val context = LocalContext.current
    // 상세/실시간 화면(주소에 #)에서는 설정 버튼을 숨겨 내용을 가리지 않게
    var inDetail by remember { mutableStateOf(false) }
    // 목록을 내려 볼 때도 설정 버튼이 거리 숫자를 가리지 않게, 맨 위에 있을 때만 보인다
    var atTop by remember { mutableStateOf(true) }
    // 길찾기: 지도 앱을 아직 안 골랐을 때 물어볼 요청
    var askRoute by remember { mutableStateOf<RouteReq?>(null) }
    // 실시간 지도에 '내 위치'를 그리려면 폰 위치 권한이 필요 (위치는 이 화면에서만 쓰고 어디에도 보내지 않음)
    val geo = remember { arrayOfNulls<Pair<String, GeolocationPermissions.Callback>>(1) }
    val locLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        val ok = res.values.any { it }
        geo[0]?.let { (origin, cb) -> cb.invoke(origin, ok, false) }
        geo[0] = null
    }
    val webView = remember {
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/dashboard/api/") { path ->
                val json = runCatching { LocalDashboardApi.handle(context, path.trimEnd('/')) }
                    .onFailure { Log.e("Dashboard", "api $path", it) }.getOrNull()
                if (json == null) WebResourceResponse("application/json", "utf-8", 404, "Not Found",
                    mapOf("Cache-Control" to "no-store"), ByteArrayInputStream("""{"error":"not found"}""".toByteArray()))
                else WebResourceResponse("application/json", "utf-8", 200, "OK",
                    mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(json.toByteArray()))
            }
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
            .build()
        WebView(context).apply {
            // 크기를 안 정하면 웹 화면의 높이 단위(vh)가 0으로 계산돼 지도가 커지지 않는다
            layoutParams = android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true // 층 기록·재생 설정 저장 (localStorage)
            settings.setGeolocationEnabled(true)
            setOnScrollChangeListener { _, _, y, _, _ -> atTop = y < 60 }
            webViewClient = object : WebViewClient() {
                override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                    inDetail = url?.contains('#') == true
                }
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    loader.shouldInterceptRequest(request.url)

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val u = request.url
                    if (u.host == "appassets.androidplatform.net") return false
                    if (u.scheme == RouteApp.SCHEME) {
                        val r = RouteApp.parse(u) ?: return true
                        val apps = RouteApp.installedApps(context)
                        val app = RouteApp.choose(com.mini.drivelog.data.Prefs.routeApp, apps)
                        when {
                            apps.isEmpty() -> android.widget.Toast.makeText(context, "네이버지도나 카카오맵 앱이 없어서 길찾기를 열 수 없어요", android.widget.Toast.LENGTH_LONG).show()
                            app == null -> askRoute = r
                            else -> app.open(context, r)
                        }
                        return true
                    }
                    // 카카오맵 링크는 크롬 대신 카카오맵 앱으로 바로 연다 (앱이 없으면 웹으로)
                    val app = kakaoMapAppUri(u) ?: naverMapAppUri(u)
                    if (app != null) {
                        val opened = runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, app).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }.isSuccess
                        if (opened) return true
                    }
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, u)) }
                    return true
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                    val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                    if (granted) { callback.invoke(origin, true, false); return }
                    geo[0] = origin to callback
                    locLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                }
                override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                    if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                        DashboardDebug.consoleErrors += "${m.message()} @${m.sourceId()}:${m.lineNumber()}"
                    }
                    Log.d("DashJS", "${m.messageLevel()}: ${m.message()}")
                    return true
                }
            }
            loadUrl("https://appassets.androidplatform.net/assets/dashboard/index.html")
            DashboardDebug.webView = this
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            if (DashboardDebug.webView === webView) DashboardDebug.webView = null
            webView.destroy()
        }
    }
    // 폰 뒤로가기: 상세 화면이면 목록으로 (대시보드가 history로 관리)
    BackHandler(enabled = true) {
        if (webView.canGoBack()) webView.goBack() else (context as? android.app.Activity)?.moveTaskToBack(true)
    }
    askRoute?.let { r ->
        RouteAppDialog(
            onPick = { a -> com.mini.drivelog.data.Prefs.routeApp = a.id; askRoute = null; a.open(context, r) },
            onClose = { askRoute = null }
        )
    }
    Box(Modifier.fillMaxSize().imePadding()) { // 이름·층을 적을 때 키보드가 입력칸을 가리지 않게
        AndroidView(factory = { webView }, modifier = Modifier.fillMaxSize())
        if (!inDetail && atTop) IconButton(
            onClick = onOpenSettings,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.9f))
        ) { Icon(Icons.Default.Settings, contentDescription = "설정") }
    }
}


/**
 * map.kakao.com/link/... → 카카오맵 앱 주소(kakaomap://)
 *  /link/map/이름,위도,경도            → kakaomap://look?p=위도,경도
 *  /link/to/이름,위도,경도             → kakaomap://route?ep=위도,경도&by=CAR
 *  /link/from/이름,위,경/to/이름,위,경 → kakaomap://route?sp=위,경&ep=위,경&by=CAR
 */
/** 네이버지도 웹 길찾기 링크 → 네이버지도 앱(nmap://) 길찾기 */
internal fun naverMapAppUri(u: android.net.Uri): android.net.Uri? {
    if (u.host?.endsWith("map.naver.com") != true) return null
    val slat = u.getQueryParameter("slat"); val slng = u.getQueryParameter("slng")
    val elat = u.getQueryParameter("elat") ?: return null; val elng = u.getQueryParameter("elng") ?: return null
    val b = android.net.Uri.Builder().scheme("nmap").authority("route").appendPath("car")
    if (slat != null && slng != null) {
        b.appendQueryParameter("slat", slat).appendQueryParameter("slng", slng)
            .appendQueryParameter("sname", u.getQueryParameter("stext") ?: "출발")
    }
    b.appendQueryParameter("dlat", elat).appendQueryParameter("dlng", elng)
        .appendQueryParameter("dname", u.getQueryParameter("etext") ?: "도착")
        .appendQueryParameter("appname", "com.mini.drivelog")
    return b.build()
}

internal fun kakaoMapAppUri(u: android.net.Uri): android.net.Uri? {
    if (u.host?.endsWith("map.kakao.com") != true) return null
    val path = android.net.Uri.decode(u.encodedPath ?: return null)
    fun latLng(part: String): String? {
        val bits = part.split(",")
        if (bits.size < 3) return null
        val lat = bits[bits.size - 2].trim().toDoubleOrNull() ?: return null
        val lng = bits[bits.size - 1].trim().toDoubleOrNull() ?: return null
        return "$lat,$lng"
    }
    Regex("^/link/map/(.+)$").find(path)?.let { m ->
        return latLng(m.groupValues[1])?.let { android.net.Uri.parse("kakaomap://look?p=$it") }
    }
    Regex("^/link/from/(.+)/to/(.+)$").find(path)?.let { m ->
        val sp = latLng(m.groupValues[1]) ?: return null
        val ep = latLng(m.groupValues[2]) ?: return null
        return android.net.Uri.parse("kakaomap://route?sp=$sp&ep=$ep&by=CAR")
    }
    Regex("^/link/to/(.+)$").find(path)?.let { m ->
        return latLng(m.groupValues[1])?.let { android.net.Uri.parse("kakaomap://route?ep=$it&by=CAR") }
    }
    return null
}
