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
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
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
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true // 층 기록·재생 설정 저장 (localStorage)
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    loader.shouldInterceptRequest(request.url)

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val u = request.url
                    if (u.host == "appassets.androidplatform.net") return false
                    // 카카오맵/네이버지도/구글지도 버튼 등은 바깥 앱으로 연다
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, u)) }
                    return true
                }
            }
            webChromeClient = object : WebChromeClient() {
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
    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { webView }, modifier = Modifier.fillMaxSize())
        IconButton(
            onClick = onOpenSettings,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.9f))
        ) { Icon(Icons.Default.Settings, contentDescription = "설정") }
    }
}
