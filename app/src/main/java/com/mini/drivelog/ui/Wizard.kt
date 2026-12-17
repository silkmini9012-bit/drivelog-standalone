package com.mini.drivelog.ui

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mini.drivelog.data.KeyManager
import com.mini.drivelog.data.Prefs
import com.mini.drivelog.data.TeslaApi
import com.mini.drivelog.data.TeslaApiException
import com.mini.drivelog.data.VehicleInfo
import com.mini.drivelog.service.PollService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.security.SecureRandom

// 화면 순서 (화면 하나에 큰 버튼 하나)
// 0 시작 → 1 준비(자동) → 2 GitHub 이름 → 3 저장소 만들기 →
// 4·5·6 파일 올리기 3번 → 7 주소 켜기+자동 확인 → 8 테슬라 등록 →
// 9 코드 붙여넣고 연결 → 10 테슬라 로그인 → 11 차 고르기 → 12 끝
private const val TOTAL_SCREENS = 13

private val REDIRECT_HTML = """
<!DOCTYPE html>
<html lang="ko">
<head><meta charset="utf-8"><title>DriveLog 연결</title></head>
<body>
<p>DriveLog 앱으로 돌아가는 중입니다…</p>
<p><a id="open" href="#">앱이 안 열리면 여기를 누르세요</a></p>
<script>
  var target = 'drivelog://auth-callback' + window.location.search;
  document.getElementById('open').href = target;
  window.location.replace(target);
</script>
</body>
</html>
""".trimIndent()

private data class WebTask(val title: String, val guide: String, val url: String, val autofill: String? = null)

@Composable
private fun Explain(text: String) {
    Text(
        text = text,
        fontSize = 21.sp,
        lineHeight = 30.sp,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)
    )
}

@Composable
private fun SecondaryButton(text: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth().height(56.dp)) {
        Text(text, fontSize = 18.sp)
    }
}

/**
 * 처음 설정 안내.
 * 원칙: 화면마다 큰 버튼 하나, 어려운 말과 기술 값은 보여주지 않는다.
 * 사용자는 "여기를 누르세요"를 누르고, 로그인하고, 초록 버튼만 누르면 된다.
 */
