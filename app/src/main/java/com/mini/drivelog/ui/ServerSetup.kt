package com.mini.drivelog.ui

import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mini.drivelog.data.Prefs
import com.mini.drivelog.data.SignalServer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** 서버 페이지의 '앱에 연결' 버튼으로 들어온 주소 */
object ServerLinkBus { val base = MutableStateFlow("") }

/** 설정 2번째 화면: 내 구글 계정에 내 서버 만들기 (사람마다 하나씩) */
@Composable
fun MyServerSetup(onConnected: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val linked by ServerLinkBus.base.collectAsState()
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    LaunchedEffect(linked) {
        if (linked.isNotBlank()) input = linked.removePrefix("https://").substringBefore(".sslip").replace('-', '.')
    }

    fun center(size: Int = 18) = TextStyle(fontSize = size.sp, lineHeight = (size * 1.45).sp, textAlign = TextAlign.Center)

    Column(Modifier.fillMaxWidth()) {
        Text(
            "내 기록은 나만 봐야 하니까\n내 구글 계정에 내 서버를 만들어요.\n한 번만 하면 돼요.",
            style = center(21), modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)
        )
        StepCard(1, "구글 클라우드에 가입하세요.\n(이미 했으면 건너뛰세요)\n카드는 본인 확인용이에요. 무료 체험 90일 동안은 돈이 안 나가요.")
        PrimaryButton("① 구글 클라우드 가입하기") { openChromeCustomTab(context, "https://console.cloud.google.com/freetrial") }
        Spacer(Modifier.height(16.dp))
        StepCard(2, "아래 버튼을 누르면 명령이 복사되고\n구글의 검은 화면이 열려요.\n검은 화면을 꾹 눌러 붙여넣고 엔터를 누르세요.\n승인하라는 창이 나오면 승인하세요.")
        PrimaryButton("② 명령 복사하고 구글 열기") {
            clipboard.setText(AnnotatedString(SignalServer.setupCommand()))
            openChromeCustomTab(context, "https://shell.cloud.google.com/?show=terminal")
        }
        TextButton(
            onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, "컴퓨터에서 https://shell.cloud.google.com 을 열고 아래 한 줄을 붙여넣은 뒤 엔터\n\n${SignalServer.setupCommand()}")
                runCatching { context.startActivity(Intent.createChooser(send, "나에게 보내기")) }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("폰에서 붙여넣기가 어려우면: 컴퓨터로 보내기", fontSize = 16.sp) }
        Text(
            "이 명령은 비밀번호처럼 나만 갖고 있으세요.",
            style = center(15), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(16.dp))
        StepCard(3, "10분쯤 기다리면 노란 숫자가 나와요.\n그 숫자를 아래에 넣으세요.\n(예: 12.34.56.78)")
        OutlinedTextField(
            value = input,
            onValueChange = { input = it; message = "" },
            singleLine = true,
            textStyle = center(22),
            placeholder = { Text("노란 숫자") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
        )
        PrimaryButton(if (busy) "연결하는 중…" else "③ 내 서버에 연결", enabled = !busy) {
            val base = SignalServer.parseBase(input)
            if (base == null) {
                message = "숫자 네 묶음이 필요해요.\n예: 12.34.56.78"
            } else {
                busy = true
                message = ""
                scope.launch {
                    val before = Prefs.serverBase
                    Prefs.serverBase = base
                    try {
                        if (!SignalServer.alive()) throw Exception("서버가 아직 안 켜졌거나 숫자가 달라요.\n숫자를 확인하고 몇 분 뒤 다시 눌러주세요.")
                        SignalServer.ensureRegistered()
                        ServerLinkBus.base.value = ""
                        onConnected()
                    } catch (e: Exception) {
                        Prefs.serverBase = before
                        message = e.message ?: "연결이 안 됐어요. 잠시 뒤 다시 눌러주세요."
                    } finally {
                        busy = false
                    }
                }
            }
        }
        if (message.isNotBlank()) Text(
            message, style = center(19), color = MaterialTheme.colorScheme.error,
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp)
        )
        Spacer(Modifier.height(16.dp))
        Text(
            "90일 체험이 끝나면 구글에서 '유료 계정으로 업그레이드'를 한 번 해야 서버가 안 멈춰요. " +
                "이 서버는 구글 무료 등급 크기라 업그레이드한 뒤에도 보통 0원이에요. 요금이 생기면 구글이 메일로 알려줘요. 끝나기 전에 앱이 알려드려요.",
            style = center(15), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), modifier = Modifier.fillMaxWidth()
        )
    }
}
