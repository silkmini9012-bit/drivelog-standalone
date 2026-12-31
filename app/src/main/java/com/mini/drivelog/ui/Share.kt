package com.mini.drivelog.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mini.drivelog.data.DriveDb
import com.mini.drivelog.data.GuestSync
import com.mini.drivelog.data.Prefs
import com.mini.drivelog.data.SignalServer
import com.mini.drivelog.service.PollService
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** 초대 링크로 들어온 값 */
object JoinBus { val invite = MutableStateFlow<SignalServer.Invite?>(null) }

private const val APK_URL = "https://github.com/silkmini9012-bit/drivelog-standalone/releases/download/debug-build/app-debug.apk"
private const val GUIDE_URL = "https://github.com/silkmini9012-bit/drivelog-standalone/blob/main/docs/START.md"

@Composable
private fun Page(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 6.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로") }
            Text(title, fontSize = 21.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 4.dp))
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 10.dp)) {
            content()
            Spacer(Modifier.height(28.dp))
        }
    }
}

@Composable
private fun Body(text: String, dim: Boolean = true, top: Int = 0) = Text(
    text, fontSize = 15.sp, lineHeight = 22.sp, modifier = Modifier.padding(top = top.dp),
    color = if (dim) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
)

@Composable
private fun Heading(text: String) = Text(text, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 22.dp, bottom = 6.dp))

@Composable
private fun Option(icon: ImageVector, title: String, desc: String, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(18.dp)).background(c.surface).clickable(onClick = onClick).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(13.dp)).background(c.secondaryContainer), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = c.onSecondaryContainer)
        }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Body(desc, top = 3)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = c.onSurfaceVariant)
    }
}

@Composable
private fun Fact(label: String, value: String) = Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
    Text(label, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.3f))
    Text(value, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.weight(0.7f))
}

@Composable
private fun Step(n: Int, title: String, desc: String) = Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
    Box(Modifier.size(28.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
        Text("$n", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSecondaryContainer)
    }
    Column(Modifier.weight(1f).padding(start = 12.dp)) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Body(desc, top = 2)
    }
}

@Composable
private fun Big(text: String, enabled: Boolean = true, onClick: () -> Unit) = Button(
    onClick = onClick, enabled = enabled, shape = RoundedCornerShape(16.dp),
    modifier = Modifier.fillMaxWidth().padding(top = 14.dp).height(56.dp)
) { Text(text, fontSize = 17.sp, fontWeight = FontWeight.Bold) }

@Composable
private fun Agree(text: String, checked: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surface)
        .clickable { onChange(!checked) }.padding(end = 14.dp, top = 6.dp, bottom = 6.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    Checkbox(checked = checked, onCheckedChange = onChange)
    Text(text, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.weight(1f))
}

