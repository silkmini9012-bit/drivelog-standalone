package com.mini.drivelog

import android.Manifest
import android.graphics.Rect
import android.net.Uri
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.mini.drivelog.data.DriveDb
import com.mini.drivelog.data.Prefs
import com.mini.drivelog.data.VehicleSnapshot
import com.mini.drivelog.ui.DashboardDebug
import com.mini.drivelog.ui.RouteApp
import com.mini.drivelog.ui.RouteApp.KAKAO
import com.mini.drivelog.ui.RouteApp.NAVER
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 차까지 길찾기: 설치된 앱만, 둘 다 있으면 처음 한 번만 묻기 */
@RunWith(AndroidJUnit4::class)
class RouteAppTest {
    @Test fun choosesOnlyInstalledApps() {
        val both = listOf(NAVER, KAKAO)
        assertNull("둘 다 있고 안 골랐으면 물어본다", RouteApp.choose("", both))
        assertEquals(KAKAO, RouteApp.choose("kakao", both)); assertEquals(NAVER, RouteApp.choose("naver", both))
        assertEquals(KAKAO, RouteApp.choose("", listOf(KAKAO)))
        assertEquals("고른 앱을 지웠으면 남은 앱", NAVER, RouteApp.choose("kakao", listOf(NAVER)))
        assertNull(RouteApp.choose("naver", emptyList()))
    }

    @Test fun routeGoesFromMeToCar() {
        val r = RouteApp.parse(Uri.parse("drivelog-route://car?slat=37.521&slng=127.105&elat=37.4502&elng=127.1267"))!!
        assertEquals("kakaomap://route?sp=37.521000,127.105000&ep=37.450200,127.126700&by=CAR", KAKAO.uri(r).toString())
        val n = NAVER.uri(r)
        assertEquals("nmap", n.scheme); assertEquals("route", n.host); assertEquals("/car", n.path)
        assertEquals("37.521000", n.getQueryParameter("slat")); assertEquals("127.126700", n.getQueryParameter("dlng"))
        assertEquals("com.mini.drivelog", n.getQueryParameter("appname"))
        assertNull(RouteApp.parse(Uri.parse("drivelog-route://car?slat=x&slng=1&elat=1&elng=1")))
        assertNull(RouteApp.parse(Uri.parse("https://example.com/?slat=1&slng=1&elat=1&elng=1")))
    }

    @get:Rule val perm: GrantPermissionRule = GrantPermissionRule.grant(
        Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.POST_NOTIFICATIONS)
    private val ins get() = InstrumentationRegistry.getInstrumentation()

