package com.mini.drivelog.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.graphics.drawable.toBitmap
import com.mini.drivelog.data.Prefs
import java.util.Locale

/** 내 위치 → 차 위치 */
data class RouteReq(val sLat: Double, val sLng: Double, val eLat: Double, val eLng: Double)

/** 길찾기를 열 지도 앱. 설치된 앱만 열고, 없으면 웹이나 스토어로도 넘기지 않는다. */
enum class RouteApp(val id: String, val label: String, val pkg: String) {
    NAVER("naver", "네이버지도", "com.nhn.android.nmap"),
    KAKAO("kakao", "카카오맵", "net.daum.android.map");

    fun uri(r: RouteReq): Uri {
        fun n(v: Double) = String.format(Locale.US, "%.6f", v)
        return when (this) {
            NAVER -> Uri.Builder().scheme("nmap").authority("route").appendPath("car")
                .appendQueryParameter("slat", n(r.sLat)).appendQueryParameter("slng", n(r.sLng)).appendQueryParameter("sname", "내 위치")
                .appendQueryParameter("dlat", n(r.eLat)).appendQueryParameter("dlng", n(r.eLng)).appendQueryParameter("dname", "내 차")
                .appendQueryParameter("appname", "com.mini.drivelog").build()
            KAKAO -> Uri.parse("kakaomap://route?sp=${n(r.sLat)},${n(r.sLng)}&ep=${n(r.eLat)},${n(r.eLng)}&by=CAR")
        }
    }

    private fun intent(r: RouteReq) = Intent(Intent.ACTION_VIEW, uri(r)).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun installed(c: Context) = intent(RouteReq(37.5, 127.0, 37.6, 127.1)).resolveActivity(c.packageManager) != null

    fun open(c: Context, r: RouteReq) = runCatching { c.startActivity(intent(r)) }.isSuccess

    companion object {
        const val SCHEME = "drivelog-route"
        fun installedApps(c: Context) = entries.filter { it.installed(c) }

        /** 바로 열 앱. 둘 다 있는데 아직 안 골랐으면 null(물어보기). 고른 앱을 지웠으면 남은 앱. */
        fun choose(saved: String, installed: List<RouteApp>): RouteApp? =
            installed.firstOrNull { it.id == saved } ?: installed.singleOrNull()

        fun parse(u: Uri): RouteReq? {
            if (u.scheme != SCHEME) return null
            fun d(k: String, max: Double) = u.getQueryParameter(k)?.toDoubleOrNull()?.takeIf { it in -max..max }
            return RouteReq(d("slat", 90.0) ?: return null, d("slng", 180.0) ?: return null,
                d("elat", 90.0) ?: return null, d("elng", 180.0) ?: return null)
        }
    }
}

/** 지도 앱 한 줄: 폰에 깔린 그 앱의 아이콘 + 이름 */
@Composable
private fun MapAppRow(app: RouteApp, enabled: Boolean, selected: Boolean, onClick: () -> Unit, end: @Composable () -> Unit) {
    val context = LocalContext.current
    val icon = remember(app) {
        runCatching { context.packageManager.getApplicationIcon(app.pkg).toBitmap(120, 120).asImageBitmap() }.getOrNull()
    }
    val c = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) c.secondaryContainer else c.surfaceVariant)
            .clickable(enabled = enabled, onClick = onClick)
            .alpha(if (enabled) 1f else 0.45f)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) Image(icon, contentDescription = null, modifier = Modifier.size(38.dp).clip(RoundedCornerShape(10.dp)))
        else Box(Modifier.size(38.dp).clip(RoundedCornerShape(10.dp)).background(c.outline), contentAlignment = Alignment.Center) {
            Text(app.label.take(1), color = c.onSurface, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
        Text(app.label, color = c.onSurface, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f).padding(start = 14.dp))
        end()
    }
}

/** 처음 한 번만 뜨는 선택 창 */
@Composable
fun RouteAppDialog(onPick: (RouteApp) -> Unit, onClose: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Dialog(onDismissRequest = onClose) {
        Surface(shape = RoundedCornerShape(24.dp), color = c.surfaceContainerHigh) {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 10.dp)) {
                Text("어떤 지도로 열까요?", color = c.onSurface, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                Text("다음부터는 바로 열려요. 설정에서 바꿀 수 있어요.", color = c.onSurfaceVariant, fontSize = 14.sp, lineHeight = 20.sp,
                    modifier = Modifier.padding(top = 6.dp, bottom = 18.dp))
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    RouteApp.entries.forEach { a ->
                        MapAppRow(a, enabled = true, selected = false, onClick = { onPick(a) }) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = c.onSurfaceVariant)
                        }
                    }
                }
                TextButton(onClick = onClose, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    Text("취소", color = c.onSurfaceVariant, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

/** 설정: 길찾기 지도 앱 바꾸기 */
@Composable
fun RouteAppSetting() {
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    val installed = remember { RouteApp.installedApps(context) }
    var saved by remember { mutableStateOf(Prefs.routeApp) }
    val now = RouteApp.choose(saved, installed)
    InfoCard {
        Text("길찾기 지도 앱", fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Text("실시간 화면의 길찾기 버튼을 누르면 열려요.", color = c.onSurfaceVariant, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp, bottom = 14.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            RouteApp.entries.forEach { a ->
                val has = a in installed
                MapAppRow(a, enabled = has, selected = now == a, onClick = { Prefs.routeApp = a.id; saved = a.id }) {
                    if (!has) Text("설치 안 됨", color = c.onSurfaceVariant, fontSize = 13.sp)
                    else if (now == a) Icon(Icons.Default.Check, contentDescription = "선택됨", tint = c.primary)
                }
            }
        }
    }
}
