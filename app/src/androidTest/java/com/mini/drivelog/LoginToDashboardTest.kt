package com.mini.drivelog

import android.Manifest
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.mini.drivelog.data.Prefs
import com.mini.drivelog.data.TeslaApi
import com.mini.drivelog.ui.AuthCallbackBus
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections

/**
 * 실제 앱을 에뮬레이터에서 실행해, 테슬라 로그인 "이후" 전 과정을 끝까지 돌린다.
 * 테슬라 서버만 가짜(MockWebServer)로 바꾼다. 화면·코루틴·저장·수집 서비스는 진짜다.
 *  1) 로그인 결과(code) 도착 → 토큰 교환 → 2) 차 목록 → 3) 끝 화면 → 4) 수집 서비스가 vehicle_data 조회
 */
@RunWith(AndroidJUnit4::class)
class LoginToDashboardTest {

    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val notif: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)

    private val server = MockWebServer()
    private val requests = Collections.synchronizedList(mutableListOf<String>())
    private val vin = "5YJ3TEST000000001"

    @Before fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                val body = request.body.readUtf8()
                requests += "${request.method} $path $body"
                val json = when {
                    path.startsWith("/oauth2/v3/token") ->
                        """{"access_token":"AT-test","refresh_token":"RT-test","expires_in":28800}"""
                    path.startsWith("/api/1/vehicles/$vin/vehicle_data") -> """{"response":{
                        "drive_state":{"timestamp":${System.currentTimeMillis()},"shift_state":null,"speed":null,
                          "latitude":37.5665,"longitude":126.978,"heading":90},
                        "charge_state":{"battery_level":77,"charging_state":"Disconnected","charge_energy_added":0},
                        "vehicle_state":{"odometer":1234.5,"vehicle_name":"테스트차"}}}"""
                    path.startsWith("/api/1/vehicles") ->
                        """{"response":[{"vin":"$vin","display_name":"테스트차","state":"online"}]}"""
                    else -> return MockResponse().setResponseCode(404)
                }
                return MockResponse().setHeader("Content-Type", "application/json").setBody(json)
            }
        }
        server.start()
        val base = server.url("/").toString().trimEnd('/')
        TeslaApi.authBase = base
        TeslaApi.fleetBase = base

        // 로그인 단계(11/13)까지 와 있는 상태로 만든다
        Prefs.setupDone = false
        Prefs.wizardStep = 10
        Prefs.domain = "tester.github.io"
        Prefs.clientId = "cid-test"
        Prefs.clientSecret = "ta-secret.AbC9@xy+Z/12=QwErTy"
        Prefs.partnerRegistered = true
        Prefs.oauthState = "state-test"
        Prefs.accessToken = ""
        Prefs.refreshToken = ""
        Prefs.tokenExpiresAt = 0L
        Prefs.vin = ""
    }

    @After fun tearDown() {
        server.shutdown()
    }

    private fun waitText(text: String, ms: Long) {
        compose.waitUntil(ms) {
            compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun loginCallback_exchangesToken_picksCar_finishes_andServicePolls() {
        ActivityScenario.launch(MainActivity::class.java).use {
            waitText("테슬라 로그인하기", 15_000)
            Thread.sleep(2500) // 로그인 화면이 자동으로 열리는 시점까지 기다린 뒤 결과를 보낸다 (실제와 같은 순서)
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                AuthCallbackBus.deliver(code = "code-test", state = "state-test", error = null)
            }
            waitText("끝났어요", 30_000)

            assertEquals("AT-test", Prefs.accessToken)
            assertEquals(vin, Prefs.vin)
            val tokenCall = requests.firstOrNull { it.contains("/oauth2/v3/token") }
            assertTrue("토큰 교환 요청이 없음: $requests", tokenCall != null)
            assertTrue("code 누락: $tokenCall", tokenCall!!.contains("code=code-test"))
            assertTrue("grant_type 누락: $tokenCall", tokenCall.contains("grant_type=authorization_code"))

            // 수집 서비스가 실제로 차 데이터를 가져오는지
            val deadline = System.currentTimeMillis() + 45_000
            while (System.currentTimeMillis() < deadline &&
                requests.none { it.contains("/vehicle_data") }) Thread.sleep(500)
            assertTrue("수집 서비스가 vehicle_data를 부르지 않음: $requests",
                requests.any { it.contains("/vehicle_data") })
        }
    }

    @Test fun dashboard_opensAfterSetup_withoutCrash() {
        Prefs.setupDone = true
        Prefs.vin = vin
        Prefs.vehicleName = "테스트차"
        Prefs.accessToken = "AT-test"
        Prefs.refreshToken = "RT-test"
        Prefs.tokenExpiresAt = System.currentTimeMillis() + 3_600_000L
        ActivityScenario.launch(MainActivity::class.java).use {
            waitText("테스트차", 20_000)
            Thread.sleep(8_000) // 화면을 몇 초 띄워 두고 그 사이 죽지 않는지 본다
            waitText("테스트차", 5_000)
        }
    }
}
