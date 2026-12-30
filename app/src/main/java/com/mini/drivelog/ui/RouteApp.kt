package com.mini.drivelog.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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

/** 처음 한 번만 뜨는 선택 창 */
@Composable
fun RouteAppDialog(onPick: (RouteApp) -> Unit, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("어떤 지도로 길찾기 할까요?", fontWeight = FontWeight.Bold, fontSize = 20.sp) },
        text = {
            Column {
                Text("한 번만 고르면 다음부터 바로 열려요. 나중에 설정에서 바꿀 수 있어요.", fontSize = 16.sp, modifier = Modifier.padding(bottom = 12.dp))
                RouteApp.entries.forEach { a -> PrimaryButton(a.label) { onPick(a) } }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onClose) { Text("취소", fontSize = 16.sp) } }
    )
}

/** 설정: 길찾기 지도 앱 바꾸기 */
@Composable
fun RouteAppSetting() {
    val context = LocalContext.current
    val installed = remember { RouteApp.installedApps(context) }
    var saved by remember { mutableStateOf(Prefs.routeApp) }
    val now = RouteApp.choose(saved, installed)
    InfoCard {
        Text("길찾기 지도 앱", fontWeight = FontWeight.Bold, fontSize = 19.sp)
        Text("실시간 화면의 길찾기 버튼을 누르면 열려요.", fontSize = 15.sp, modifier = Modifier.padding(top = 4.dp))
        RouteApp.entries.forEach { a ->
            val has = a in installed
            val pick = { Prefs.routeApp = a.id; saved = a.id }
            Row(Modifier.fillMaxWidth().clickable(enabled = has, onClick = pick), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = now == a, enabled = has, onClick = pick)
                Text(if (has) a.label else "${a.label} (설치 안 됨)", fontSize = 18.sp)
            }
        }
    }
}