@Composable
fun WizardScreen(onDone: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var screen by remember { mutableIntStateOf(Prefs.wizardStep.coerceIn(0, TOTAL_SCREENS - 1)) }
    var webTask by remember { mutableStateOf<WebTask?>(null) }
    // 웹 화면을 다녀온 화면 번호. 돌아오면 "다 했어요" 버튼으로 바뀐다.
    var returnedFrom by remember { mutableIntStateOf(-1) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    fun go(next: Int) {
        screen = next.coerceIn(0, TOTAL_SCREENS - 1)
        Prefs.wizardStep = screen
        error = ""
    }

    val username = remember { mutableStateOf(Prefs.domain.removeSuffix(".github.io")) }
    val user = username.value.trim().lowercase()
    val domain = "$user.github.io"
    val repo = domain

    fun fileUrl(filename: String, content: String): String =
        "https://github.com/$user/$repo/new/main" +
            "?filename=${Uri.encode(filename)}&value=${Uri.encode(content)}"

    // 테슬라 로그인 결과 받기 (10번 화면)
    val callback by AuthCallbackBus.callbacks.collectAsState()
    LaunchedEffect(callback) {
        val cb = callback ?: return@LaunchedEffect
        AuthCallbackBus.consume()
        if (screen != 10) return@LaunchedEffect
        when {
            cb.error != null -> error = "로그인이 안 됐어요. 다시 눌러서 로그인해 주세요."
            cb.code.isNullOrEmpty() -> error = "로그인이 안 됐어요. 다시 눌러서 로그인해 주세요."
            cb.state != Prefs.oauthState -> error = "로그인이 안 됐어요. 다시 눌러서 로그인해 주세요."
            else -> {
                busy = true
                try {
                    TeslaApi.exchangeCode(
                        code = cb.code,
                        redirectUri = "https://${Prefs.domain}/auth/callback.html"
                    )
                    go(11)
                } catch (e: TeslaApiException) {
                    error = "연결이 안 됐어요. 다시 눌러서 로그인해 주세요."
                } finally {
                    busy = false
                }
            }
        }
    }

    webTask?.let { task ->
        WebGuideScreen(
            title = task.title,
            guide = task.guide,
            url = task.url,
            autofillJs = task.autofill,
            onClose = {
                returnedFrom = screen
                webTask = null
            }
        )
        return
    }

    // 웹 화면을 여는 화면 공통: 처음엔 "여기를 누르세요", 다녀오면 "다 했어요"
    @Composable
    fun OpenThenDone(
        openLabel: String = "👉 여기를 누르세요",
        task: WebTask,
        next: Int
    ) {
        if (returnedFrom == screen) {
            PrimaryButton("✅ 다 했어요, 다음으로") { go(next) }
            SecondaryButton("다시 열기") { webTask = task }
        } else {
            PrimaryButton(openLabel) { webTask = task }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        when (screen) {
            // ------------------------------------------------ 0. 시작
            0 -> {
                StepHeader(1, TOTAL_SCREENS, "안녕하세요 👋", "")
                Explain("테슬라 운전 기록을\n폰만으로 기록해요.\n컴퓨터는 필요 없어요.")
                Spacer(Modifier.height(16.dp))
                PrimaryButton("👉 시작하기") { go(1) }
            }

            // ------------------------------------------------ 1. 준비 (자동)
            1 -> {
                StepHeader(2, TOTAL_SCREENS, "준비하고 있어요", "")
                var ready by remember { mutableStateOf(Prefs.publicKeyPem.isNotEmpty()) }
                LaunchedEffect(Unit) {
                    if (!ready) {
                        delay(600)
                        val pair = KeyManager.generate()
                        Prefs.publicKeyPem = pair.publicKeyPem
                        Prefs.privateKeyPem = pair.privateKeyPem
                        Prefs.partnerRegistered = false
                        ready = true
                    }
                }
                if (ready) {
                    Explain("준비 끝났어요 ✅")
                    Spacer(Modifier.height(16.dp))
                    PrimaryButton("👉 다음") { go(2) }
                } else {
                    Spacer(Modifier.height(24.dp))
                    CircularProgressIndicator(modifier = Modifier.size(56.dp))
                    Explain("잠시만 기다려 주세요…")
                }
            }

            // ------------------------------------------------ 2. GitHub 이름
            2 -> {
                StepHeader(3, TOTAL_SCREENS, "GitHub 이름 적기", "")
                Explain("GitHub에서 쓰는\n내 이름을 적어주세요.")
                OutlinedTextField(
                    value = username.value,
                    onValueChange = { username.value = it.trim() },
                    label = { Text("내 GitHub 이름", fontSize = 18.sp) },
                    placeholder = { Text("예: mini9012", fontSize = 20.sp) },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 22.sp),
                    modifier = Modifier.fillMaxWidth().height(76.dp)
                )
                Spacer(Modifier.height(16.dp))
                val valid = username.value.matches(Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?$"))
                PrimaryButton("👉 다음", enabled = valid) {
                    Prefs.domain = domain
                    go(3)
                }
                SecondaryButton("GitHub 계정이 없어요") {
                    webTask = WebTask(
                        "GitHub 가입하기",
                        "가입하고 나서, 만든 이름을 앱에 적어주세요.",
                        "https://github.com/signup"
                    )
                }
            }

            // ------------------------------------------------ 3. 저장소 만들기
            3 -> {
                StepHeader(4, TOTAL_SCREENS, "GitHub에 올리기", "")
                Explain("GitHub 페이지가 열려요.\n로그인하고, 아래쪽 초록색 버튼을 누르세요.")
                Spacer(Modifier.height(16.dp))
                OpenThenDone(
                    task = WebTask(
                        "GitHub에 올리기",
                        "로그인하고 아래쪽 초록색 버튼을 누르세요. 끝나면 왼쪽 위 닫기를 누르세요.",
                        "https://github.com/new?name=$repo&visibility=public"
                    ),
                    next = 4
                )
            }

            // ------------------------------------------------ 4~6. 파일 올리기
            4, 5, 6 -> {
                val index = screen - 4
                StepHeader(screen + 1, TOTAL_SCREENS, "파일 올리기 ${index + 1} / 3", "")
                Explain("페이지가 열리면\n아래쪽 초록색 Commit 버튼만 누르세요.\n내용은 이미 채워져 있어요.")
                Spacer(Modifier.height(16.dp))
                val (filename, content) = when (index) {
                    0 -> ".nojekyll" to ""
                    1 -> ".well-known/appspecific/com.tesla.3p.public-key.pem" to Prefs.publicKeyPem
                    else -> "auth/callback.html" to REDIRECT_HTML
                }
                OpenThenDone(
                    task = WebTask(
                        "파일 올리기 ${index + 1} / 3",
                        "아래쪽 초록색 Commit 버튼만 누르세요. 끝나면 왼쪽 위 닫기를 누르세요.",
                        fileUrl(filename, content)
                    ),
                    next = screen + 1
                )
            }

            // ------------------------------------------------ 7. 주소 켜기 + 자동 확인
            7 -> {
                StepHeader(8, TOTAL_SCREENS, "주소 켜기", "")
                var checking by remember { mutableStateOf(false) }
                var failed by remember { mutableStateOf(false) }
                if (checking) {
                    Explain("확인하고 있어요…\n잠시만 기다려 주세요.")
                    Spacer(Modifier.height(24.dp))
                    CircularProgressIndicator(modifier = Modifier.size(56.dp))
                } else if (failed) {
                    Explain("아직 안 됐어요 😢\n1분쯤 기다렸다가\n아래 버튼을 다시 눌러주세요.")
                    Spacer(Modifier.height(16.dp))
                    PrimaryButton("👉 다시 확인하기") {
                        checking = true
                        failed = false
                    }
                    SecondaryButton("주소 켜는 페이지 다시 열기") {
                        webTask = WebTask(
                            "주소 켜기",
                            "Branch에서 main을 고르고 Save를 누르세요. 끝나면 왼쪽 위 닫기를 누르세요.",
                            "https://github.com/$user/$repo/settings/pages"
                        )
                    }
                } else if (returnedFrom == screen) {
                    Explain("다 하셨으면\n아래 버튼을 눌러주세요.\n앱이 자동으로 확인해요.")
                    Spacer(Modifier.height(16.dp))
                    PrimaryButton("👉 확인하기") { checking = true }
                    SecondaryButton("다시 열기") {
                        webTask = WebTask(
                            "주소 켜기",
                            "Branch에서 main을 고르고 Save를 누르세요. 끝나면 왼쪽 위 닫기를 누르세요.",
                            "https://github.com/$user/$repo/settings/pages"
                        )
                    }
                } else {
                    Explain("페이지가 열리면\nBranch에서 main을 고르고\nSave를 누르세요.")
                    Spacer(Modifier.height(16.dp))
                    PrimaryButton("👉 여기를 누르세요") {
                        webTask = WebTask(
                            "주소 켜기",
                            "Branch에서 main을 고르고 Save를 누르세요. 끝나면 왼쪽 위 닫기를 누르세요.",
                            "https://github.com/$user/$repo/settings/pages"
                        )
                    }
                }
                LaunchedEffect(checking) {
                    if (!checking) return@LaunchedEffect
                    try {
                        val fetched = TeslaApi.fetchText(
                            "https://${Prefs.domain}/.well-known/appspecific/com.tesla.3p.public-key.pem"
                        )
                        val callbackPage = TeslaApi.fetchText(
                            "https://${Prefs.domain}/auth/callback.html"
                        )
                        if (KeyManager.normalizePem(fetched) == KeyManager.normalizePem(Prefs.publicKeyPem) &&
                            callbackPage.contains("drivelog://auth-callback")
                        ) {
                            go(8)
                        } else {
                            failed = true
                        }
                    } catch (e: TeslaApiException) {
                        failed = true
                    } finally {
                        checking = false
                    }
                }
            }

            // ------------------------------------------------ 8. 테슬라 등록
            8 -> {
                StepHeader(9, TOTAL_SCREENS, "테슬라에 등록하기", "")
                Explain("테슬라 페이지가 열려요.\n로그인만 하면 서식은 자동으로 채워져요.\n제출 버튼만 누르세요.")
                Spacer(Modifier.height(16.dp))
                OpenThenDone(
                    task = WebTask(
                        "테슬라에 등록하기",
                        "로그인하고 제출 버튼만 누르세요. 끝나면 왼쪽 위 닫기를 누르세요.",
                        "https://developer.tesla.com/",
                        autofill = teslaDevAutofillJs(Prefs.domain)
                    ),
                    next = 9
                )
                var showFallback by remember { mutableStateOf(false) }
                SecondaryButton(if (showFallback) "접기" else "안 채워졌으면 여기를 누르세요") {
                    showFallback = !showFallback
                }
                if (showFallback) {
                    Text(
                        "아래 것들을 하나씩 복사해서\n테슬라 페이지 칸에 붙여넣으세요.",
                        fontSize = 18.sp,
                        lineHeight = 26.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                    CopyRow("앱 이름 칸", "DriveLog 단독", monospace = false)
                    CopyRow("설명 칸", "개인 차량 주행/충전 기록을 본인 기기에만 저장하는 개인용 로거", monospace = false)
                    CopyRow("주소 칸 (Allowed Origins)", "https://${Prefs.domain}")
                    CopyRow("돌아올 주소 칸 (Redirect URIs)", "https://${Prefs.domain}/auth/callback.html")
                    CopyRow("체크할 항목", "openid, offline_access, vehicle_device_data, vehicle_location")
                }
            }

            // ------------------------------------------------ 9. 코드 붙여넣고 연결
            9 -> {
                StepHeader(10, TOTAL_SCREENS, "코드 붙여넣기", "")
                var clientId by remember { mutableStateOf(Prefs.clientId) }
                var clientSecret by remember { mutableStateOf(Prefs.clientSecret) }
                Explain("테슬라 페이지에 나온\n두 개의 코드를 붙여넣으세요.")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = clientId,
                        onValueChange = { clientId = it },
                        label = { Text("첫 번째 코드 (Client ID)", fontSize = 16.sp) },
                        singleLine = true,
                        textStyle = TextStyle(fontSize = 18.sp),
                        modifier = Modifier.weight(1f).height(72.dp)
                    )
                    TextButton(onClick = {
                        clipboard.getText()?.text?.let { clientId = it.trim() }
                    }) { Text("붙여넣기", fontSize = 18.sp, fontWeight = FontWeight.Bold) }
                }
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = clientSecret,
                        onValueChange = { clientSecret = it },
                        label = { Text("두 번째 코드 (Client Secret)", fontSize = 16.sp) },
                        singleLine = true,
                        textStyle = TextStyle(fontSize = 18.sp),
                        modifier = Modifier.weight(1f).height(72.dp)
                    )
                    TextButton(onClick = {
                        clipboard.getText()?.text?.let { clientSecret = it.trim() }
                    }) { Text("붙여넣기", fontSize = 18.sp, fontWeight = FontWeight.Bold) }
                }
                Spacer(Modifier.height(20.dp))
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(56.dp))
                    Explain("연결하고 있어요…")
                } else {
                    PrimaryButton(
                        "👉 연결하기",
                        enabled = clientId.isNotBlank() && clientSecret.isNotBlank()
                    ) {
                        Prefs.clientId = clientId.trim()
                        Prefs.clientSecret = clientSecret.trim()
                        if (Prefs.partnerRegistered) {
                            go(10)
                        } else {
                            busy = true
                            error = ""
                            scope.launch {
                                try {
                                    val token = TeslaApi.partnerToken(Prefs.clientId, Prefs.clientSecret)
                                    TeslaApi.registerPartner(token, Prefs.domain)
                                    Prefs.partnerRegistered = true
                                    go(10)
                                } catch (e: TeslaApiException) {
                                    error = "연결이 안 됐어요 😢\n코드를 제대로 붙여넣었는지 확인하고\n다시 눌러주세요."
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    }
                }
            }

            // ------------------------------------------------ 10. 테슬라 로그인
            10 -> {
                StepHeader(11, TOTAL_SCREENS, "테슬라 로그인하기", "")
                Explain("테슬라 로그인 페이지가 열려요.\n로그인만 하세요.")
                Spacer(Modifier.height(16.dp))
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(56.dp))
                    Explain("연결하고 있어요…")
                } else {
                    PrimaryButton("👉 로그인 열기") {
                        val state = ByteArray(16).also { SecureRandom().nextBytes(it) }
                            .joinToString("") { "%02x".format(it) }
                        Prefs.oauthState = state
                        val url = Uri.parse("https://auth.tesla.com/oauth2/v3/authorize").buildUpon()
                            .appendQueryParameter("client_id", Prefs.clientId)
                            .appendQueryParameter("locale", "ko-KR")
                            .appendQueryParameter("prompt", "login")
                            .appendQueryParameter("redirect_uri", "https://${Prefs.domain}/auth/callback.html")
                            .appendQueryParameter("response_type", "code")
                            .appendQueryParameter("scope", TeslaApi.SCOPES)
                            .appendQueryParameter("state", state)
                            .build()
                            .toString()
                        webTask = WebTask(
                            "테슬라 로그인하기",
                            "로그인하고 허용 버튼을 누르세요.",
                            url
                        )
                    }
                    if (Prefs.refreshToken.isNotEmpty()) {
                        SecondaryButton("이미 로그인했어요, 다음으로") { go(11) }
                    }
                }
            }

            // ------------------------------------------------ 11. 차 고르기
            11 -> {
                StepHeader(12, TOTAL_SCREENS, "내 차 고르기", "")
                var vehicles by remember { mutableStateOf<List<VehicleInfo>>(emptyList()) }
                var loading by remember { mutableStateOf(true) }
                LaunchedEffect(Unit) {
                    try {
                        vehicles = TeslaApi.listVehicles()
                        if (vehicles.isEmpty()) error = "차가 안 보여요 😢\n테슬라 계정에 차가 있는지 확인해 주세요."
                    } catch (e: TeslaApiException) {
                        error = "차를 못 찾았어요 😢\n잠시 후 다시 들어와 주세요."
                    } finally {
                        loading = false
                    }
                }
                if (loading) {
                    Explain("차를 찾고 있어요…")
                    Spacer(Modifier.height(24.dp))
                    CircularProgressIndicator(modifier = Modifier.size(56.dp))
                } else {
                    Explain("기록할 차를 눌러주세요.")
                    vehicles.forEach { vehicle ->
                        Spacer(Modifier.height(12.dp))
                        PrimaryButton("🚗 ${vehicle.displayName}") {
                            Prefs.vin = vehicle.vin
                            Prefs.vehicleName = vehicle.displayName
                            Prefs.setupDone = true
                            PollService.start(context)
                            go(12)
                        }
                    }
                }
            }

            // ------------------------------------------------ 12. 끝
            else -> {
                StepHeader(13, TOTAL_SCREENS, "끝났어요 🎉", "")
                Explain("이제 운전하면\n자동으로 기록돼요.")
                Spacer(Modifier.height(16.dp))
                PrimaryButton("👉 기록 보러 가기") {
                    Prefs.wizardStep = 0
                    onDone()
                }
            }
        }

        if (error.isNotEmpty()) {
            Spacer(Modifier.height(20.dp))
            Text(
                error,
                color = MaterialTheme.colorScheme.error,
                fontSize = 20.sp,
                lineHeight = 28.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }

        Spacer(Modifier.height(32.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            if (screen > 0) {
                TextButton(onClick = { go(screen - 1) }) {
                    Text("← 뒤로", fontSize = 18.sp)
                }
            } else {
                Spacer(Modifier.height(1.dp))
            }
            if (Prefs.setupDone && screen != 12) {
                TextButton(onClick = onDone) { Text("닫기", fontSize = 18.sp) }
            }
        }
    }
}
