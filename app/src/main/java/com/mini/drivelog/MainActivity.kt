package com.mini.drivelog

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.mini.drivelog.data.Prefs
import com.mini.drivelog.ui.AppRoot
import com.mini.drivelog.ui.AuthCallbackBus

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        handleDeepLink(intent)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF3E7BFA),
                    background = Color(0xFF111214),
                    surface = Color(0xFF1B1D21),
                    onBackground = Color(0xFFECEEF1),
                    onSurface = Color(0xFFECEEF1)
                )
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    AppRoot()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLink(intent)
    }

    /** drivelog://auth-callback?code=...&state=... 처리 */
    private fun handleDeepLink(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme == "drivelog" && data.host == "auth-callback") {
            val code = data.getQueryParameter("code")
            val state = data.getQueryParameter("state")
            val error = data.getQueryParameter("error")
            AuthCallbackBus.deliver(code = code, state = state, error = error)
        } else if (data.scheme == "drivelog" && data.host == "server") {
            // 내 서버의 '앱에 연결' 버튼. 주소만 채워 두고, 연결은 사용자가 화면에서 직접 누른다
            com.mini.drivelog.data.SignalServer.parseBase(data.getQueryParameter("base").orEmpty())?.let {
                com.mini.drivelog.ui.ServerLinkBus.base.value = it
            }
        } else if (data.scheme == "drivelog" && data.host == "ntfy") {
            data.getQueryParameter("topic")?.let { com.mini.drivelog.data.Prefs.ntfyTopic = it }
            data.getQueryParameter("server")?.let { com.mini.drivelog.data.Prefs.ntfyServer = it }
            com.mini.drivelog.service.PollService.start(this)
            android.widget.Toast.makeText(this, "PC 알림 받기를 켰어요", android.widget.Toast.LENGTH_LONG).show()
        }
    }
}
