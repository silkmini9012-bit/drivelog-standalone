package com.mini.drivelog

import android.Manifest
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.mini.drivelog.MainActivity
import com.mini.drivelog.data.Prefs
import com.mini.drivelog.data.SignalServer
import com.mini.drivelog.service.PollService
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

/** 처음 까는 사람: 시작 → 내 서버 만들기 → 숫자 입력 → 내 서버에 연결 */
@RunWith(AndroidJUnit4::class)
class MyServerSetupTest {
    @get:Rule val compose = createEmptyComposeRule()
    @get:Rule val notif: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun parsesServerNumbers() {
        val ok = "https://12-34-56-78.sslip.io"
        listOf("12.34.56.78", " 12 34 56 78 ", "https://12-34-56-78.sslip.io/connect", "12-34-56-78").forEach { assertEquals(it, ok, SignalServer.parseBase(it)) }
        listOf("", "12.34.56", "999.1.1.1", "https://evil.com").forEach { assertNull(it, SignalServer.parseBase(it)) }
    }

    @Test fun newUserConnectsOwnServer() {
        Prefs.init(ctx); PollService.stop(ctx)
        val calls = CopyOnWriteArrayList<String>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(r: RecordedRequest): MockResponse {
                calls += "${r.path} ${r.body.readUtf8()}"
                return MockResponse().setBody(when {
                    r.path == "/health" -> """{"ok":true,"v":3}"""
                    r.path == "/api/register" -> """{"token":"u-abcdefgh.tokentokentokentokentoken","host":"u-abcdefgh.12-34-56-78.sslip.io"}"""
                    else -> """{"v":3,"keyReady":false}"""
                })
            }
        }
        server.start()
        Prefs.setupDone = false; Prefs.wizardStep = 0; Prefs.refreshToken = ""; Prefs.vin = ""; Prefs.clientId = ""; Prefs.clientSecret = ""
        Prefs.serverToken = ""; Prefs.serverHost = ""; Prefs.serverBase = ""
        SignalServer.baseUrl = server.url("/").toString().trimEnd('/')
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                wait("시작하기"); compose.onNodeWithText("👉 시작하기").performScrollTo().performClick()
                wait("내 서버 만들기")
                compose.onNodeWithText("③ 내 서버에 연결").performScrollTo().performClick()
                wait("숫자 네 묶음이 필요해요")
                compose.onNode(hasSetTextAction()).performScrollTo().performTextInput("12.34.56.78")
                compose.onNodeWithText("③ 내 서버에 연결").performScrollTo().performClick()
                compose.waitUntil(20_000) { Prefs.serverToken.isNotBlank() }
                assertEquals("https://12-34-56-78.sslip.io", Prefs.serverBase)
                assertTrue("$calls", calls.any { c -> c.startsWith("/api/register") && c.contains(Prefs.setupCode) })
                assertTrue(SignalServer.setupCommand().endsWith(" " + Prefs.setupCode))
                wait("내 전용 주소를 만드는 중")
            }
        } finally {
            SignalServer.baseUrl = ""; Prefs.serverToken = ""; Prefs.serverHost = ""; Prefs.serverBase = ""; Prefs.wizardStep = 0; server.shutdown()
        }
    }

    private fun wait(t: String) = compose.waitUntil(20_000) { compose.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty() }
}
