package com.mini.drivelog

import android.Manifest
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.mini.drivelog.MainActivity
import com.mini.drivelog.data.DriveDb
import com.mini.drivelog.data.LocalDashboardApi
import com.mini.drivelog.data.Prefs
import com.mini.drivelog.data.SignalServer
import com.mini.drivelog.data.TeslaApi
import com.mini.drivelog.service.PollService
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** 차가 직접 보낸 위치로 기록되는지: 저절로 방식 전환 → 출발 → 실시간 화면 → 주차 마감, 테슬라 조회 0번 */
@RunWith(AndroidJUnit4::class)
class LiveDriveTest {
    @get:Rule val notif: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val server = MockWebServer()
    private val calls = CopyOnWriteArrayList<String>()
    @Volatile private var phase = 0 // 0: 대기, 1: 출발+위치, 2: 주차

    private fun ev(type: String, j: JSONObject) = "event: $type\ndata: $j\n\n"
    private fun pos(at: Long, lat: Double, speed: Double, odo: Double, bat: Double, driving: Boolean = true) =
        JSONObject().put("at", at).put("driving", driving).put("lat", lat).put("lng", 127.12)
            .put("speed", speed).put("odo", odo).put("battery", bat).put("energy", 35.0)

    @After fun tearDown() {
        PollService.stop(ctx); server.shutdown()
        SignalServer.baseUrl = SignalServer.DEFAULT_BASE
        TeslaApi.fleetBase = TeslaApi.FLEET_BASE
        Prefs.telemetryLive = false; Prefs.telemetryExp = 0L; Prefs.serverToken = ""; Prefs.serverHost = ""; Prefs.lastLiveAt = 0L; Prefs.lastServerEventAt = 0L
    }

    @Test fun drivesAreRecordedFromCarStream() {
        Prefs.init(ctx); PollService.stop(ctx); Thread.sleep(1000)
        val db = DriveDb.get(ctx)
        db.writableDatabase.execSQL("DELETE FROM drives"); db.writableDatabase.execSQL("DELETE FROM positions")
        val t0 = System.currentTimeMillis()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(r: RecordedRequest): MockResponse {
                val p = r.path ?: ""; val body = r.body.readUtf8()
                calls += "${r.method} $p $body"
                return when {
                    p.startsWith("/api/me") -> MockResponse().setBody("""{"v":2,"live":false}""")
                    p == "/api/vehicle" -> MockResponse().setBody("""{"exp":${t0 / 1000 + 300L * 86400},"live":true}""")
                    p.startsWith("/api/events") -> {
                        val since = p.substringAfter("since=").toLong()
                        val sb = StringBuilder(ev("hello", JSONObject()))
                        val all = listOf(pos(t0 + 1, 37.60, 20.0, 24692.0, 56.0), pos(t0 + 10_001, 37.61, 45.0, 24693.1, 56.0), pos(t0 + 20_001, 37.62, 60.0, 24694.2, 55.0))
                        if (phase >= 1) {
                            if (since == 0L) sb.append(ev("drive", JSONObject().put("type", "drive").put("at", t0)))
                            all.forEach { sb.append(ev("pos", it)) } // 이미 받은 값이 또 와도 두 번 기록되면 안 됨
                        }
                        if (phase == 2) sb.append(ev("park", JSONObject().put("type", "park").put("at", t0 + 30_000).put("snap", pos(t0 + 30_000, 37.62, 0.0, 24694.2, 55.0, driving = false))))
                        MockResponse().setHeader("Content-Type", "text/event-stream").setBody(sb.toString()).setBodyDelay(200, TimeUnit.MILLISECONDS)
                    }
                    else -> MockResponse().setBody("""{"response":[]}""")
                }
            }
        }
        server.start()
        val base = server.url("/").toString().trimEnd('/')
        SignalServer.baseUrl = base; TeslaApi.fleetBase = base
        Prefs.vin = "5YJ3E1EA1KF000001"; Prefs.accessToken = "AT"; Prefs.refreshToken = "RT"; Prefs.tokenExpiresAt = t0 + 8 * 3600_000L
        Prefs.serverToken = "u-abcdefgh.tokentokentokentokentoken"; Prefs.serverHost = "u-abcdefgh.x"; Prefs.telemetryExp = t0 / 1000 + 200L * 86400
        Prefs.telemetryLive = false; Prefs.lastLiveAt = 0L; Prefs.lastServerEventAt = 0L; Prefs.currentDriveId = -1L

        ActivityScenario.launch(MainActivity::class.java).use {
            it.onActivity { a -> PollService.start(a) }
            waitFor("위치 직접 보내기로 저절로 전환") { Prefs.telemetryLive }
            assertTrue(calls.any { c -> c.startsWith("POST /api/vehicle") && c.contains("\"live\":true") })
            phase = 1
            waitFor("위치 3개 기록") { db.openDrive()?.let { d -> db.positionsForDrive(d.id).size == 3 } == true }
            val live = JSONObject(LocalDashboardApi.handle(ctx, "current")!!)
            assertEquals(3, live.getJSONArray("points").length())
            assertEquals(60.0, live.getJSONObject("live").getDouble("speedKmh"), 0.1)
            Thread.sleep(7000) // 재접속으로 같은 값이 또 와도 그대로 3개
            assertEquals(3, db.positionsForDrive(db.openDrive()!!.id).size)
            phase = 2
            waitFor("주차 마감") { db.openDrive() == null && db.listDrives(5).size == 1 }
            val d = db.listDrives(5).first()
            assertEquals(2.2, d.distanceKm!!, 0.05); assertEquals(60.0, d.maxSpeedKmh, 0.1); assertEquals(55, d.endBattery)
            assertFalse("테슬라에 위치를 물어보면 안 됨: $calls", calls.any { c -> c.contains("vehicle_data") })
        }
    }

    private fun waitFor(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 40_000
        while (System.currentTimeMillis() < end) { if (runCatching(ok).getOrDefault(false)) return; Thread.sleep(300) }
        fail("시간 초과: $what\n$calls\n${Prefs.diagLog}")
    }
}
