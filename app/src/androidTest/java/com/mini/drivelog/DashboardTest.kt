package com.mini.drivelog

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mini.drivelog.data.DriveDb
import com.mini.drivelog.data.LocalDashboardApi
import com.mini.drivelog.data.Prefs
import com.mini.drivelog.data.VehicleSnapshot
import com.mini.drivelog.ui.DashboardDebug
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * PC 앱 주행 기록 화면이 폰 앱 안에서 폰의 기록으로 실제로 뜨는지 에뮬레이터에서 확인한다.
 * 주행 1건을 기록 → 앱 실행 → 목록에 보임 → 상세(거리·위치 개수) → 화면 오류 없음
 */
@RunWith(AndroidJUnit4::class)
class DashboardTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var tripId: String

    private fun snap(lat: Double, lng: Double, odo: Double, bat: Int, speed: Double) = VehicleSnapshot(
        timestampMs = System.currentTimeMillis(), shiftState = "D", speedKmh = speed,
        latitude = lat, longitude = lng, heading = 0.0, batteryLevel = bat,
        chargingState = "Disconnected", chargeEnergyAddedKwh = 0.0, odometerKm = odo, vehicleName = "테스트차"
    )

    @Before fun seed() {
        val db = DriveDb.get(ctx)
        db.writableDatabase.execSQL("DELETE FROM positions")
        db.writableDatabase.execSQL("DELETE FROM drives")
        val id = db.startDrive(snap(37.6290, 127.1479, 1000.0, 90, 0.0))
        val path = listOf(37.6290 to 127.1479, 37.6250 to 127.1450, 37.6200 to 127.1420, 37.6150 to 127.1400, 37.6100 to 127.1390)
        path.forEachIndexed { i, (la, ln) ->
            db.addPosition(id, snap(la, ln, 1000.0 + i * 0.75, 90, 20.0 + i * 10))
            db.updateDriveProgress(id, snap(la, ln, 1000.0 + i * 0.75, 90, 20.0 + i * 10))
            Thread.sleep(30)
        }
        db.finishDrive(id, snap(37.6100, 127.1390, 1003.0, 88, 0.0), 75.0)
        tripId = LocalDashboardApi.tripId(db.getDrive(id)!!.startAt)

        Prefs.setupDone = true
        Prefs.vin = "5YJ3TEST000265069"
        Prefs.vehicleName = "테스트차"
        DashboardDebug.consoleErrors.clear()
    }

    private fun pageText(): String {
        val latch = CountDownLatch(1)
        var out = ""
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val wv = DashboardDebug.webView
            if (wv == null) { latch.countDown(); return@runOnMainSync }
            wv.evaluateJavascript("document.body ? document.body.innerText : ''") { v ->
                out = runCatching { org.json.JSONTokener(v).nextValue() as? String }.getOrNull().orEmpty()
                latch.countDown()
            }
        }
        latch.await(5, TimeUnit.SECONDS)
        return out
    }

    private fun waitPage(vararg needles: String, ms: Long = 30_000): String {
        val end = System.currentTimeMillis() + ms
        var t = ""
        while (System.currentTimeMillis() < end) {
            t = pageText()
            if (needles.all { t.contains(it) }) return t
            Thread.sleep(500)
        }
        throw AssertionError("화면에 ${needles.toList()} 없음. 지금 화면 글자:\n${t.take(1500)}\n오류: ${DashboardDebug.consoleErrors}")
    }

    @Test fun api_matchesPcAppFormat() {
        val list = JSONArray(LocalDashboardApi.handle(ctx, "trips")!!)
        assertEquals(1, list.length())
        val s = list.getJSONObject(0)
        assertEquals(tripId, s.getString("id"))
        assertEquals(3.0, s.getDouble("distanceKm"), 0.01)
        assertEquals(2.0, s.getDouble("batteryUsed"), 0.01)
        val t = JSONObject(LocalDashboardApi.handle(ctx, "trips/$tripId")!!)
        assertEquals(5, t.getJSONArray("points").length())
        assertEquals("null", LocalDashboardApi.handle(ctx, "current"))
    }

    @Test fun dashboard_showsTripList_and_detail() {
        ActivityScenario.launch(MainActivity::class.java).use {
            waitPage("테스트차 주행 기록", "주행 목록", "3.0")
            // 실제 사용자처럼 목록의 주행을 눌러 상세를 연다
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                DashboardDebug.webView!!.evaluateJavascript("openDetail('$tripId')", null)
            }
            val detail = waitPage("거리", "기록된 위치", "5개", "평균 속도")
            assertTrue(detail.contains("3.0 km"))
            Thread.sleep(10_000) // 지도·재생 준비가 끝날 때까지 두고 오류를 모은다
            val bad = DashboardDebug.consoleErrors.filter { "Uncaught" in it || "TypeError" in it || "ReferenceError" in it }
            assertTrue("화면 스크립트 오류: $bad", bad.isEmpty())
        }
    }
}