/** 설정 → 공유하기: 두 가지 방법을 먼저 고른다 */
@Composable
fun ShareScreen(onBack: () -> Unit) {
    var page by remember { mutableIntStateOf(0) }
    when (page) {
        1 -> ShareMyCar { page = 0 }
        2 -> ShareAppOnly { page = 0 }
        else -> Page("공유하기", onBack) {
            Body("누구에게 줄 건지에 따라 방법이 달라요.")
            Spacer(Modifier.height(8.dp))
            Option(Icons.Outlined.Group, "지인과 내 차 같이 보기", "내 차의 실시간 위치와 주행 기록을 지인 폰에서도 봐요. 지인은 링크만 누르면 돼요.") { page = 1 }
            Option(Icons.Outlined.PhoneAndroid, "앱만 주기", "받는 사람이 자기 테슬라로 따로 써요. 서로의 기록은 안 보여요.") { page = 2 }
            Heading("뭐가 다른가요?")
            InfoCard {
                Text("지인과 내 차 같이 보기", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Fact("보는 차", "내 차")
                Fact("계정", "내 것을 그대로 써요. 비밀번호와 키는 지인에게 안 가요")
                Fact("지인 준비물", "안드로이드 폰만. 2분이면 끝나요")
                Fact("테슬라 요금", "늘지 않아요")
            }
            InfoCard {
                Text("앱만 주기", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Fact("보는 차", "받는 사람의 차")
                Fact("계정", "받는 사람의 테슬라·구글 계정")
                Fact("받는 사람 준비물", "해외 결제 카드, 구글 계정. 30분쯤 걸려요")
                Fact("내 기록", "받는 사람에게 전혀 안 보여요")
            }
        }
    }
}

// ───────── 1. 지인과 내 차 같이 보기 ─────────
@Composable
private fun ShareMyCar(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var ready by remember { mutableStateOf<Boolean?>(null) }
    var guests by remember { mutableStateOf<List<SignalServer.Guest>>(emptyList()) }
    var reload by remember { mutableIntStateOf(0) }
    var name by remember { mutableStateOf("") }
    var history by remember { mutableStateOf(true) }
    var agree by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var link by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var removing by remember { mutableStateOf<SignalServer.Guest?>(null) }

    LaunchedEffect(reload) {
        if (!SignalServer.isRegistered()) return@LaunchedEffect
        try {
            ready = SignalServer.supportsShare()
            while (ready == true) { guests = SignalServer.guests(); message = ""; delay(15_000) }
        } catch (e: SignalServer.ServerException) { message = e.message.orEmpty() }
    }

    Page("지인과 내 차 같이 보기", onBack) {
        if (!SignalServer.isRegistered()) {
            Body("먼저 내 차 연결을 끝내야 초대할 수 있어요. 설정에서 '처음 설정 다시 하기'를 눌러 주세요.", dim = false)
            return@Page
        }
        if (ready == false) {
            InfoCard {
                Text("내 서버를 새 버전으로 바꿔야 해요", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                if (SignalServer.updatesItself) Body("이 서버는 매일 오후 1시쯤 저절로 새 버전이 돼요. 그 뒤에 이 화면을 다시 열면 바로 초대할 수 있어요.", top = 6)
                else {
                    Body("아래 버튼을 누르면 명령이 복사되고 구글 화면이 열려요. 붙여넣고 엔터를 누른 뒤 10분쯤 기다려 주세요. 기록과 차 연결은 그대로예요.", top = 6)
                    Big("명령 복사하고 구글 열기") {
                        copyToClipboard(context, "drivelog", SignalServer.setupCommand())
                        openChromeCustomTab(context, "https://shell.cloud.google.com/?show=terminal")
                    }
                }
                TextButton(onClick = { reload++ }) { Text("다시 확인") }
            }
            return@Page
        }
        if (guests.isNotEmpty()) {
            Text("같이 보는 사람 ${guests.size}명", fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 4.dp))
            guests.forEach { g ->
                InfoCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(g.name, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                            Body((if (g.online) "지금 연결됨" else "마지막 접속 " + java.text.SimpleDateFormat("M월 d일 HH:mm", java.util.Locale.KOREA).format(java.util.Date(g.seenAt))) +
                                if (g.history) "" else " · 지난 기록은 안 보여줌")
                        }
                        TextButton(onClick = { removing = g }) { Text("빼기", color = MaterialTheme.colorScheme.error, fontSize = 16.sp) }
                    }
                }
            }
            Heading("새로 초대하기")
        }
        if (link.isNotBlank()) {
            InfoCard {
                Text("초대 링크를 만들었어요", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Body("24시간 안에, 한 사람만 쓸 수 있어요. 링크를 가진 사람은 차를 볼 수 있으니 그 사람에게만 보내세요.", top = 4)
                Big("링크 다시 보내기") { shareText(context, "초대 보내기", inviteText(link)) }
                TextButton(onClick = { link = ""; name = ""; agree = false; reload++ }, modifier = Modifier.fillMaxWidth()) { Text("다른 사람 초대하기") }
            }
        } else {
            OutlinedTextField(
                value = name, onValueChange = { name = it.take(20) }, singleLine = true, label = { Text("누구인가요?") },
                placeholder = { Text("예: 엄마") }, modifier = Modifier.fillMaxWidth()
            )
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("지난 주행 기록도 보여주기", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Body(if (history) "지금까지의 기록을 모두 볼 수 있어요" else "초대를 받은 뒤의 주행만 볼 수 있어요")
                }
                Switch(checked = history, onCheckedChange = { history = it })
            }
            Agree("이 사람이 차의 실시간 위치와 주행 기록을 보는 데 동의해요. 다른 사람이 이 차를 운전하면 그 사람에게도 알리고 동의를 받을게요.", agree) { agree = it }
            Big(if (busy) "만드는 중…" else "초대 링크 보내기", enabled = agree && !busy && name.isNotBlank() && ready == true) {
                busy = true; message = ""
                scope.launch {
                    try { link = SignalServer.invite(name.trim(), history); shareText(context, "초대 보내기", inviteText(link)) }
                    catch (e: Exception) { message = e.message ?: "잠시 후 다시 눌러 주세요." }
                    busy = false
                }
            }
        }
        if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.error, fontSize = 15.sp, modifier = Modifier.padding(top = 10.dp))

        Heading("지인은 이렇게 해요")
        Step(1, "받은 링크 누르기", "카카오톡으로 받은 링크를 누르면 안내 화면이 열려요.")
        Step(2, "앱 설치", "'DriveLog 받기'를 눌러 설치해요.")
        Step(3, "초대 열기", "안내 화면으로 돌아와 '앱에서 초대 열기'를 누르고 동의하면 끝이에요.")
        Heading("지인에게 보이는 것")
        Body("실시간 위치와 속도, 출발·주차 알림, 주행 경로와 재생, 배터리와 충전 기록이에요.")
        Heading("지인이 못 하는 것")
        Body("차 문 열기나 시동 같은 조작, 차 설정 바꾸기, 다른 사람 초대하기는 안 돼요. 내 테슬라 비밀번호, 로그인 정보, 앱 키도 지인에게 가지 않아요.")
        Heading("알아두세요")
        Body("지난 기록은 내 폰에서 지인 폰으로 바로 가요. 내 폰이 꺼져 있으면 켜진 뒤에 저절로 이어서 받아요.\n집·회사 같은 내 장소와 주차 층은 폰마다 따로 저장돼요.\n'빼기'를 누르면 바로 끊기고, 지인 폰에 받아 둔 기록도 인터넷에 연결되면 지워져요.")
    }
    removing?.let { g ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("${g.name}님을 뺄까요?") },
            text = { Text("바로 볼 수 없게 되고, 그 폰에 받아 둔 기록도 지워져요. 다시 보려면 새로 초대해야 해요.") },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    scope.launch {
                        runCatching { SignalServer.removeGuest(g.id) }.onFailure { message = it.message.orEmpty() }
                        reload++; guests = guests.filter { it.id != g.id }
                    }
                }) { Text("빼기", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("취소") } }
        )
    }
}

