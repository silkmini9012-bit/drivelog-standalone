package com.mini.drivelog

import android.Manifest
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.mini.drivelog.data.*
import com.mini.drivelog.service.PollService
import com.mini.drivelog.ui.JoinBus
import okhttp3.mockwebserver.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** 공유 두 가지: 주인이 초대하고 답하기 / 지인이 링크로 들어와 같이 보고, 끊기면 지워지기 */
@RunWith(AndroidJUnit4::class)
class ShareTest {
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val notif: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    private val ins get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = ins.targetContext
    private val server = MockWebServer()
    private val calls = CopyOnWriteArrayList<String>()
    private val code = "abcdefghijkmnpqrstuvwxyz"
    private fun ev(t: String, j: Any) = "event: $t\ndata: $j\n\n"
    private fun sse(b: String) = MockResponse().setHeader("Content-Type", "text/event-stream").setBody(b).setBodyDelay(200, TimeUnit.MILLISECONDS)
    private fun has(t: String) = compose.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun wait(t: String) = compose.waitUntil(30_000) { has(t) }
    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 40_000
        while (System.currentTimeMillis() < end) { if (runCatching(ok).getOrDefault(false)) return; Thread.sleep(300) }
        fail("시간 초과: $what\n$calls\n${GuestSync.status.value}")
    }
    private fun shot(name: String) {
        Thread.sleep(1200)
        val b = ins.uiAutomation.takeScreenshot() ?: return
        val o = java.io.ByteArrayOutputStream()
        android.graphics.Bitmap.createScaledBitmap(b, 540, b.height * 540 / b.width, true).compress(android.graphics.Bitmap.CompressFormat.JPEG, 70, o)
        android.util.Base64.encodeToString(o.toByteArray(), android.util.Base64.NO_WRAP).chunked(3000)
            .forEachIndexed { i, c -> android.util.Log.i("SHOT", "$name:$i:$c"); Thread.sleep(5) }
    }
    private fun reset() {
        Prefs.init(ctx); PollService.stop(ctx); Thread.sleep(800)
        Prefs.clearGuest(); Prefs.serverHost = ""; Prefs.refreshToken = ""; Prefs.clientId = ""; Prefs.clientSecret = ""; Prefs.telemetryExp = 0L; Prefs.telemetryLive = false
        DriveDb.get(ctx).clearAll(); JoinBus.invite.value = null
    }
    @After fun tearDown() { reset(); runCatching { server.shutdown() }; SignalServer.baseUrl = "" }

    @Test fun parsesInviteOnlyFromOurLinks() {
        val i = SignalServer.parseInvite("주니퍼띠 위치를 같이 봐요\n\nhttps://1-2-3-4.sslip.io/join#$code")!!
        assertEquals("https://1-2-3-4.sslip.io" to code, i.base to i.code)
        listOf("https://evil.com/join#$code", "http://1-2-3-4.sslip.io/join#$code", "https://1-2-3-4.sslip.io/join#short", "https://1-2-3-4.sslip.io.evil.com/join#$code").forEach { assertNull(it, SignalServer.parseInvite(it)) }
    }

    @Test fun guestJoinsSeesDrivesAndIsWipedWhenRemoved() {
        reset()
        val db = DriveDb.get(ctx); val t0 = System.currentTimeMillis()
        // 주인 폰의 기록 12개 (10개씩 나눠 받는지도 확인)
        val trips = (1..12).map { n -> val s = t0 - n * 3600_000L
            JSONObject().put("start", s).put("end", s + 600_000L).put("startLoc", JSONObject().put("lat", 37.5).put("lng", 127.1)).put("endLoc", JSONObject().put("lat", 37.6).put("lng", 127.1))
                .put("startOdoKm", 1000.0).put("endOdoKm", 1010.0).put("distanceKm", 10.0).put("maxSpeedKmh", 80.0).put("startBattery", 60).put("endBattery", 57).put("energyUsedKwh", 2.0)
                .put("points", JSONArray("[[$s,37.5,127.1,30],[${s + 300_000},37.55,127.1,80],[${s + 600_000},37.6,127.1,0]]")) }
        var phase = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(r: RecordedRequest): MockResponse {
                val p = r.path ?: ""; calls += "${r.method} $p ${r.getHeader("Authorization")} ${r.body.readUtf8()}"
                if (phase == 2) return MockResponse().setResponseCode(401).setBody("""{"error":"끝","code":"guest_ended"}""")
                return when {
                    p == "/api/join" -> MockResponse().setBody("""{"v":4,"token":"g-abcdefgh.tokentokentokentokentoken","name":"엄마"}""")
                    p == "/api/history" -> MockResponse().setBody(JSONObject().put("car", "주니퍼띠").put("vin", "265069").put("capacity", 75.0)
                        .put("drives", JSONArray().also { a -> trips.forEach { a.put(JSONArray().put(it.getLong("start")).put(it.getLong("end"))) } })
                        .put("charges", JSONArray("[[${t0 - 90_000_000},${t0 - 80_000_000},12.5,40,60,null,null]]")).toString())
                    p.startsWith("/api/history?starts=") -> { val want = p.substringAfter("=").split(",").map { it.toLong() }
                        MockResponse().setBody(JSONObject().put("trips", JSONArray().also { a -> trips.filter { it.getLong("start") in want }.forEach { a.put(it) } }).toString()) }
                    p.startsWith("/api/events") -> sse(ev("hello", JSONObject().put("guest", true)) + if (phase == 1)
                        ev("drive", JSONObject().put("type", "drive").put("at", t0)) + ev("pos", JSONObject().put("at", t0 + 1).put("driving", true).put("lat", 37.61).put("lng", 127.12).put("speed", 42.0).put("odo", 1010.0).put("battery", 57)) else "")
                    else -> MockResponse().setBody("{}")
                }
            }
        }
        server.start(); SignalServer.baseUrl = server.url("/").toString().trimEnd('/')
        val link = Intent(Intent.ACTION_VIEW, Uri.parse("drivelog://join?base=" + Uri.encode("https://1-2-3-4.sslip.io") + "&code=$code")).setClass(ctx, MainActivity::class.java)
        ActivityScenario.launch<MainActivity>(link).use {
            wait("지인의 차를 같이 봐요")
            compose.onNodeWithText("동의하고 시작하기").performScrollTo().assertIsNotEnabled() // 동의 전에는 못 들어감
            assertFalse(calls.any { c -> c.contains("/api/join") })
            compose.onNodeWithText("내가 이 차를 운전하면", substring = true).performScrollTo().performClick()
            shot("join")
            compose.onNodeWithText("동의하고 시작하기").performScrollTo().performClick()
            wait("연결됐어요")
            until("기록 12개") { db.listDrives(100).size == 12 && db.listCharges(10).size == 1 }
            assertEquals(3, db.positionsForDrive(db.listDrives(100).first().id).size)
            assertEquals("주니퍼띠", Prefs.vehicleName)
            wait("기록을 모두 받았어요"); shot("joined")
            compose.onNodeWithText(if (has("나중에 하고 기록 보기")) "나중에 하고 기록 보기" else "기록 보러 가기").performScrollTo().performClick()
            phase = 1
            until("실시간 주행") { db.openDrive()?.let { d -> db.positionsForDrive(d.id).isNotEmpty() } == true }
            compose.onNodeWithContentDescription("설정").performClick(); wait("운전 기록")
            compose.onNodeWithText("설정").performClick(); wait("같이 보는 중")
            assertFalse("지인 폰에는 공유·서버 설정이 없음", has("공유하기") || has("처음 설정 다시 하기"))
            shot("guestSettings")
            assertFalse("테슬라나 차 설정은 안 건드림: $calls", calls.any { c -> c.contains("/api/vehicle") || c.contains("vehicle_data") || c.contains("/api/1/") })
            phase = 2 // 주인이 뺌
            until("기록이 지워짐") { !Prefs.guest && db.isEmpty() && Prefs.serverToken.isBlank() }
            wait("초대 링크로 들어가기"); shot("ended")
        }
    }

    @Test fun ownerInvitesAndAnswersFromPhone() {
        reset()
        val db = DriveDb.get(ctx); val t0 = System.currentTimeMillis()
        listOf(10, 5).forEach { h -> val s = t0 - h * 3600_000L
            db.importOldTrips(JSONArray().put(JSONObject().put("start", s).put("end", s + 60_000).put("distanceKm", 3.0).put("points", JSONArray("[[$s,37.5,127.1,30],[${s + 60_000},37.51,127.1,0]]")))) }
        val from = t0 - 7 * 3600_000L
        var asked = false
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(r: RecordedRequest): MockResponse {
                val p = r.path ?: ""; val body = r.body.readUtf8(); calls += "${r.method} $p $body"
                return when {
                    p == "/health" -> MockResponse().setBody("""{"ok":true,"v":4}""")
                    p == "/api/guests" -> MockResponse().setBody("""{"guests":[{"id":"g-aaaaaaaa","name":"엄마","history":true,"joinedAt":1,"seenAt":$t0,"online":true}]}""")
                    p == "/api/invite" -> MockResponse().setBody("""{"code":"$code","link":"https://1-2-3-4.sslip.io/join#$code"}""")
                    p.startsWith("/api/events") -> sse(ev("hello", JSONObject()) + if (!asked) { asked = true
                        ev("ask", JSONObject().put("rid", "r1").put("from", from)) + ev("ask", JSONObject().put("rid", "r2").put("from", from).put("starts", JSONArray().put(t0 - 10 * 3600_000L).put(t0 - 5 * 3600_000L))) } else "")
                    else -> MockResponse().setBody("{}")
                }
            }
        }
        server.start(); SignalServer.baseUrl = server.url("/").toString().trimEnd('/')
        Prefs.vin = "5YJ3TEST000265069"; Prefs.vehicleName = "주니퍼띠"; Prefs.setupDone = true; Prefs.serverBase = "https://1-2-3-4.sslip.io"
        Prefs.serverToken = "u-abcdefgh.SECRETSECRETSECRETSECRET"; Prefs.serverHost = "u-abcdefgh.x"; Prefs.telemetryExp = t0 / 1000 + 200L * 86400; Prefs.telemetryLive = true
        ActivityScenario.launch(MainActivity::class.java).use {
            it.onActivity { a -> PollService.start(a) }
            until("물어본 것에 답함") { calls.count { c -> c.startsWith("POST /api/answer") } == 2 }
            val list = JSONObject(calls.first { c -> c.contains("rid=r1") }.substringAfter("rid=r1 "))
            assertEquals("허락한 때 이후 것만", 1, list.getJSONArray("drives").length())
            val trips = JSONObject(calls.first { c -> c.contains("rid=r2") }.substringAfter("rid=r2 ")).getJSONArray("trips")
            assertEquals(1, trips.length()); assertEquals(2, trips.getJSONObject(0).getJSONArray("points").length())
            calls.filter { c -> c.startsWith("POST /api/answer") }.forEach { c -> assertFalse(c.contains("SECRET") || c.contains(Prefs.vin)) }

            compose.onNodeWithContentDescription("설정").performClick(); wait("운전 기록")
            compose.onNodeWithText("설정").performClick(); wait("공유하기"); shot("settings2")
            compose.onNodeWithText("공유하기").performClick(); wait("앱만 주기"); shot("share")
            compose.onAllNodesWithText("앱만 주기")[0].performClick(); wait("받는 사람이 준비할 것"); shot("appOnly")
            compose.onNodeWithContentDescription("뒤로").performClick(); wait("뭐가 다른가요?")
            compose.onAllNodesWithText("지인과 내 차 같이 보기")[0].performClick(); wait("같이 보는 사람 1명")
            compose.onNode(hasSetTextAction()).performScrollTo().performTextInput("친구")
            compose.onNodeWithText("초대 링크 보내기").performScrollTo().assertIsNotEnabled()
            compose.onNodeWithText("이 사람이 차의 실시간 위치와", substring = true).performScrollTo().performClick()
            Unit
            shot("invite")
            compose.onNodeWithText("초대 링크 보내기").performScrollTo().performClick()
            until("초대 만듦") { calls.any { c -> c.startsWith("POST /api/invite") && c.contains("친구") } }
            shot("sheet"); ins.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        }
    }
}