    private fun nodes(): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo?) { if (n == null) return; out += n; for (i in 0 until n.childCount) walk(n.getChild(i)) }
        walk(ins.uiAutomation.rootInActiveWindow); return out
    }
    private fun label(n: AccessibilityNodeInfo) = "${n.text ?: ""}|${n.contentDescription ?: ""}"
    private fun find(what: String): AccessibilityNodeInfo {
        val end = System.currentTimeMillis() + 25_000
        while (System.currentTimeMillis() < end) {
            runCatching { nodes().lastOrNull { label(it).contains(what) } }.getOrNull()?.let { return it }
            Thread.sleep(400)
        }
        throw AssertionError("화면에 '$what' 없음: ${nodes().map(::label).filter { it.length > 1 }}")
    }
    private fun tap(what: String) { val r = Rect(); find(what).getBoundsInScreen(r); sh("input tap ${r.centerX()} ${r.centerY()}") }
    private fun sh(c: String) { ins.uiAutomation.executeShellCommand(c).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }; Thread.sleep(700) }
    private fun js(code: String): String? {
        val q = java.util.concurrent.ArrayBlockingQueue<String>(1)
        ins.runOnMainSync { DashboardDebug.webView?.evaluateJavascript(code) { v -> q.offer(v ?: "null") } }
        return q.poll(5, java.util.concurrent.TimeUnit.SECONDS)
    }
    /** 실제 화면을 사람이 볼 수 있게 로그로 내보낸다 */
    private fun shot(name: String) {
        Thread.sleep(1200)
        val b = ins.uiAutomation.takeScreenshot() ?: return
        val o = java.io.ByteArrayOutputStream()
        android.graphics.Bitmap.createScaledBitmap(b, 540, b.height * 540 / b.width, true).compress(android.graphics.Bitmap.CompressFormat.JPEG, 70, o)
        android.util.Base64.encodeToString(o.toByteArray(), android.util.Base64.NO_WRAP).chunked(3000)
            .forEachIndexed { i, c -> android.util.Log.i("SHOT", "$name:$i:$c"); Thread.sleep(5) }
    }
    private fun pressRoute() = js("me = {lat:37.521, lng:127.105, at:Date.now()}; document.getElementById('btnRoute').click(); 1")

    /** 실제 순서: 실시간 화면 → 길찾기 → 처음엔 고르기 → 다음부터 바로 → 설정에서 바꾸기 */
    @Test fun askOnceThenOpenDirectlyAndChangeInSettings() {
        val ctx = ins.targetContext
        assumeTrue("가짜 지도 앱이 깔린 가상 폰에서만", RouteApp.installedApps(ctx).size == 2)
        Prefs.init(ctx); Prefs.setupDone = true; Prefs.vin = "5YJ3TEST000265069"; Prefs.vehicleName = "테스트차"; Prefs.routeApp = ""
        val db = DriveDb.get(ctx)
        db.writableDatabase.execSQL("DELETE FROM positions"); db.writableDatabase.execSQL("DELETE FROM drives")
        fun snap(lat: Double) = VehicleSnapshot(System.currentTimeMillis(), "D", 30.0, lat, 127.1267, 0.0, 60, "Disconnected", 0.0, 1000.0, "테스트차")
        val id = db.startDrive(snap(37.44)); db.addPosition(id, snap(37.44)); Thread.sleep(30); db.addPosition(id, snap(37.4502))
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                val end = System.currentTimeMillis() + 30_000
                while (js("typeof openLive === 'function' && document.readyState === 'complete'") != "true" && System.currentTimeMillis() < end) Thread.sleep(500)
                js("openLive(); 1")
                while (js("livePts.length") != "2" && System.currentTimeMillis() < end) Thread.sleep(500)
                assertEquals("2", js("livePts.length")); shot("live")
                pressRoute()
                find("어떤 지도로"); find("네이버지도"); shot("dialog"); tap("카카오맵")
                find("FAKE kakaomap://route?sp=37.521000,127.105000&ep=37.450200,127.126700&by=CAR")
                assertEquals("kakao", Prefs.routeApp)
                sh("input keyevent 4"); find("길찾기")
                pressRoute(); find("FAKE kakaomap://route")           // 두 번째는 안 묻고 바로
                sh("input keyevent 4"); find("길찾기")
                js("closeDetail(); 1"); Thread.sleep(1500)
                tap("|설정"); Thread.sleep(1500)
                if (nodes().none { label(it).contains("길찾기 지도 앱") }) tap("설정|")
                find("길찾기 지도 앱"); tap("네이버지도")
                assertEquals("naver", Prefs.routeApp); shot("settings")
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                val end = System.currentTimeMillis() + 30_000
                while (js("typeof openLive === 'function' && document.readyState === 'complete'") != "true" && System.currentTimeMillis() < end) Thread.sleep(500)
                js("openLive(); 1")
                while (js("livePts.length") != "2" && System.currentTimeMillis() < end) Thread.sleep(500)
                pressRoute(); find("FAKE nmap://route/car?slat=37.521000&slng=127.105000")
                sh("input keyevent 4")
            }
        } finally { db.writableDatabase.execSQL("DELETE FROM positions"); db.writableDatabase.execSQL("DELETE FROM drives"); Prefs.routeApp = "" }
    }
}