private fun inviteText(link: String): String =
    "${Prefs.vehicleName.ifBlank { "내 테슬라" }} 위치와 주행 기록을 같이 봐요.\n아래 링크를 누르고 순서대로 하면 돼요. (안드로이드 폰만, 24시간 안에)\n\n$link"

// ───────── 2. 앱만 주기 ─────────
@Composable
private fun ShareAppOnly(onBack: () -> Unit) {
    val context = LocalContext.current
    Page("앱만 주기", onBack) {
        Body("받는 사람이 자기 테슬라, 자기 구글 서버, 자기 폰으로 혼자 써요. 내 차와 내 기록은 그 사람에게 안 보이고, 나도 그 사람 것을 볼 수 없어요.", dim = false)
        Big("앱과 설명 보내기") {
            shareText(context, "앱 보내기", """
                테슬라 주행을 저절로 기록해 주는 앱이에요. (안드로이드)

                1. 앱 받기: $APK_URL
                2. 설치하고 앱에 나오는 순서대로 하면 돼요. 30분쯤 걸려요.
                3. 준비물: 테슬라 계정, 구글 계정, 해외 결제되는 카드

                자세한 설명: $GUIDE_URL
                내 테슬라 계정과 내 구글 서버만 쓰는 방식이라 기록은 본인만 볼 수 있어요.
            """.trimIndent())
        }
        Heading("받는 사람이 준비할 것")
        Step(1, "테슬라 계정", "차가 등록된 계정이에요. 테슬라 앱에서 다단계 인증을 켜 두세요.")
        Step(2, "구글 계정", "2단계 인증이 켜져 있어야 해요.")
        Step(3, "해외 결제되는 카드", "테슬라와 구글이 본인 확인용으로 카드를 요구해요.")
        Heading("받는 사람이 하는 순서")
        Step(1, "앱 설치", "보낸 링크로 받아요. 설치를 막는 창이 뜨면 이 출처를 허용해요.")
        Step(2, "내 서버 만들기 (15분쯤)", "앱이 복사해 준 명령을 구글 화면에 붙여넣고, 나온 숫자를 앱에 넣어요.")
        Step(3, "테슬라에 등록 (10분쯤)", "앱이 여는 테슬라 화면에서 카드와 약관만 직접 해요. 글자는 앱이 채워요.")
        Step(4, "테슬라 로그인하고 차 고르기", "본인 계정으로 로그인해요.")
        Step(5, "차에 열쇠 추가", "테슬라 앱이 열리면 승인해요. 그다음부터 저절로 기록돼요.")
        Heading("돈이 드나요?")
        Body("테슬라는 매달 10달러까지 무료라 보통 0원이에요. 구글은 90일 무료 체험이고, 끝난 뒤에도 쓰려면 받는 사람이 직접 유료 계정으로 바꿔야 해요. 무료 등급 크기라 보통 0원이지만, 바꾸기 전에 구글 요금 보고서를 확인하라고 알려 주세요.")
        Heading("하지 마세요")
        Body("내 테슬라 비밀번호나 구글 명령(코드)을 보내지 마세요. 앱만 주면 돼요. 내 차를 보여주고 싶으면 '지인과 내 차 같이 보기'를 쓰세요.")
    }
}

