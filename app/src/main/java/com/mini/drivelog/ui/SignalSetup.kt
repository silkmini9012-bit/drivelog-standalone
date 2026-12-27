package com.mini.drivelog.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mini.drivelog.data.Prefs
import com.mini.drivelog.data.SignalServer
import com.mini.drivelog.data.TeslaApi
import com.mini.drivelog.service.PollService
import kotlinx.coroutines.launch

/**
 * "출발하자마자 알림" 켜기.
 *  ① 테슬라 앱에서 이 앱의 열쇠(가상 키)를 차에 추가 (테슬라 규칙: 실시간 데이터는 열쇠가 있어야 받음)
 *  ② 앱이 서버를 통해 차에 "기어만 보내기" 설정을 보냄 (위치는 안 보냄)
 */
@Composable
fun RealtimeSignalCard(autoTry: Boolean = true) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var on by remember { mutableStateOf(Prefs.telemetryExp > 0L) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var needKey by remember { mutableStateOf(false) }

    fun turnOn(silent: Boolean) {
        if (busy) return
        busy = true
        if (!silent) message = "켜고 있어요…"
        scope.launch {
            try {
                SignalServer.ensureRegistered()
                SignalServer.configureVehicle(Prefs.vin, TeslaApi.validAccessToken())
                on = true
                needKey = false
                message = ""
                PollService.start(context)
            } catch (e: SignalServer.ServerException) {
                needKey = e.reason == "missing_key"
                message = if (needKey) {
                    if (silent) "" else "아직 차에 열쇠가 없어요.\n① 버튼부터 해주세요."
                } else {
                    e.message ?: "안 됐어요. 잠시 뒤 다시 눌러주세요."
                }
            } catch (e: Exception) {
                message = if (silent) "" else (e.message ?: "안 됐어요. 잠시 뒤 다시 눌러주세요.")
            } finally {
                busy = false
            }
        }
    }

    // 이미 열쇠가 있으면 아무것도 안 눌러도 바로 켜진다
    LaunchedEffect(Unit) {
        if (!on && autoTry && Prefs.vin.isNotBlank()) turnOn(silent = true)
    }

    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(
            if (on) "🚗 출발 알림: 켜짐 ✅" else "🚗 출발하자마자 알림 받기",
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        if (on) {
            Text(
                "차가 출발하면 바로 알려드려요.\n" +
                    if (Prefs.telemetryLive) "차가 위치를 직접 보내줘요 ✅\n서버에는 저장하지 않아요." else "차가 위치를 직접 보내는 방식으로\n저절로 바꾸는 중이에요.",
                fontSize = 18.sp,
                lineHeight = 26.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
            )
            return@Column
        }
        Text(
            "두 단계만 하면 돼요.",
            fontSize = 18.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 6.dp)
        )
        StepCard(1, "아래 ① 버튼을 누르면 테슬라 앱이 열려요.\n테슬라 앱 화면의 안내대로 승인해 주세요.\n(차 가까이에서 해야 될 수 있어요)")
        PrimaryButton("① 차에 열쇠 추가하기") {
            val host = Prefs.serverHost.ifBlank { Prefs.domain }
            runCatching {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://tesla.com/_ak/$host"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        StepCard(2, "승인했으면 이 앱으로 돌아와서\n② 버튼을 눌러주세요.")
        PrimaryButton(if (busy) "확인하는 중…" else "② 출발 알림 켜기", enabled = !busy) { turnOn(silent = false) }
        if (message.isNotBlank()) {
            Text(
                message,
                color = MaterialTheme.colorScheme.error,
                fontSize = 19.sp,
                lineHeight = 27.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp)
            )
        }
        TextButton(
            onClick = {
                runCatching {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse("${SignalServer.baseUrl}/privacy"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("서버가 무엇을 저장하나요? (개인정보 처리방침)", fontSize = 16.sp) }
    }
}