// ───────── 초대받은 폰 ─────────
@Composable
fun JoinScreen(onClose: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val invite by JoinBus.invite.collectAsState()
    var pasted by remember { mutableStateOf("") }
    var agree by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var joined by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val close = { JoinBus.invite.value = null; if (joined) onDone() else onClose() }

    Page("같이 보기 초대", close) {
        if (joined) { JoinDone(close); return@Page }
        val blocked = remember {
            when {
                Prefs.guest -> "이 폰은 이미 다른 차를 같이 보고 있어요. 새 초대를 받으려면 설정에서 '그만 보기'를 먼저 눌러 주세요."
                Prefs.setupDone || Prefs.refreshToken.isNotBlank() -> "이 폰은 이미 내 차를 기록하고 있어요. 한 폰에서는 한 가지만 할 수 있어요. 다른 폰에서 초대를 열어 주세요."
                !DriveDb.get(context).isEmpty() -> "이 폰에 다른 차의 기록이 남아 있어요. 섞이지 않게, 앱을 지웠다 다시 깔고 초대를 열어 주세요. (앱을 지우면 남은 기록도 지워져요)"
                else -> ""
            }
        }
        if (blocked.isNotBlank()) { Body(blocked, dim = false); Big("닫기", onClick = close); return@Page }
        val now = invite
        if (now == null) {
            Body("받은 초대 글이나 링크를 그대로 붙여넣으세요.", dim = false)
            OutlinedTextField(
                value = pasted, onValueChange = { pasted = it; message = "" }, placeholder = { Text("https://…/join#…") },
                maxLines = 4, modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 90.dp)
            )
            Big("다음", enabled = pasted.isNotBlank()) {
                SignalServer.parseInvite(pasted)?.let { JoinBus.invite.value = it } ?: run { message = "초대 링크를 못 찾았어요. 받은 글 전체를 복사해서 붙여넣어 주세요." }
            }
        } else {
            Text("지인의 차를 같이 봐요", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Body("테슬라 계정이나 카드 없이 바로 볼 수 있어요.", top = 4)
            Heading("볼 수 있는 것")
            Body("차의 실시간 위치, 출발·주차 알림, 주행 기록과 충전 기록이에요. 차를 조작할 수는 없어요.")
            Heading("먼저 읽어 주세요")
            Body("받은 기록은 이 폰에 저장돼요. 차 주인이 언제든 끊을 수 있고, 그러면 이 폰의 기록도 지워져요.")
            Agree("내가 이 차를 운전하면 그때의 위치와 주행 기록을 차 주인과 같이 보는 사람들이 볼 수 있다는 데 동의해요. 차 주인의 위치를 다른 사람에게 알리지 않을게요.", agree) { agree = it }
            Big(if (busy) "들어가는 중…" else "동의하고 시작하기", enabled = agree && !busy) {
                busy = true; message = ""
                scope.launch {
                    try { SignalServer.join(now); joined = true; PollService.start(context) }
                    catch (e: Exception) { message = e.message ?: "연결이 안 됐어요. 잠시 후 다시 눌러 주세요." }
                    busy = false
                }
            }
        }
        if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.error, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.padding(top = 10.dp))
    }
}

@Composable
private fun JoinDone(onDone: () -> Unit) {
    val context = LocalContext.current
    val status by GuestSync.status.collectAsState()
    val notif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    var tick by remember { mutableIntStateOf(0) }
    val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    val batteryOk = remember(tick) { power.isIgnoringBatteryOptimizations(context.packageName) }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) notif.launch(Manifest.permission.POST_NOTIFICATIONS)
        while (true) { delay(1500); tick++ }
    }
    Text("연결됐어요", fontSize = 20.sp, fontWeight = FontWeight.Bold)
    Body(status.ifBlank { "차 주인 폰에서 지난 기록을 받고 있어요…" }, dim = false, top = 6)
    if (!batteryOk) {
        Heading("하나만 더 해 주세요")
        Body("폰이 잠들어도 출발·주차 알림이 오게 하려면 아래를 누르고 허용해 주세요.")
        Big("알림이 늦지 않게 하기") {
            runCatching { context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))) }
        }
        TextButton(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text("나중에 하고 기록 보기", fontSize = 16.sp) }
    } else Big("기록 보러 가기", onClick = onDone)
}

/** 같이 보는 폰의 설정 화면에 나오는 부분 */
@Composable
fun GuestSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status by GuestSync.status.collectAsState()
    var confirm by remember { mutableStateOf(false) }
    InfoCard {
        Text("${Prefs.vehicleName.ifBlank { "지인의 차" }}, 같이 보는 중", fontSize = 19.sp, fontWeight = FontWeight.Bold)
        Body("초대받아 보기만 하는 폰이에요. 차 조작이나 차 설정은 할 수 없어요.", top = 4)
        if (status.isNotBlank()) Body(status, dim = false, top = 8)
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { PollService.instance?.syncNow() ?: PollService.start(context) }) { Text("기록 다시 맞추기", fontSize = 16.sp) }
            TextButton(onClick = { confirm = true }) { Text("그만 보기", fontSize = 16.sp, color = MaterialTheme.colorScheme.error) }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("그만 볼까요?") },
        text = { Text("이 폰에 받아 둔 기록이 지워지고 알림도 안 와요. 다시 보려면 차 주인에게 새 초대를 받아야 해요.") },
        confirmButton = {
            TextButton(onClick = { confirm = false; scope.launch { SignalServer.leave(); PollService.stop(context); GuestSync.end(context) } }) { Text("그만 보기", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("취소") } }
    )
}

/** 첫 화면에서 초대받은 사람이 들어가는 곳 */
@Composable
fun InvitedEntry(onClick: () -> Unit) = Option(Icons.Outlined.Group, "초대 링크로 들어가기", "지인의 차를 같이 보는 분은 여기로. 준비물 없이 바로 돼요.", onClick)

/** 설정 화면의 '공유하기' */
@Composable
fun ShareEntry(onClick: () -> Unit) = Option(Icons.Outlined.Group, "공유하기", "지인과 내 차를 같이 보거나, 앱만 줄 수 있어요.", onClick)
