package com.mini.drivelog.ui

import android.Manifest
import android.accounts.AccountManager
import android.content.pm.PackageManager
import android.net.Uri
import android.webkit.CookieManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mini.drivelog.data.GithubApi
import com.mini.drivelog.data.GithubDeviceApi
import com.mini.drivelog.data.GithubJsApi
import com.mini.drivelog.data.GithubWebApi
import com.mini.drivelog.data.KeyManager
import com.mini.drivelog.data.Prefs
import com.mini.drivelog.data.SignalServer
import com.mini.drivelog.data.TeslaApi
import com.mini.drivelog.data.VehicleInfo
import com.mini.drivelog.service.PollService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.security.SecureRandom

// 화면 순서 (화면 하나에 큰 버튼 하나)
// 0 시작 → 1 내 구글 계정에 내 서버 만들고 연결 → 8 테슬라 등록 →
// (2~7 GitHub 단계는 더 이상 쓰지 않음: 공개키·콜백은 서버가 제공) →
// 9 코드 붙여넣고 연결 → 10 테슬라 로그인 → 11 차 고르기 → 12 끝
private const val TOTAL_SCREENS = 13
private const val REAL_STEPS = 7 // 사용자가 실제로 보는 단계 수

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

private data class WebTask(
    val title: String,
    val guide: String,
    val url: String,
    val autofill: String? = null,
    val autofillHost: String? = "developer.tesla.com",
    // true면 로그인된 GitHub 이름을 자동으로 감지한다 (사용자는 아이디를 몰라도 된다)
    val detectGithub: Boolean = false,
    // true면 GitHub 로그인/가입 페이지에서 Google 버튼을 자동으로 눌러준다
    val githubGoogleLogin: Boolean = false,
    // 폰에서 고른 구글 계정 이메일 (구글 로그인 칸 자동 채우기)
    val googleEmail: String = "",
    // true면 페이지에 나온 테슬라 코드 두 개를 앱이 자동으로 읽는다 (복사 불필요)
    val scrapeCodes: Boolean = false,
    // true면 Commit changes를 자동으로 눌러준다 (다이얼로그 확인까지)
    val autoCommit: Boolean = false,
    // 저장소 이름을 주면 Create repository를 자동으로 눌러준다
    val autoCreateRepo: String? = null,
    // true면 Pages Save 완료를 감지해 자동으로 닫고 확인까지 이어간다
    val pagesAuto: Boolean = false,
    // true면 테슬라 등록 폼 제출 버튼을 자동으로 눌러준다
    val teslaAutoSubmit: Boolean = false,
    // true면 테슬라 화면마다 "지금 할 일"을 큰 노란 글씨로 안내한다
    val teslaGuide: Boolean = false,
    // 자동 동작 완료 시 넘어갈 화면 번호 (null이면 수동 닫기)
    val autoNext: Int? = null,
    // GitHub 실제 상태 확인. DONE이 되면 클릭 감지와 무관하게
    // 웹 화면을 닫고 verifyNext 화면으로 자동 진행한다.
    // 파일 단계는 존재가 아니라 내용까지 비교한다 (재설치 시 옛 키 파일 방지).
    val verifyCheck: (suspend () -> GithubApi.Check)? = null,
    val verifyNext: Int? = null,
    // 확인 간격. 파일(raw)은 20초, 저장소(api.github.com)는 30초.
    // 제한(403/429)에 걸리면 60초로 늘린다.
    val verifyIntervalMs: Long = 20_000L,
    // 기존 파일 내용을 이 값으로 교체해야 할 때 편집기에 주입할 내용
    val editorContent: String? = null,
    // 수동 완료를 눌렀지만 검증에서 아직 안 됐을 때 보여줄 안내
    val manualFailMessage: String = "아직 안 올라갔어요. 초록색 버튼을 눌러주세요"
)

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
 * GitHub 코드 로그인 (Device Flow).
 * 저장소/파일/Pages는 이 로그인으로 받은 토큰으로 API가 처리한다.
 * GitHub 웹 편집 화면 자동 조작(csrf-missing, Commit/Continue 안 눌림)은 쓰지 않는다.
 *
 * 코드는 자동으로 클립보드에 복사한다. 한글 키보드로 직접 치면 칸에 글자가
 * 안 들어가 Continue 버튼이 회색으로 남는 문제가 있어서, 붙여넣기를 안내한다.
 */
@Composable
private fun GithubDeviceLogin(onSuccess: (String) -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var deviceCode by remember { mutableStateOf<GithubDeviceApi.DeviceCode?>(null) }
    var deviceError by remember { mutableStateOf("") }
    var deviceRetry by remember { mutableIntStateOf(0) }
    var deadlineMs by remember { mutableStateOf(0L) }
    var minutesLeft by remember { mutableIntStateOf(15) }
    var opened by remember { mutableStateOf(false) }
    fun copyCode(code: String) {
        clipboard.setText(androidx.compose.ui.text.AnnotatedString(code))
    }
    LaunchedEffect(deviceRetry) {
        deviceCode = null
        deviceError = ""
        val result = GithubDeviceApi.requestDeviceCode()
        if (result.code != null) {
            deviceCode = result.code
            deadlineMs = System.currentTimeMillis() + result.code.expiresInSec * 1000L
            copyCode(result.code.userCode)
        } else {
            deviceError = "인터넷 연결을 확인하고\n아래 버튼을 눌러주세요."
        }
    }
    val code = deviceCode
    if (code != null) {
        // 크롬에 가 있는 동안에도 뒤에서 계속 확인한다
        LaunchedEffect(code) {
            val result = GithubDeviceApi.pollForToken(code)
            if (result.success && Prefs.githubUsername.isNotBlank()) {
                // 크롬에 남아 있지 않게 앱을 앞으로 데려온다
                bringAppToFront(context)
                onSuccess(Prefs.githubUsername)
            } else if (result.detail == "expired") {
                // 시간이 지나면 묻지 않고 새 코드를 받는다 (새 코드는 다시 복사됨)
                deviceRetry++
            } else {
                deviceError = when (result.detail) {
                    "denied" -> "허락이 안 됐어요.\n다시 해볼게요."
                    else -> "로그인이 안 됐어요.\n다시 해볼게요."
                }
            }
        }
        LaunchedEffect(code, deadlineMs) {
            while (true) {
                minutesLeft = (((deadlineMs - System.currentTimeMillis()) / 60_000L) + 1)
                    .toInt().coerceAtLeast(0)
                delay(20_000)
            }
        }
    }
    HandsOnBadge()
    when {
        deviceError.isNotEmpty() -> {
            Explain(deviceError)
            Spacer(Modifier.height(16.dp))
            PrimaryButton("👉 다시 하기") { deviceRetry++ }
        }
        code != null -> {
            Explain("GitHub에 한 번만 허락해 주세요.\n그다음은 앱이 다 해요.")
            BigCode(code.userCode)
            Text(
                "이 글자는 이미 복사돼 있어요 · ${minutesLeft}분 안에 해주세요",
                fontSize = 16.sp,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(12.dp))
            PrimaryButton(if (opened) "👉 크롬 다시 열기" else "👉 크롬 열기") {
                copyCode(code.userCode)
                opened = true
                openChromeCustomTab(context, code.verificationUri)
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "크롬에서 이렇게 하세요",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center
            )
            StepCard(
                1,
                "로그인 화면이 나오면\n'Continue with Google'을 누르고\n내 구글 계정을 고르세요.\n(이미 로그인돼 있으면 건너뛰어요)"
            )
            StepCard(2, "첫 번째 네모 칸을 꾹 누르고\n'붙여넣기'를 누르세요.") {
                Column {
                    FakeCodeBoxes()
                    Spacer(Modifier.height(6.dp))
                    FakePastePopup()
                }
            }
            StepCard(3, "초록색 버튼을 누르세요.") { FakeButton("Continue") }
            StepCard(4, "한 번 더 초록색 버튼을 누르세요.") { FakeButton("Authorize") }
            StepCard(5, "끝! 앱으로 저절로 돌아와요.")
            Spacer(Modifier.height(8.dp))
            CircularProgressIndicator(modifier = Modifier.size(36.dp))
            Explain("허락하면 바로 다음으로 넘어가요…")
            SecondaryButton("붙여넣기가 안 돼요 (글자 다시 복사)") { copyCode(code.userCode) }
            Text(
                "그래도 안 되면 키보드를 영어(A)로 바꾸고\n위의 글자를 그대로 쳐주세요.",
                fontSize = 16.sp,
                lineHeight = 22.sp,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                modifier = Modifier.fillMaxWidth()
            )
        }
        else -> {
            Spacer(Modifier.height(24.dp))
            CircularProgressIndicator(modifier = Modifier.size(56.dp))
            Explain("준비하고 있어요…")
        }
    }
}

/**
 * 처음 설정 안내.
 * 원칙: 화면마다 큰 버튼 하나, 어려운 말과 기술 값은 보여주지 않는다.
 * 사용자는 큰 버튼을 누르거나, 자동으로 열린 페이지에서 로그인하고,
 * 초록 버튼만 누르면 된다.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun WizardScreen(onDone: () -> Unit, onInvited: () -> Unit = {}) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    var screen by remember { mutableIntStateOf(Prefs.wizardStep.coerceIn(0, TOTAL_SCREENS - 1)) }
    var webTask by remember { mutableStateOf<WebTask?>(null) }
    // 내 서버에 연결됐는지 (아니면 2번째 화면에서 서버부터 만든다)
    var connected by remember { mutableStateOf(SignalServer.isRegistered()) }
    // 웹 화면을 다녀온 화면 번호. 돌아오면 "다 했어요" 버튼으로 바뀐다.
    var returnedFrom by remember { mutableIntStateOf(-1) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    // GitHub 로그인으로 자동 감지한 이름. 찾으면 잠깐 보여주고 자동으로 넘어간다.
    var foundName by remember { mutableStateOf<String?>(null) }
    // 테슬라 페이지에서 앱이 자동으로 읽은 코드 두 개 (사용자는 복사하지 않는다)
    var scrapedId by remember { mutableStateOf(Prefs.clientId) }
    var scrapedSecret by remember { mutableStateOf(Prefs.clientSecret) }
    // 코드를 자동으로 찾으면 연결 버튼까지 자동으로 누른다
    var autoConnect by remember { mutableStateOf(false) }
    // Pages 자동 켜기가 끝나면 확인을 자동으로 시작한다
    var pagesCheckTrigger by remember { mutableIntStateOf(0) }
    // 단계별 자동 열기 시도 여부. 웹 화면이 열리면 단계 화면이 컴포지션에서
    // 빠지므로, 여기에 남겨야 수동으로 닫았을 때 다시 열지 않는다.
    // 다른 단계로 이동하면 아래 LaunchedEffect(screen)에서 비워서
    // 그 단계에 새로 들어올 때만 다시 자동 열기를 허용한다.
    val autoOpenAttemptedSteps = remember { mutableStateMapOf<Int, Boolean>() }
    // 저장소/파일 확인 결과도 단계별로 남긴다. 웹 화면을 닫고 돌아왔을 때
    // 내용이 다른 파일인지 다시 확인하기 전에도 올바른 편집 페이지를 열기 위함이다.
    val verifiedChecks = remember { mutableStateMapOf<Int, GithubApi.Check>() }
    // 직접 POST 결과(상태 코드+요약). 웹 화면을 다녀와도 스크린샷으로
    // 실패 원인을 볼 수 있게 단계별로 남긴다. 토큰/쿠키는 안 들어간다.
    val webActionDetails = remember { mutableStateMapOf<Int, String>() }
    // 수동 완료 검증 실패 안내. 검증 없이 다음 단계로 넘어가지 않는다.
    var manualDoneMessage by remember { mutableStateOf("") }
    // 검증 진행 중 중복 실행 방지
    var verifyingAdvance by remember { mutableStateOf(false) }

    fun markAutoOpenAttempted(step: Int) {
        autoOpenAttemptedSteps[step] = true
    }

    fun go(next: Int) {
        screen = next.coerceIn(0, TOTAL_SCREENS - 1)
        Prefs.wizardStep = screen
        error = ""
        manualDoneMessage = ""
    }

    // 완료 판정 히스테리시스: DONE이 연속 2회 확인돼야 완료로 본다.
    // 한 번의 확인 결과로 단계를 오가면 7↔8단계처럼 진동한다.
    suspend fun checkDoneTwice(check: suspend () -> GithubApi.Check): Boolean {
        val first = runCatching { check() }.getOrDefault(GithubApi.Check.NOT_DONE)
        if (first != GithubApi.Check.DONE) return false
        delay(2000)
        val second = runCatching { check() }.getOrDefault(GithubApi.Check.NOT_DONE)
        return second == GithubApi.Check.DONE
    }

    // 검증이 통과할 때만 다음 단계로 간다. 안 됐으면 머물면서 안내한다.
    // 수동 "다 했어요" 버튼이 검증을 건너뛰어 파일 없이 다음 단계로
    // 넘어가고, 다음 단계에서 다시 돌아오는 진동의 원인이었다.
    fun advanceIfVerified(
        check: suspend () -> GithubApi.Check,
        next: Int,
        failMessage: String
    ) {
        if (verifyingAdvance) return
        verifyingAdvance = true
        manualDoneMessage = "확인하고 있어요…"
        scope.launch {
            try {
                if (checkDoneTwice(check)) {
                    webTask = null
                    returnedFrom = -1
                    go(next)
                } else {
                    manualDoneMessage = failMessage
                }
            } finally {
                verifyingAdvance = false
            }
        }
    }

    val username = remember {
        mutableStateOf(
            Prefs.githubUsername.ifBlank {
                Prefs.domain.removeSuffix(".github.io")
            }
        )
    }
    val user = username.value.trim().lowercase()
    val domain = "$user.github.io"
    val repo = domain

    fun fileUrl(filename: String, content: String): String =
        "https://github.com/$user/$repo/new/main" +
            "?filename=${Uri.encode(filename)}&value=${Uri.encode(content)}"

    // 단계별 완료 확인 (3=저장소, 4~6=파일). 진입 가드와 검증 진행에 공용.
    fun stepCheck(step: Int): (suspend () -> GithubApi.Check)? = when (step) {
        3 -> ({ GithubApi.repoCheck(user) })
        4 -> ({ GithubApi.fileExistsCheck(user, ".nojekyll") })
        5 -> ({
            GithubApi.fileContentCheck(
                user, ".well-known/appspecific/com.tesla.3p.public-key.pem"
            ) { body ->
                KeyManager.normalizePem(body) ==
                    KeyManager.normalizePem(Prefs.publicKeyPem)
            }
        })
        6 -> ({
            GithubApi.fileContentCheck(user, "auth/callback.html") { body ->
                body.contains("drivelog://auth-callback")
            }
        })
        else -> null
    }

    // 테슬라 로그인 결과 받기 (10번 화면).
    // 콜백이 10번 화면 전에 도착해도 버리지 않고 기다렸다가 처리한다.
    // 10번을 이미 지난 뒤 도착한 낡은 콜백만 버린다.
    val callback by AuthCallbackBus.callbacks.collectAsState()
    LaunchedEffect(callback, screen) {
        val cb = callback ?: return@LaunchedEffect
        if (screen < 10) return@LaunchedEffect
        AuthCallbackBus.consume()
        // 성공이든 실패든 웹 화면을 닫아 위저드 화면이 보이게 한다
        webTask = null
        returnedFrom = -1
        if (screen > 10) return@LaunchedEffect
        when {
            cb.error != null -> error = "로그인이 안 됐어요. 다시 눌러서 로그인해 주세요."
            cb.code.isNullOrEmpty() -> error = "로그인이 안 됐어요. 다시 눌러서 로그인해 주세요."
            cb.state != Prefs.oauthState -> error = "로그인이 안 됐어요. 다시 눌러서 로그인해 주세요."
            else -> {
                busy = true
                error = ""
                val code = cb.code
                // 주의: 이 LaunchedEffect는 consume()로 callback이 바뀌는 순간 취소된다.
                // 그래서 토큰 교환은 화면 수명과 묶인 scope에서 따로 실행한다.
                // (이전 버그: "The coroutine scope left the composition"으로 교환이 매번 중단됨)
                scope.launch {
                try {
                    TeslaApi.exchangeCode(
                        code = code,
                        redirectUri = "https://${Prefs.domain}/auth/callback.html"
                    )
                    go(11)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // 테슬라가 돌려준 실제 이유를 그대로 보여준다 (짐작하지 않게)
                    val why = (e.message ?: e.javaClass.simpleName).take(200)
                    error = "연결이 안 됐어요.\n테슬라 답변: $why\n\n비밀 코드를 잘못 읽었을 수 있어요.\n아래 '테슬라 코드 다시 읽기'를 눌러주세요."
                } finally {
                    busy = false
                }
                }
            }
        }
    }

    // 이름/도메인이 없는데 뒷단계로 복귀한 경우(재설치 등) 로그인 단계로 돌린다.
    // 단계가 바뀌면 이전 단계의 자동 열기 기록을 지운다. 같은 단계에서
    // 웹 화면만 닫은 경우에는 screen이 바뀌지 않아 기록이 남아 다시 열지 않는다.
    LaunchedEffect(screen) {
        autoOpenAttemptedSteps.keys.retainAll(setOf(screen))
        // 예전 GitHub 단계에 멈춰 있던 사용자는 서버 연결 단계로 보낸다
        if (screen in 2..7 && SignalServer.ready) {
            go(1)
            return@LaunchedEffect
        }
        if (screen in 3..7 && username.value.isBlank()) {
            go(2)
            return@LaunchedEffect
        }
        // 진입 가드: 앞 단계(저장소/파일)가 실제로 안 끝났으면 첫 미완료
        // 단계로 회귀한다. 파일이 없는데 주소 켜기(7) 확인만 영원히
        // 돌거나, 수동 진행과 회귀가 맞물려 단계가 진동하는 것을 막는다.
        // 회귀 판정도 히스테리시스: 미완료가 연속 2회 확인될 때만 회귀하고
        // (이전에 DONE으로 확인된 단계는 3회), 제한/일시 오류로는 회귀하지
        // 않는다. 회귀한 단계에서는 완료 검증(DONE 2회)을 통과해야만
        // 다음으로 가므로 진동하지 않는다.
        // 서버 방식이면 GitHub 단계 검사를 하지 않는다.
        // (검사하면 GitHub 파일이 '없음'으로 나와 2~7단계로 되돌리고, 그게 다시 서버 단계 → 테슬라 단계로 와서
        //  테슬라 화면이 열렸다 닫혔다 무한 반복됐다: 12/21 사용자 영상)
        if (!SignalServer.ready && screen in 4..8 && username.value.isNotBlank()) {
            val enteredScreen = screen
            for (step in 3 until enteredScreen.coerceAtMost(7)) {
                val check = stepCheck(step) ?: continue
                val needed = if (verifiedChecks[step] == GithubApi.Check.DONE) 3 else 2
                var incompleteStreak = 0
                while (incompleteStreak < needed) {
                    val result = runCatching { check() }
                        .getOrDefault(GithubApi.Check.NOT_DONE)
                    if (screen != enteredScreen) return@LaunchedEffect
                    when (result) {
                        GithubApi.Check.DONE -> {
                            verifiedChecks[step] = result
                            incompleteStreak = needed + 1 // 완료: 다음 앞 단계로
                        }
                        GithubApi.Check.RATE_LIMITED -> {
                            // 제한으로는 회귀하지 않는다
                            incompleteStreak = needed + 1
                        }
                        else -> {
                            incompleteStreak++
                            if (incompleteStreak < needed) delay(2000)
                        }
                    }
                }
                if (incompleteStreak == needed) {
                    // 미완료 확정: 웹 화면을 닫고 그 단계에 머문다
                    webTask = null
                    returnedFrom = -1
                    verifiedChecks[step] = GithubApi.Check.NOT_DONE
                    go(step)
                    return@LaunchedEffect
                }
            }
        }
    }

    // 단계 화면이 보일 때는 로그인에서 남은 키보드를 숨긴다.
    // 입력칸을 직접 누르면 다시 열리므로 수동 입력 폴백은 그대로 쓸 수 있다.
    val wizardVisible = webTask == null
    LaunchedEffect(screen, wizardVisible) {
        if (wizardVisible) {
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
        }
    }

    webTask?.let { task ->
        // 웹 화면이 열려 있는 동안에도 GitHub에 실제로 올라갔는지 확인한다.
        // 파일은 raw 내용까지 비교하므로, 커밋이 됐으면 클릭/이동 감지가
        // 실패해도 여기서 닫고 다음 단계로 넘어간다.
        // 간격은 파일 20초/저장소 30초, 제한에 걸리면 60초로 늘린다.
        val verifyCheck = task.verifyCheck
        val verifyNext = task.verifyNext
        if (verifyCheck != null && verifyNext != null) {
            LaunchedEffect(task) {
                var doneStreak = 0
                while (true) {
                    val result = runCatching { verifyCheck() }
                        .getOrDefault(GithubApi.Check.NOT_DONE)
                    if (result == GithubApi.Check.DONE) {
                        // 히스테리시스: DONE 연속 2회 확인 후에만 진행한다
                        if (++doneStreak >= 2) {
                            webTask = null
                            returnedFrom = -1
                            go(verifyNext)
                            break
                        }
                        delay(2000)
                        continue
                    }
                    doneStreak = 0
                    delay(
                        if (result == GithubApi.Check.RATE_LIMITED) 60_000L
                        else task.verifyIntervalMs
                    )
                }
            }
        }
        WebGuideScreen(
            title = task.title,
            guide = task.guide,
            url = task.url,
            autofillJs = task.autofill,
            autofillHostContains = task.autofillHost,
            githubGoogleLogin = task.githubGoogleLogin,
            googleEmail = task.googleEmail,
            githubAutoCommit = task.autoCommit,
            githubAutoCreateRepo = task.autoCreateRepo,
            githubPagesAuto = task.pagesAuto,
            teslaAutoSubmit = task.teslaAutoSubmit,
            teslaGuide = task.teslaGuide,
            githubEditorContent = task.editorContent,
            // 수동 완료 버튼은 항상 보여주되, 검증(DONE 2회)을 통과해야만
            // 넘어간다. 안 됐으면 머물면서 초록 버튼을 누르라고 안내한다.
            onManualDone = if (verifyCheck != null && verifyNext != null) {
                {
                    advanceIfVerified(verifyCheck, verifyNext, task.manualFailMessage)
                }
            } else null,
            manualDoneMessage = manualDoneMessage,
            onAutoDone = {
                if (task.pagesAuto) {
                    // 주소 켜기 완료: 돌아와서 확인까지 자동으로 시작
                    webTask = null
                    returnedFrom = screen
                    pagesCheckTrigger++
                } else if (verifyCheck != null && task.autoNext != null) {
                    // 클릭/이동 감지만으로 넘어가지 않는다. 실제 상태가
                    // DONE 2회로 확인돼야 진행하고, 아니면 이 화면에 머물며
                    // 위 검증 루프가 계속 확인한다 (단계 진동 방지).
                    advanceIfVerified(
                        verifyCheck,
                        task.autoNext,
                        "아직 확인이 안 됐어요. 잠시 기다려 주세요"
                    )
                } else if (task.autoNext != null) {
                    webTask = null
                    returnedFrom = -1
                    go(task.autoNext)
                }
            },
            pollJs = if (task.scrapeCodes) teslaCodesScrapeJs(teslaAppName(Prefs.domain), Prefs.domain) else null,
            teslaAppName = if (task.scrapeCodes) teslaAppName(Prefs.domain) else null,
            onPollResult = if (task.scrapeCodes) { raw ->
                // evaluateJavascript 결과는 JSON 문자열을 감싼 형태라 한 번 풀어준다
                runCatching {
                    val inner = org.json.JSONTokener(raw).nextValue() as? String ?: raw
                    val obj = org.json.JSONObject(inner)
                    val id = obj.optString("id").trim()
                    val secret = obj.optString("secret").trim()
                    if (id.isNotEmpty()) { scrapedId = id; Prefs.clientId = id }
                    if (secret.isNotEmpty()) { scrapedSecret = secret; Prefs.clientSecret = secret }
                    // 코드 두 개를 다 찾으면 웹 화면을 닫고 자동으로 이어간다.
                    // 등록 화면(8)이면 연결 화면으로, 연결 화면(9)이면 연결까지 자동 실행.
                    if (id.isNotEmpty() && secret.isNotEmpty()) {
                        webTask = null
                        returnedFrom = -1
                        autoConnect = true
                        if (screen == 8) go(9)
                    }
                }
            } else null,
            onGithubUsername = if (task.detectGithub) { name ->
                // 이름 찾음: 저장하고 웹 화면을 닫은 뒤 자동으로 다음 단계로.
                // 로그인 쿠키를 먼저 flush해야 저장소/파일 단계의 직접 POST가
                // 같은 세션을 쓸 수 있다.
                CookieManager.getInstance().flush()
                username.value = name.lowercase()
                Prefs.domain = "${name.lowercase()}.github.io"
                foundName = name
                webTask = null
            } else null,
            onClose = {
                returnedFrom = screen
                webTask = null
                manualDoneMessage = ""
            }
        )
        return
    }

    // 웹 화면을 여는 화면 공통.
    // 처음 들어오면 필요할 때 자동으로 열고, 수동으로 닫고 돌아오면
    // 다시 열 수 있는 큰 버튼을 보여준다 (자동으로 다시 열지는 않는다).
    @Composable
    fun OpenThenDone(
        openLabel: String = "👉 여기를 누르세요",
        task: WebTask,
        next: Int,
        autoOpenOnEntry: Boolean = false,
        // 주면 수동 완료도 검증을 통과해야만 넘어간다 (저장소/파일 단계)
        verifyCheck: (suspend () -> GithubApi.Check)? = null
    ) {
        val shouldAutoOpen = autoOpenOnEntry &&
            returnedFrom != screen &&
            autoOpenAttemptedSteps[screen] != true
        LaunchedEffect(screen, task.url, shouldAutoOpen) {
            if (!shouldAutoOpen) return@LaunchedEffect
            delay(1000)
            if (webTask == null && returnedFrom != screen &&
                autoOpenAttemptedSteps[screen] != true
            ) {
                markAutoOpenAttempted(screen)
                webTask = task
            }
        }
        if (returnedFrom == screen) {
            PrimaryButton("👉 여기를 누르세요") {
                markAutoOpenAttempted(screen)
                webTask = task
            }
            SecondaryButton("✅ 다 했어요, 다음으로") {
                if (verifyCheck != null) {
                    advanceIfVerified(verifyCheck, next, task.manualFailMessage)
                } else {
                    go(next)
                }
            }
            if (manualDoneMessage.isNotEmpty()) {
                Explain(manualDoneMessage)
            }
        } else {
            if (shouldAutoOpen) {
                Explain("자동으로 열고 있어요…")
            }
            PrimaryButton(openLabel) {
                markAutoOpenAttempted(screen)
                webTask = task
            }
        }
    }

    /**
     * 저장소/파일 단계 공통: 완료 여부는 클릭이 아니라 GitHub 실제 상태로 판단한다.
     * 파일은 존재가 아니라 내용까지 비교한다 (재설치 시 옛 공개키 파일이 남아
     * 있으면 존재 확인만으로는 영원히 막히기 때문이다).
     * - 이미 맞으면 열지 않고 "이미 올라가 있어요 ✅" 후 자동 진행
     * - 없거나 내용이 다르면 페이지 내부 JS fetch로 웹 폼 POST를 보내
     *   웹 화면 없이 조용히 처리한다 (GithubJsApi, 실패 시 GithubWebApi)
     * - 자동 처리가 실패할 때만 크롬(Custom Tab) 폴백 안내를 보여준다.
     *   인앱 WebView에서는 GitHub Commit 버튼이 눌리지 않지만 크롬에서는 된다.
     * - 내용이 다르면(MISMATCH) update POST, 없으면 create POST
     * - 크롬에서 돌아오면(ON_RESUME) 자동으로 다시 확인해 진행한다
     * - 앱을 껐다 켜서 중간 단계로 돌아와도 끝난 단계는 건너뜀
     * 확인 간격은 파일(raw) 20초/저장소(api) 30초, 제한 시 60초.
     * POST 성공 직후에는 반영 확인을 3초 간격으로 빠르게 한다.
     * 자동 확인이 막혀도 직접 넘어가는 큰 버튼을 항상 보여준다.
     */
    @Composable
    fun VerifiedOpenStep(
        checkKey: Any,
        check: suspend () -> GithubApi.Check,
        alreadyDoneText: String,
        newTask: WebTask,
        editTask: WebTask? = null,
        next: Int,
        intervalMs: Long = 20_000L,
        // 웹 화면 없이 자동으로 처리하는 동작. 현재 확인 결과를 받아
        // 성공 여부를 돌려준다. null이면 크롬 폴백 안내만 쓴다.
        webAction: (suspend (GithubApi.Check) -> GithubWebApi.Result)? = null,
        // 크롬 폴백 안내 문구 (열기 전에 큰 글씨로 보여준다)
        chromeGuideText: String =
            "크롬이 열려요.\n초록색 Commit changes 버튼을\n두 번 눌러주세요"
    ) {
        val step = screen
        var lastCheck by remember(checkKey) {
            mutableStateOf(verifiedChecks[step])
        }
        // 이전 진입에서 남은 결과가 아니라 이번 진입에서 새로 확인한
        // 결과일 때만 자동 동작을 시작한다.
        var checkFresh by remember(checkKey) { mutableStateOf(false) }
        var checkSlow by remember(checkKey) { mutableStateOf(false) }
        // 자동 처리 상태: idle → running → succeeded/failed.
        // failed일 때만 크롬 폴백 안내를 보여준다.
        var webActionState by remember(checkKey) { mutableStateOf("idle") }
        // GitHub 토큰(코드 로그인). 있으면 API로 처리하고, 없으면 웹 화면
        // 자동 조작 대신 코드 로그인을 먼저 받는다.
        var hasToken by remember(checkKey) { mutableStateOf(GithubDeviceApi.hasToken()) }
        var useChromeInstead by remember(checkKey) { mutableStateOf(false) }
        val needLogin = webAction != null && GithubDeviceApi.isConfigured &&
            !hasToken && !useChromeInstead
        // 크롬(Custom Tab)을 열어둔 상태. 돌아오면(ON_RESUME) 자동 재검증하고
        // 자동 처리도 다시 시도한다. 크롬에 있는 동안은 재시도를 멈춘다
        // (사용자가 크롬에서 커밋하는 중에 앱이 겹쳐 POST하지 않게).
        var chromeOpened by remember(checkKey) { mutableStateOf(false) }
        var resumeTick by remember(checkKey) { mutableIntStateOf(0) }
        val stepActivity = context as? androidx.activity.ComponentActivity
        DisposableEffect(stepActivity, checkKey) {
            val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME &&
                    chromeOpened
                ) {
                    chromeOpened = false
                    resumeTick++
                }
            }
            stepActivity?.lifecycle?.addObserver(observer)
            onDispose { stepActivity?.lifecycle?.removeObserver(observer) }
        }
        // 크롬에서 돌아오면 기다리지 않고 바로 다시 확인해 진행한다.
        LaunchedEffect(resumeTick) {
            if (resumeTick == 0 || returnedFrom != step) return@LaunchedEffect
            if (checkDoneTwice(check)) {
                returnedFrom = -1
                go(next)
            }
        }
        LaunchedEffect(checkKey) {
            var doneStreak = 0
            while (true) {
                val result = runCatching { check() }
                    .getOrDefault(GithubApi.Check.NOT_DONE)
                lastCheck = result
                verifiedChecks[step] = result
                checkFresh = true
                if (result == GithubApi.Check.DONE) {
                    // 히스테리시스: DONE 연속 2회 확인 후에만 진행한다.
                    // 한 번의 결과로 오가면 단계가 진동한다.
                    if (++doneStreak >= 2) {
                        delay(500)
                        go(next)
                        break
                    }
                    delay(2000)
                    continue
                }
                doneStreak = 0
                delay(
                    when {
                        result == GithubApi.Check.RATE_LIMITED -> 60_000L
                        // 직접 POST 성공 직후에는 반영을 빠르게 확인한다
                        webActionState == "succeeded" -> 3_000L
                        else -> intervalMs
                    }
                )
            }
        }
        LaunchedEffect(checkKey) {
            delay(3000)
            if (verifiedChecks[step] == null) checkSlow = true
        }
        // 웹 화면을 열기 전에 페이지 내부 JS fetch로 먼저 처리한다.
        // 성공하면 위 확인 루프가 실제 반영을 검증한 뒤에만 다음 단계로 간다.
        // 내용이 다른 파일(MISMATCH)은 교체가 될 때까지 30초마다 다시 시도한다.
        // 파일이 없는 경우(NOT_DONE) 실패하면 크롬 폴백 안내를 보여준다.
        // 크롬에서 돌아오면(resumeTick) 자동 처리를 다시 시도한다.
        LaunchedEffect(checkKey, checkFresh, resumeTick, hasToken, useChromeInstead) {
            if (webAction == null || !checkFresh) return@LaunchedEffect
            var succeededAtMs = 0L
            while (true) {
                // 크롬에 가 있는 동안은 겹쳐 처리하지 않는다
                if (chromeOpened) {
                    delay(2000)
                    continue
                }
                // 로그인 전에는 웹 폼 POST(csrf-missing으로 실패)를 시도하지 않는다
                if (webAction != null && GithubDeviceApi.isConfigured &&
                    !GithubDeviceApi.hasToken() && !useChromeInstead
                ) {
                    delay(1000)
                    continue
                }
                val current = lastCheck
                if (current != GithubApi.Check.NOT_DONE &&
                    current != GithubApi.Check.MISMATCH
                ) {
                    delay(2000)
                    continue
                }
                if (webActionState == "succeeded") {
                    // POST는 성공했는데 90초가 지나도 반영 확인이 안 되면
                    // 내용 교체는 다시 시도하고, 그 외에는 웹 화면 폴백으로 넘긴다.
                    if (System.currentTimeMillis() - succeededAtMs > 90_000 &&
                        verifiedChecks[step] != GithubApi.Check.DONE
                    ) {
                        if (current == GithubApi.Check.MISMATCH) {
                            webActionState = "idle"
                        } else {
                            webActionState = "failed"
                            break
                        }
                    } else {
                        delay(3000)
                        continue
                    }
                }
                webActionState = "running"
                val result = runCatching { webAction(current) }
                    .getOrElse {
                        GithubWebApi.Result(
                            false, "error-${it.javaClass.simpleName}"
                        )
                    }
                webActionDetails[step] = result.detail
                if (result.success) {
                    webActionState = "succeeded"
                    succeededAtMs = System.currentTimeMillis()
                } else if (current == GithubApi.Check.MISMATCH) {
                    // 교체 실패: 화면에 머물면서 30초 뒤 다시 시도한다
                    webActionState = "failed"
                    delay(30_000)
                    webActionState = "idle"
                } else {
                    webActionState = "failed"
                    break
                }
            }
        }
        val task = if (lastCheck == GithubApi.Check.MISMATCH && editTask != null) {
            editTask
        } else {
            newTask
        }
        // 크롬 폴백은 자동 처리가 없거나 실패했을 때만 안내한다.
        // 인앱 WebView에서는 GitHub Commit 버튼이 눌리지 않으므로
        // 웹 화면을 자동으로 열지 않고, 안내를 보여준 뒤 사용자가
        // 큰 버튼을 누르면 크롬(Custom Tab)으로 연다.
        val showChromeGuide = checkFresh &&
            (lastCheck == GithubApi.Check.NOT_DONE ||
                lastCheck == GithubApi.Check.MISMATCH) &&
            (webAction == null || webActionState == "failed") &&
            returnedFrom != step

        @Composable
        fun ChromeGuide() {
            Explain(chromeGuideText)
            Spacer(Modifier.height(16.dp))
            PrimaryButton("👉 크롬 열기") {
                chromeOpened = true
                returnedFrom = step
                markAutoOpenAttempted(step)
                openChromeCustomTab(context, task.url)
            }
            SecondaryButton("✅ 다 했어요, 다음으로") {
                advanceIfVerified(check, next, task.manualFailMessage)
            }
            if (manualDoneMessage.isNotEmpty()) {
                Explain(manualDoneMessage)
            }
        }

        when {
            lastCheck == GithubApi.Check.DONE -> Explain(alreadyDoneText)
            needLogin && (lastCheck == GithubApi.Check.NOT_DONE ||
                lastCheck == GithubApi.Check.MISMATCH) -> {
                if (lastCheck == GithubApi.Check.MISMATCH) {
                    Explain("예전 파일이 올라가 있어요.\n로그인하면 앱이 새 것으로 바꿔요.")
                }
                GithubDeviceLogin { name ->
                    if (name.isNotBlank() && !name.equals(user, ignoreCase = true)) {
                        // 다른 계정으로 로그인했으면 그 계정 기준으로 다시 시작한다
                        username.value = name
                        Prefs.domain = "$name.github.io"
                    }
                    webActionState = "idle"
                    webActionDetails.remove(step)
                    hasToken = true
                }
                Spacer(Modifier.height(8.dp))
                SecondaryButton("로그인 없이 크롬에서 직접 할게요") {
                    useChromeInstead = true
                }
            }
            returnedFrom == step -> {
                if (lastCheck == GithubApi.Check.MISMATCH) {
                    Explain("다른 내용이 올라가 있어요. 앱이 바꾸고 있어요…")
                }
                ChromeGuide()
            }
            lastCheck == null && !checkSlow -> {
                Spacer(Modifier.height(8.dp))
                CircularProgressIndicator(modifier = Modifier.size(48.dp))
                Explain("확인하고 있어요…")
            }
            webActionState == "running" || webActionState == "succeeded" -> {
                // 웹 화면 없이 앱이 직접 처리 중. 반영 확인까지 여기서 기다린다.
                Spacer(Modifier.height(8.dp))
                CircularProgressIndicator(modifier = Modifier.size(48.dp))
                if (lastCheck == GithubApi.Check.MISMATCH) {
                    Explain("다른 내용이 올라가 있어요. 앱이 바꾸고 있어요…")
                } else {
                    Explain("자동으로 하고 있어요…")
                }
            }
            lastCheck == GithubApi.Check.MISMATCH && webAction != null -> {
                // 교체 재시도 대기 중. 크롬에서 직접 고칠 수도 있다.
                Explain("다른 내용이 올라가 있어요. 앱이 바꾸고 있어요…")
                ChromeGuide()
            }
            showChromeGuide -> {
                if (lastCheck == GithubApi.Check.MISMATCH) {
                    Explain("다른 내용이 올라가 있어요. 앱이 바꾸고 있어요…")
                }
                ChromeGuide()
            }
            lastCheck == GithubApi.Check.RATE_LIMITED -> {
                Explain("확인이 잠깐 막혔어요.\n아래 버튼을 눌러주세요.")
                ChromeGuide()
            }
            else -> {
                // 확인이 오래 걸리는 경우에도 기다리라는 말만 보여주지 않고
                // 누를 버튼을 바로 보여준다.
                Explain("아래 버튼을 눌러주세요.")
                ChromeGuide()
            }
        }
        // 자동 처리 결과 한 줄. 실패 원인을 스크린샷으로 볼 수 있게 한다.
        val webDetail = webActionDetails[step].orEmpty()
        if (webDetail.isNotEmpty() && lastCheck != GithubApi.Check.DONE) {
            Spacer(Modifier.height(8.dp))
            Text(
                "올리기 결과: $webDetail",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
        // 수동 완료 버튼은 검증(DONE 2회)을 통과해야만 넘어간다.
        // 크롬 안내 화면이 같은 버튼을 보여줄 때는 중복 표시하지 않는다.
        if (returnedFrom != step && !showChromeGuide &&
            lastCheck != null &&
            lastCheck != GithubApi.Check.MISMATCH &&
            lastCheck != GithubApi.Check.RATE_LIMITED &&
            lastCheck != GithubApi.Check.NOT_DONE
        ) {
            Spacer(Modifier.height(12.dp))
            PrimaryButton("✅ 다 했어요, 다음으로") {
                advanceIfVerified(check, next, task.manualFailMessage)
            }
            if (manualDoneMessage.isNotEmpty()) {
                Explain(manualDoneMessage)
            }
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
                StepHeader(1, REAL_STEPS, "안녕하세요 👋", "")
                Explain("내 테슬라 운전을\n저절로 기록해요.")
                if (!Prefs.setupDone && Prefs.refreshToken.isBlank()) {
                    InvitedEntry(onInvited)
                    Spacer(Modifier.height(18.dp))
                }
                Explain("내 테슬라로 쓰는 분은\n처음 한 번만 30분쯤 걸려요.")
                Text(
                    "시작 전에 이것만 준비해 주세요",
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp)
                )
                PrepRow("🚗", "테슬라 계정 이메일·비밀번호", "차가 등록된 계정이에요 (테슬라 앱에 로그인하는 그 계정)")
                PrepRow("🔐", "테슬라 2단계 인증 켜기", "테슬라 앱 → 계정 설정 → 보안 → '다단계 인증'을 켜두세요. 로그인할 때 6자리 숫자를 물어봐요")
                PrepRow("💳", "해외 결제되는 카드", "테슬라와 구글이 카드 등록을 요구해요. 테슬라는 매달 10달러까지 무료라 보통 돈이 안 나가요")
                PrepRow("☁️", "내 구글 계정", "내 기록이 지나갈 내 서버를 여기에 만들어요. 구글 계정의 2단계 인증을 미리 켜두세요 (안 켜면 구글이 막아요)")
                Spacer(Modifier.height(16.dp))
                if (SignalServer.ready) Text(
                    "모두 내 것만 써요: 내 테슬라 계정, 내 구글 서버, 내 폰.\n차 위치는 내 서버를 지나 이 폰에만 저장돼요.\n앱을 만든 사람도 볼 수 없어요.",
                    fontSize = 16.sp,
                    lineHeight = 23.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)
                )
                if (SignalServer.baseUrl.isNotBlank()) SecondaryButton("내 서버 안내 보기") {
                    runCatching {
                        context.startActivity(
                            android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("${SignalServer.baseUrl}/privacy"))
                        )
                    }
                }
                val hasLogin = Prefs.refreshToken.isNotBlank() && Prefs.vin.isNotBlank()
                val hasTeslaApp = Prefs.clientId.isNotBlank() && Prefs.clientSecret.isNotBlank() && Prefs.partnerRegistered
                if (hasLogin) {
                    // 이미 다 연결된 사람: 처음부터 다시 할 필요 없음
                    PrimaryButton("✅ 이미 연결돼 있어요 · 기록 화면으로") {
                        Prefs.setupDone = true
                        Prefs.serviceEnabled = true
                        PollService.start(context)
                        onDone()
                    }
                    SecondaryButton("처음부터 다시 설정하기") { go(1) }
                } else if (hasTeslaApp) {
                    // 테슬라 개발자 앱은 이미 있음 → 로그인만 다시
                    PrimaryButton("👉 테슬라 로그인만 다시 하기") { go(10) }
                    SecondaryButton("처음부터 다시 설정하기") { go(1) }
                } else {
                    PrimaryButton(if (SignalServer.ready) "👉 시작하기" else "👉 준비됐어요, 시작하기") { go(1) }
                }
                Text(
                    "중간에 앱을 꺼도 다음에 그 자리부터 이어서 해요.",
                    fontSize = 16.sp,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                )
            }

            // ------------------------------------------------ 1. 서버 연결 (자동, GitHub 필요 없음)
            1 -> if (!SignalServer.ready) {
                // 서버가 아직 없을 때: 예전 방식(GitHub에 공개키 올리기)으로 진행
                StepHeader(2, REAL_STEPS, "준비하고 있어요", "")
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
                    LaunchedEffect(Unit) {
                        delay(600)
                        if (screen == 1) go(2)
                    }
                    Spacer(Modifier.height(16.dp))
                    PrimaryButton("👉 다음") { go(2) }
                } else {
                    Spacer(Modifier.height(24.dp))
                    CircularProgressIndicator(modifier = Modifier.size(56.dp))
                    Explain("잠시만 기다려 주세요…")
                }
            } else if (!connected) {
                StepHeader(2, REAL_STEPS, "내 서버 만들기", "")
                MyServerSetup(onConnected = { connected = true })
            } else {
                StepHeader(2, REAL_STEPS, "준비하고 있어요", "")
                // 0: 진행 중, 1: 끝, -1: 실패
                var state by remember { mutableIntStateOf(0) }
                var retry by remember { mutableIntStateOf(0) }
                var waitedSec by remember { mutableIntStateOf(0) }
                LaunchedEffect(retry) {
                    state = 0
                    error = ""
                    try {
                        val host = SignalServer.ensureRegistered()
                        // 테슬라 앱 도메인 = 서버가 준 전용 주소. 주소가 바뀌면 파트너 등록도 다시
                        if (Prefs.domain != host) {
                            Prefs.domain = host
                            Prefs.partnerRegistered = false
                        }
                        // 전용 주소의 보안 인증서가 준비될 때까지 (보통 1분 안)
                        waitedSec = 0
                        while (!SignalServer.keyReady()) {
                            if (waitedSec >= 240) throw Exception("전용 주소 준비가 늦어요. 잠시 뒤 '다시 하기'를 눌러주세요.")
                            delay(5000)
                            waitedSec += 5
                        }
                        state = 1
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = e.message ?: "서버에 연결이 안 됐어요."
                        state = -1
                    }
                }
                when (state) {
                    1 -> {
                        Explain("준비 끝났어요 ✅")
                        LaunchedEffect(Unit) {
                            delay(800)
                            if (screen == 1) go(8)
                        }
                        Spacer(Modifier.height(16.dp))
                        PrimaryButton("👉 다음") { go(8) }
                    }
                    -1 -> {
                        Spacer(Modifier.height(16.dp))
                        PrimaryButton("👉 다시 하기") { retry++ }
                    }
                    else -> {
                        Spacer(Modifier.height(24.dp))
                        CircularProgressIndicator(modifier = Modifier.size(56.dp))
                        Explain(if (waitedSec < 10) "잠시만 기다려 주세요…" else "내 전용 주소를 만드는 중이에요… (${waitedSec}초)\n아무것도 안 눌러도 돼요.")
                    }
                }
            }

            // ------------------------------------------------ 2. GitHub 로그인 (이름 자동 감지)
            2 -> {
                StepHeader(3, TOTAL_SCREENS, "GitHub 로그인하기", "")
                var manualInput by remember { mutableStateOf(false) }
                // 디바이스 코드 방식이 안 될 때만 옛 WebView 로그인으로 폴백
                var deviceFallback by remember { mutableStateOf(false) }
                // 이미 토큰이 있으면 로그인 없이 이름만 확인하고 넘어간다
                LaunchedEffect(Unit) {
                    if (GithubDeviceApi.hasToken() && foundName == null) {
                        val name = username.value.ifBlank {
                            GithubDeviceApi.fetchUsername()
                        }
                        if (name.isNotBlank() && screen == 2) {
                            username.value = name
                            Prefs.domain = "$name.github.io"
                            foundName = name
                        }
                    }
                }
                val found = foundName
                if (found != null) {
                    // 이름 찾음: 잠깐 보여주고 자동으로 다음 단계로.
                    // 이름이 비어 있으면 절대 다음 단계로 넘어가지 않는다.
                    Explain("${found}님, 찾았어요 ✅")
                    Spacer(Modifier.height(16.dp))
                    PrimaryButton("👉 다음", enabled = username.value.isNotBlank()) {
                        foundName = null
                        if (username.value.isNotBlank()) go(3)
                    }
                    LaunchedEffect(found) {
                        delay(1000)
                        if (screen == 2 && username.value.isNotBlank()) {
                            foundName = null
                            go(3)
                        }
                    }
                } else if (manualInput) {
                    // 숨은 폴백: 자동 감지가 안 될 때만 직접 적는다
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
                    SecondaryButton("로그인으로 자동으로 찾기") { manualInput = false }
                } else if (GithubDeviceApi.isConfigured && !deviceFallback &&
                    !GithubDeviceApi.hasToken()
                ) {
                    // 주 경로: 크롬에서 구글 로그인 + 짧은 코드 붙여넣기.
                    // 허용하면 토큰을 받아 이후 단계는 전부 API로 자동 처리한다.
                    GithubDeviceLogin { name ->
                        username.value = name
                        Prefs.domain = "$name.github.io"
                        foundName = name
                    }
                    Spacer(Modifier.height(12.dp))
                    SecondaryButton("다른 방법으로 로그인할게요") {
                        deviceFallback = true
                    }
                    SecondaryButton("이름을 직접 적을게요") { manualInput = true }
                } else {
                    // 폰에 등록된 구글 계정을 먼저 고르게 한다.
                    // WebView는 크롬 프로필을 불러올 수 없어서, 고른 이메일을
                    // 구글 로그인 칸에 자동으로 채워주는 방식이다.
                    var accountChoices by remember { mutableStateOf<List<String>?>(null) }

                    fun openGithub(email: String) {
                        if (email.isNotEmpty()) Prefs.googleEmail = email
                        // 비밀번호 폼이 있는 로그인 페이지는 아예 보여주지 않는다.
                        // 가입 페이지의 큰 Google 버튼이 기존 구글 계정 로그인도 겸한다.
                        webTask = WebTask(
                            "GitHub 로그인하기",
                            "구글 계정만 골라주세요",
                            "https://github.com/signup",
                            detectGithub = true,
                            githubGoogleLogin = true,
                            googleEmail = email
                        )
                    }

                    fun pickGoogleAccount() {
                        if (Prefs.googleEmail.isNotEmpty()) {
                            openGithub(Prefs.googleEmail)
                            return
                        }
                        val accounts = runCatching {
                            AccountManager.get(context)
                                .getAccountsByType("com.google")
                                .map { it.name }
                                .distinct()
                        }.getOrDefault(emptyList())
                        when {
                            accounts.size == 1 -> openGithub(accounts[0])
                            accounts.size > 1 -> accountChoices = accounts
                            else -> openGithub("")
                        }
                    }

                    val accountsPermissionLauncher = rememberLauncherForActivityResult(
                        ActivityResultContracts.RequestPermission()
                    ) { granted ->
                        // 거부해도 그냥 진행한다 (이메일은 직접 입력)
                        if (granted) pickGoogleAccount() else openGithub("")
                    }

                    val choices = accountChoices
                    if (choices != null) {
                        Explain("내 구글 계정을 골라주세요.")
                        Spacer(Modifier.height(16.dp))
                        choices.forEach { email ->
                            PrimaryButton("👉 $email") {
                                accountChoices = null
                                openGithub(email)
                            }
                            Spacer(Modifier.height(12.dp))
                        }
                        SecondaryButton("다른 계정으로 로그인할게요") {
                            accountChoices = null
                            openGithub("")
                        }
                    } else {
                        // 로그인 화면을 다녀왔는데 이름을 못 찾았으면
                        // 다시 시도와 직접 입력을 크게 보여준다
                        val detectionFailed = returnedFrom == screen &&
                            username.value.isBlank()
                        Explain(
                            if (detectionFailed) {
                                "이름을 못 찾았어요 😢\n아래 버튼으로 다시 로그인하거나\n이름을 직접 적어주세요."
                            } else {
                                "버튼을 누르면 GitHub 페이지가 열려요.\n구글 계정으로 로그인하면 돼요.\n로그인만 하면 이름은 자동으로 알아내요."
                            }
                        )
                        Spacer(Modifier.height(16.dp))
                        PrimaryButton(
                            if (returnedFrom == screen) "👉 다시 열기" else "👉 GitHub 열기"
                        ) {
                            val granted = ContextCompat.checkSelfPermission(
                                context, Manifest.permission.GET_ACCOUNTS
                            ) == PackageManager.PERMISSION_GRANTED
                            if (granted || Prefs.googleEmail.isNotEmpty()) {
                                pickGoogleAccount()
                            } else {
                                accountsPermissionLauncher.launch(Manifest.permission.GET_ACCOUNTS)
                            }
                        }
                        if (detectionFailed) {
                            Spacer(Modifier.height(12.dp))
                            PrimaryButton("👉 이름을 직접 적을게요") { manualInput = true }
                        }
                    }
                    if (choices == null) {
                    Spacer(Modifier.height(12.dp))
                    SecondaryButton("비밀번호를 모르겠어요") {
                        webTask = WebTask(
                            "비밀번호 새로 만들기",
                            "메일 속 링크로 새 비밀번호를 만드세요",
                            "https://github.com/password_reset",
                            detectGithub = true
                        )
                    }
                    SecondaryButton("이름을 직접 적을게요") { manualInput = true }
                    }
                }
            }

            // ------------------------------------------------ 3. 저장소 만들기
            3 -> {
                StepHeader(4, TOTAL_SCREENS, "GitHub에 올리기", "")
                Explain("앱이 자동으로 만들어요.")
                Spacer(Modifier.height(16.dp))
                VerifiedOpenStep(
                    checkKey = "repo-$user",
                    check = { GithubApi.repoCheck(user) },
                    alreadyDoneText = "이미 만들어져 있어요 ✅",
                    newTask = WebTask(
                        "GitHub에 올리기",
                        "자동으로 만들고 있어요…",
                        "https://github.com/new?name=$repo&visibility=public",
                        autoCreateRepo = repo,
                        autoNext = 4,
                        verifyCheck = { GithubApi.repoCheck(user) },
                        verifyNext = 4,
                        verifyIntervalMs = 30_000L,
                        manualFailMessage = "아직 안 만들어졌어요. 초록색 버튼을 눌러주세요"
                    ),
                    next = 4,
                    intervalMs = 30_000L,
                    // 주 경로: 페이지 내부 JS fetch. 실패하면 OkHttp POST,
                    // 그래도 안 되면 크롬 폴백 안내가 뜬다.
                    webAction = {
                        // 주 경로: API 토큰으로 자동 생성. 실패할 때만 웹 폴백.
                        val api = if (GithubDeviceApi.hasToken()) {
                            GithubDeviceApi.ensureRepo(user)
                        } else null
                        if (api?.success == true) {
                            api
                        } else {
                            val js = GithubJsApi.createRepo(context, user)
                            if (js.success) {
                                js
                            } else {
                                val http = GithubWebApi.createRepo(context, user)
                                if (http.success) http
                                else GithubWebApi.Result(
                                    false,
                                    "api:${api?.detail ?: "no-token"} " +
                                        "js:${js.detail} http:${http.detail}"
                                )
                            }
                        }
                    },
                    chromeGuideText =
                        "크롬이 열려요.\n초록색 Create repository 버튼을\n눌러주세요"
                )
            }

            // ------------------------------------------------ 4~6. 파일 올리기
            4, 5, 6 -> {
                val index = screen - 4
                StepHeader(screen + 1, TOTAL_SCREENS, "파일 올리기 ${index + 1} / 3", "")
                Explain("앱이 자동으로 올려요.")
                Spacer(Modifier.height(16.dp))
                // 내용이 비어 있으면 Commit changes 버튼이 비활성화되므로
                // 세 파일 모두 반드시 비어 있지 않은 내용을 채운다.
                val publicKey = remember(index) {
                    Prefs.publicKeyPem.ifBlank {
                        val pair = KeyManager.generate()
                        Prefs.publicKeyPem = pair.publicKeyPem
                        Prefs.privateKeyPem = pair.privateKeyPem
                        Prefs.partnerRegistered = false
                        pair.publicKeyPem
                    }
                }
                val (filename, content) = when (index) {
                    0 -> ".nojekyll" to "drivelog\n"
                    1 -> ".well-known/appspecific/com.tesla.3p.public-key.pem" to publicKey
                    else -> "auth/callback.html" to REDIRECT_HTML
                }
                // 존재가 아니라 내용까지 확인한다. 재설치로 키가 바뀌면
                // 옛 공개키 파일이 남아 있어도 여기서 걸러진다.
                val fileCheck: suspend () -> GithubApi.Check = when (index) {
                    0 -> ({ GithubApi.fileExistsCheck(user, filename) })
                    1 -> ({
                        GithubApi.fileContentCheck(user, filename) { body ->
                            KeyManager.normalizePem(body) ==
                                KeyManager.normalizePem(Prefs.publicKeyPem)
                        }
                    })
                    else -> ({
                        GithubApi.fileContentCheck(user, filename) { body ->
                            body.contains("drivelog://auth-callback")
                        }
                    })
                }
                val encodedPath = filename.split('/').joinToString("/") { Uri.encode(it) }
                VerifiedOpenStep(
                    checkKey = "file-$user-$filename",
                    check = fileCheck,
                    alreadyDoneText = "이미 올라가 있어요 ✅",
                    newTask = WebTask(
                        "파일 올리기 ${index + 1} / 3",
                        "자동으로 올리고 있어요…",
                        fileUrl(filename, content),
                        autoCommit = true,
                        autoNext = screen + 1,
                        verifyCheck = fileCheck,
                        verifyNext = screen + 1
                    ),
                    // 파일은 있는데 내용이 다르면 편집 페이지에서 내용을 교체한다
                    editTask = WebTask(
                        "파일 올리기 ${index + 1} / 3",
                        "자동으로 고치고 있어요…",
                        "https://github.com/$user/$repo/edit/main/$encodedPath",
                        autoCommit = true,
                        autoNext = screen + 1,
                        verifyCheck = fileCheck,
                        verifyNext = screen + 1,
                        editorContent = content
                    ),
                    next = screen + 1,
                    // 주 경로: 페이지 내부 JS fetch. 실패하면 OkHttp POST,
                    // 그래도 안 되면 크롬 폴백 안내가 뜬다.
                    // 내용이 다르면 교체(update), 없으면 생성(create).
                    webAction = { current ->
                        // 주 경로: API 토큰으로 자동 업로드/교체.
                        val api = if (GithubDeviceApi.hasToken()) {
                            GithubDeviceApi.putFile(user, filename, content)
                        } else null
                        if (api?.success == true) {
                            api
                        } else {
                        val mismatch = current == GithubApi.Check.MISMATCH
                        val js = if (mismatch) {
                            GithubJsApi.updateFile(context, user, filename, content)
                        } else {
                            GithubJsApi.createFile(context, user, filename, content)
                        }
                        if (js.success) {
                            js
                        } else {
                            val http = if (mismatch) {
                                GithubWebApi.updateFile(context, user, filename, content)
                            } else {
                                GithubWebApi.createFile(context, user, filename, content)
                            }
                            if (http.success) http
                            else GithubWebApi.Result(
                                false,
                                "api:${api?.detail ?: "no-token"} " +
                                    "js:${js.detail} http:${http.detail}"
                            )
                        }
                        }
                    }
                )
            }

            // ------------------------------------------------ 7. 주소 켜기 + 자동 확인
            7 -> {
                StepHeader(8, TOTAL_SCREENS, "주소 켜기", "")
                var checking by remember { mutableStateOf(false) }
                var failed by remember { mutableStateOf(false) }
                var pagesPrechecking by remember {
                    mutableStateOf(
                        returnedFrom != screen &&
                            autoOpenAttemptedSteps[screen] != true
                    )
                }
                var pagesOpening by remember { mutableStateOf(false) }
                // 설정 페이지는 인앱 WebView가 아니라 크롬(Custom Tab)으로 연다.
                // 열기 전에 안내를 먼저 보여주고, 돌아오면 자동으로 다시 확인한다.
                var pagesChromeGuide by remember { mutableStateOf(false) }
                var pagesChromeOpened by remember { mutableStateOf(false) }
                val pagesUrl = "https://github.com/$user/$repo/settings/pages"
                fun openPages() {
                    pagesChromeGuide = true
                }
                fun launchPagesChrome() {
                    markAutoOpenAttempted(screen)
                    returnedFrom = screen
                    pagesChromeOpened = true
                    openChromeCustomTab(context, pagesUrl)
                }
                // 크롬에서 돌아오면(ON_RESUME) 확인을 자동으로 시작한다
                val pagesActivity = context as? androidx.activity.ComponentActivity
                DisposableEffect(pagesActivity) {
                    val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                        if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME &&
                            pagesChromeOpened
                        ) {
                            pagesChromeOpened = false
                            failed = false
                            checking = true
                        }
                    }
                    pagesActivity?.lifecycle?.addObserver(observer)
                    onDispose { pagesActivity?.lifecycle?.removeObserver(observer) }
                }
                // Pages 자동 켜기가 끝나 돌아오면 확인까지 자동으로 시작
                LaunchedEffect(pagesCheckTrigger) {
                    if (pagesCheckTrigger > 0) {
                        failed = false
                        checking = true
                    }
                }
                // 사용자 사이트(<이름>.github.io)는 main 브랜치에서 자동으로
                // 게시되므로 이 단계는 확인 전용이다. 파일 반영/게시까지
                // 최대 약 2분간 확인만 하고, 그래도 안 뜨면 그때만
                // 설정 페이지를 폴백으로 연다.
                // 수동으로 닫고 돌아온 경우에는 다시 자동으로 열지 않는다.
                LaunchedEffect(Unit) {
                    if (returnedFrom == screen ||
                        autoOpenAttemptedSteps[screen] == true ||
                        checking || failed
                    ) {
                        pagesPrechecking = false
                        return@LaunchedEffect
                    }
                    pagesPrechecking = true
                    // 토큰이 있으면 Pages 켜기도 API로 자동으로 한다 (409=이미 켜짐)
                    if (GithubDeviceApi.hasToken()) {
                        runCatching { GithubDeviceApi.enablePages(user) }
                    }
                    suspend fun pagesLiveOnce(): Boolean = runCatching {
                        val fetched = TeslaApi.fetchText(
                            "https://${Prefs.domain}/.well-known/appspecific/com.tesla.3p.public-key.pem"
                        )
                        val callbackPage = TeslaApi.fetchText(
                            "https://${Prefs.domain}/auth/callback.html"
                        )
                        KeyManager.normalizePem(fetched) ==
                            KeyManager.normalizePem(Prefs.publicKeyPem) &&
                            callbackPage.contains("drivelog://auth-callback")
                    }.getOrDefault(false)
                    // 히스테리시스: 살아 있음이 연속 2회 확인돼야 넘어간다
                    var liveStreak = 0
                    var live = false
                    for (attempt in 1..12) {
                        if (screen != 7 || webTask != null) {
                            pagesPrechecking = false
                            return@LaunchedEffect
                        }
                        if (pagesLiveOnce()) {
                            if (++liveStreak >= 2) {
                                live = true
                                break
                            }
                            delay(2000)
                        } else {
                            liveStreak = 0
                            if (attempt < 12) delay(10_000)
                        }
                    }
                    pagesPrechecking = false
                    if (live) {
                        go(8)
                        return@LaunchedEffect
                    }
                    pagesOpening = true
                    delay(1000)
                    if (webTask == null && returnedFrom != screen &&
                        autoOpenAttemptedSteps[screen] != true
                    ) {
                        openPages()
                    }
                    pagesOpening = false
                }
                if (checking) {
                    Explain("확인하고 있어요…")
                    Spacer(Modifier.height(24.dp))
                    CircularProgressIndicator(modifier = Modifier.size(56.dp))
                } else if (pagesChromeGuide) {
                    Explain("크롬이 열려요.\nBranch에서 main을 고르고\nSave를 눌러주세요")
                    Spacer(Modifier.height(16.dp))
                    PrimaryButton("👉 크롬 열기") { launchPagesChrome() }
                    SecondaryButton("✅ 다 했어요, 다음으로") {
                        failed = false
                        checking = true
                    }
                } else if (failed) {
                    Explain("아직 안 됐어요 😢\n1분쯤 기다렸다가\n아래 버튼을 다시 눌러주세요.")
                    Spacer(Modifier.height(16.dp))
                    PrimaryButton("👉 다시 확인하기") {
                        checking = true
                        failed = false
                    }
                    SecondaryButton("주소 켜는 페이지 다시 열기") { openPages() }
                } else if (returnedFrom == screen) {
                    Explain("다 하셨으면\n아래 버튼을 눌러주세요.\n앱이 자동으로 확인해요.")
                    Spacer(Modifier.height(16.dp))
                    PrimaryButton("👉 확인하기") { checking = true }
                    SecondaryButton("다시 열기") { openPages() }
                } else if (pagesPrechecking) {
                    Explain("확인하고 있어요…")
                    Spacer(Modifier.height(24.dp))
                    CircularProgressIndicator(modifier = Modifier.size(56.dp))
                    Spacer(Modifier.height(16.dp))
                    PrimaryButton("👉 여기를 누르세요") { openPages() }
                } else if (pagesOpening) {
                    Explain("크롬이 열려요.\nBranch에서 main을 고르고\nSave를 눌러주세요")
                    Spacer(Modifier.height(16.dp))
                    PrimaryButton("👉 크롬 열기") { launchPagesChrome() }
                } else {
                    Explain("아래 버튼을 눌러주세요.")
                    Spacer(Modifier.height(16.dp))
                    PrimaryButton("👉 여기를 누르세요") { openPages() }
                }
                LaunchedEffect(checking) {
                    if (!checking) return@LaunchedEffect
                    if (GithubDeviceApi.hasToken()) {
                        runCatching { GithubDeviceApi.enablePages(user) }
                    }
                    // Pages 반영이 늦을 수 있어 약 1분간 자동으로 다시 확인한다.
                    // 히스테리시스: 성공이 연속 2회 확인돼야 넘어간다.
                    var ok = false
                    var okStreak = 0
                    for (attempt in 1..8) {
                        val attemptOk = try {
                            val fetched = TeslaApi.fetchText(
                                "https://${Prefs.domain}/.well-known/appspecific/com.tesla.3p.public-key.pem"
                            )
                            val callbackPage = TeslaApi.fetchText(
                                "https://${Prefs.domain}/auth/callback.html"
                            )
                            KeyManager.normalizePem(fetched) == KeyManager.normalizePem(Prefs.publicKeyPem) &&
                                callbackPage.contains("drivelog://auth-callback")
                        } catch (e: Exception) {
                            // 아직 반영 안 됐거나 연결 문제. 잠시 후 다시 확인한다.
                            false
                        }
                        if (attemptOk) {
                            if (++okStreak >= 2) {
                                ok = true
                                break
                            }
                            delay(2000)
                        } else {
                            okStreak = 0
                            if (attempt < 8) delay(10_000)
                        }
                    }
                    checking = false
                    if (ok) {
                        go(8)
                    } else {
                        failed = true
                    }
                }
            }

            // ------------------------------------------------ 8. 테슬라 등록
            8 -> {
                StepHeader(3, REAL_STEPS, "테슬라에 등록하기", "")
                Explain("① 테슬라 계정으로 로그인\n② 앱 등록 서식은 앱이 채우고 제출해요.\n(처음이면 결제수단 등록 화면이 나올 수 있어요)")
                Spacer(Modifier.height(16.dp))
                OpenThenDone(
                    task = WebTask(
                        "테슬라에 등록하기",
                        "테슬라 계정으로 로그인해 주세요",
                        // 목록부터 연다: 내 앱이 이미 있으면 새로 만들지 않고 그 앱을 연다
                        "https://developer.tesla.com/dashboard",
                        autofill = teslaDevAutofillJs(Prefs.domain),
                        scrapeCodes = true,
                        teslaAutoSubmit = true,
                        teslaGuide = true
                    ),
                    next = 9,
                    autoOpenOnEntry = true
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
                    val nameSuffix = Prefs.domain.substringBefore('.')
                        .replace(Regex("[^A-Za-z0-9]"), "").take(20)
                    CopyRow("애플리케이션 이름 칸 (영어만 돼요)", "DriveLog $nameSuffix", monospace = false)
                    CopyRow("설명 칸", "Personal trip and charging log for my own Tesla, stored only on my phone.", monospace = false)
                    CopyRow("사용 목적 칸", "Personal, non-commercial use. I read my own vehicle's location, speed, odometer and battery level to keep a private driving and charging log on my own phone. No data is shared with anyone else.", monospace = false)
                    CopyRow("OAuth 방식", "Authorization Code and Machine-to-Machine (인증 코드 + 머신 간)", monospace = false)
                    CopyRow("주소 칸 — 영어로 Allowed Origins라고 써 있어요", "https://${Prefs.domain}")
                    CopyRow("돌아올 주소 칸 — 영어로 Redirect URIs라고 써 있어요", "https://${Prefs.domain}/auth/callback.html")
                    CopyRow("체크할 항목 — 이 영어 단어들을 찾아 체크하세요", "openid, offline_access, vehicle_device_data, vehicle_location")
                }
            }

            // ------------------------------------------------ 9. 코드 자동으로 찾고 연결
            9 -> {
                StepHeader(4, REAL_STEPS, "연결하기", "")
                var manualPaste by remember { mutableStateOf(false) }
                val foundBoth = scrapedId.isNotBlank() && scrapedSecret.isNotBlank()

                fun connect() {
                    val wasScraped = !manualPaste
                    Prefs.clientId = scrapedId.trim()
                    Prefs.clientSecret = scrapedSecret.trim()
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
                            } catch (e: Exception) {
                                if (wasScraped) {
                                    // 자동으로 읽은 코드가 틀렸을 수 있다.
                                    // 직접 붙여넣기 칸을 바로 펼쳐준다.
                                    manualPaste = true
                                    error = "코드가 안 맞아요. 직접 붙여넣어 주세요."
                                } else {
                                    error = "연결이 안 됐어요 😢\n테슬라 앱 설정에 주소가 빠졌을 수 있어요.\n'테슬라 페이지 열기'를 누르고\n노란 안내대로 '수정하기' → '저장'을 해주세요."
                                }
                            } finally {
                                busy = false
                            }
                        }
                    }
                }

                // 코드를 자동으로 찾았으면 연결 버튼까지 자동으로 누른다
                LaunchedEffect(autoConnect, foundBoth) {
                    if (autoConnect && foundBoth && !busy) {
                        autoConnect = false
                        connect()
                    }
                }
                if (busy) {
                    Explain("연결하고 있어요…\n잠시만 기다려 주세요.")
                    Spacer(Modifier.height(24.dp))
                    CircularProgressIndicator(modifier = Modifier.size(56.dp))
                } else if (foundBoth && !manualPaste) {
                    // 앱이 페이지에서 코드를 직접 찾았다. 사용자는 버튼 하나만 누른다.
                    Explain("코드를 자동으로 찾았어요 ✅\n아래 버튼만 누르세요.")
                    Spacer(Modifier.height(16.dp))
                    PrimaryButton("👉 연결하기") { connect() }
                    SecondaryButton("자동으로 못 찾았으면 여기를 누르세요") { manualPaste = true }
                } else if (!manualPaste) {
                    HandsOnBadge()
                    Explain("아래 파란 버튼을 누르면\n테슬라 화면이 열려요.\n화면 위 노란 안내대로 누르기만 하면\n코드는 앱이 읽어요.")
                    Spacer(Modifier.height(16.dp))
                    PrimaryButton(
                        if (returnedFrom == screen) "👉 다시 열기" else "👉 테슬라 페이지 열기"
                    ) {
                        webTask = WebTask(
                            "연결하기",
                            "화면 위 노란 안내를 따라 해주세요",
                            "https://developer.tesla.com/dashboard",
                            scrapeCodes = true,
                            teslaGuide = true
                        )
                    }
                    SecondaryButton("자동으로 못 찾았으면 여기를 누르세요") { manualPaste = true }
                } else {
                    // 숨은 폴백: 자동 찾기가 실패했을 때만 직접 붙여넣는다
                    HandsOnBadge()
                    val myApp = teslaAppName(Prefs.domain)
                    Explain("테슬라 화면에서 코드 두 개를\n복사해 와야 해요.\n먼저 아래 파란 버튼을 누르세요.")
                    PrimaryButton("👉 테슬라 페이지 열기") {
                        webTask = WebTask(
                            "연결하기",
                            "화면 위 노란 안내를 따라 해주세요",
                            "https://developer.tesla.com/dashboard",
                            scrapeCodes = true,
                            teslaGuide = true
                        )
                    }
                    Text(
                        "열린 테슬라 화면에서 이렇게 하세요",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp)
                    )
                    StepCard(1, "'$myApp' 상자 안의\n회색 '세부내역 확인'을 누르세요.")
                    StepCard(2, "화면 위쪽 '자격 증명 및 API'를 누르세요.\n(이미 밑줄이 있으면 그대로 두세요)")
                    StepCard(3, "'고객 ID' 오른쪽의 네모 두 개 겹친 모양을 누르세요. (복사돼요)\n→ 왼쪽 위 '닫기'\n→ 아래 첫 번째 칸의 '붙여넣기'")
                    StepCard(4, "다시 '테슬라 페이지 열기' → 'Client Secrets' 아래 점(•••) 오른쪽 눈 모양을 누르세요.\n→ 나타난 글자를 꾹 눌러 '전체 선택' → '복사'\n→ '닫기' → 두 번째 칸의 '붙여넣기'")
                    Text(
                        "⚠️ 'Generate Secret' 버튼은 누르지 마세요",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = scrapedId,
                            onValueChange = { scrapedId = it },
                            label = { Text("① 고객 ID (Client ID)", fontSize = 16.sp) },
                            singleLine = true,
                            textStyle = TextStyle(fontSize = 18.sp),
                            modifier = Modifier.weight(1f).height(72.dp)
                        )
                        TextButton(onClick = {
                            clipboard.getText()?.text?.let { scrapedId = it.trim() }
                        }) { Text("붙여넣기", fontSize = 18.sp, fontWeight = FontWeight.Bold) }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = scrapedSecret,
                            onValueChange = { scrapedSecret = it },
                            label = { Text("② Client Secret", fontSize = 16.sp) },
                            singleLine = true,
                            textStyle = TextStyle(fontSize = 18.sp),
                            modifier = Modifier.weight(1f).height(72.dp)
                        )
                        TextButton(onClick = {
                            clipboard.getText()?.text?.let { scrapedSecret = it.trim() }
                        }) { Text("붙여넣기", fontSize = 18.sp, fontWeight = FontWeight.Bold) }
                    }
                    Spacer(Modifier.height(20.dp))
                    PrimaryButton("👉 연결하기", enabled = foundBoth) { connect() }
                    SecondaryButton("자동으로 찾기") { manualPaste = false }
                }
            }

            // ------------------------------------------------ 10. 테슬라 로그인
            10 -> {
                StepHeader(5, REAL_STEPS, "마지막: 내 차 허락하기", "")
                if (Prefs.refreshToken.isEmpty() && error.isEmpty() && !busy) {
                    Explain("✅ 코드는 앱이 읽어서 저장했어요.\n복사할 필요 없어요.")
                }
                HandsOnBadge()
                StepCard(1, "아래 파란 버튼을 누르면\n테슬라 로그인 화면이 열려요.")
                StepCard(2, "이메일 → '다음' → 비밀번호 → '로그인'\n→ 인증 숫자 6자리를 넣으세요.")
                StepCard(3, "'허용(Allow)' 화면이 나오면\n네모 칸을 모두 체크하고 '허용'을 누르세요.")
                StepCard(4, "끝! 앱으로 저절로 돌아와요.")
                Spacer(Modifier.height(8.dp))

                fun openTeslaLogin() {
                    markAutoOpenAttempted(screen)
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
                        "마지막 단계 · 로그인하고 '허용'",
                        url,
                        teslaGuide = true
                    )
                }

                val shouldAutoOpen = false &&
                    !busy &&
                    Prefs.refreshToken.isEmpty() &&
                    returnedFrom != screen &&
                    autoOpenAttemptedSteps[screen] != true
                LaunchedEffect(screen, shouldAutoOpen) {
                    if (!shouldAutoOpen) return@LaunchedEffect
                    delay(1000)
                    if (webTask == null && !busy && returnedFrom != screen &&
                        autoOpenAttemptedSteps[screen] != true
                    ) {
                        openTeslaLogin()
                    }
                }
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(56.dp))
                    Explain("연결하고 있어요…")
                } else {
                    if (shouldAutoOpen) {
                        Explain("자동으로 열고 있어요…")
                    }
                    PrimaryButton("👉 테슬라 로그인 열기") { openTeslaLogin() }
                    if (Prefs.refreshToken.isNotEmpty()) {
                        SecondaryButton("이미 로그인했어요, 다음으로") { go(11) }
                    }
                    if (error.isNotEmpty()) {
                        SecondaryButton("테슬라 코드 다시 읽기") {
                            scrapedSecret = ""
                            Prefs.clientSecret = ""
                            Prefs.partnerRegistered = false
                            go(9)
                        }
                    }
                }
            }

            // ------------------------------------------------ 11. 차 고르기 (한 대면 자동)
            11 -> {
                StepHeader(6, REAL_STEPS, "내 차 고르기", "")
                var vehicles by remember { mutableStateOf<List<VehicleInfo>>(emptyList()) }
                var loading by remember { mutableStateOf(true) }
                var reload by remember { mutableIntStateOf(0) }

                fun pick(vehicle: VehicleInfo) {
                    Prefs.vin = vehicle.vin
                    Prefs.vehicleName = vehicle.displayName
                    Prefs.setupDone = true
                    PollService.start(context)
                    go(12)
                }

                LaunchedEffect(reload) {
                    loading = true
                    try {
                        // VIN이 빈 차량은 쓸 수 없으므로 제외한다.
                        // 전부 비어 있으면 오류로 보고 다시 찾기 버튼을 보여준다.
                        vehicles = TeslaApi.listVehicles().filter { it.vin.isNotBlank() }
                        error = when {
                            vehicles.isEmpty() ->
                                "차가 안 보여요 😢\n아래 버튼을 다시 눌러주세요."
                            vehicles.size == 1 -> {
                                // 차가 한 대만 있으면 고를 필요 없이 자동으로 정한다
                                pick(vehicles[0])
                                ""
                            }
                            else -> ""
                        }
                    } catch (e: Exception) {
                        error = "차를 못 찾았어요 😢\n아래 버튼을 다시 눌러주세요."
                    } finally {
                        loading = false
                    }
                }
                if (loading) {
                    Explain("차를 찾고 있어요…")
                    Spacer(Modifier.height(24.dp))
                    CircularProgressIndicator(modifier = Modifier.size(56.dp))
                } else if (vehicles.size > 1) {
                    Explain("기록할 차를 눌러주세요.")
                    vehicles.forEach { vehicle ->
                        Spacer(Modifier.height(12.dp))
                        PrimaryButton("🚗 ${vehicle.displayName}") { pick(vehicle) }
                    }
                } else {
                    Spacer(Modifier.height(16.dp))
                    PrimaryButton("👉 다시 찾기") { reload++ }
                }
            }

            // ------------------------------------------------ 12. 끝
            else -> {
                StepHeader(7, REAL_STEPS, "끝났어요 🎉", "")
                Explain("이제 운전하면\n자동으로 기록돼요.")
                // 알림 권한은 여기서 바로 묻는다 (설정에서 찾을 필요 없음)
                val notifLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                    androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
                ) { }
                LaunchedEffect(Unit) {
                    PollService.start(context)
                    if (android.os.Build.VERSION.SDK_INT >= 33 &&
                        androidx.core.content.ContextCompat.checkSelfPermission(
                            context, android.Manifest.permission.POST_NOTIFICATIONS
                        ) != android.content.pm.PackageManager.PERMISSION_GRANTED
                    ) {
                        notifLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
                val powerManager = context.getSystemService(android.content.Context.POWER_SERVICE)
                    as android.os.PowerManager
                var batteryOk by remember {
                    mutableStateOf(powerManager.isIgnoringBatteryOptimizations(context.packageName))
                }
                // 배터리 설정 화면에서 돌아오면(ON_RESUME) 다시 확인한다
                val activity = context as? androidx.activity.ComponentActivity
                androidx.compose.runtime.DisposableEffect(activity) {
                    val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                        if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                            batteryOk = powerManager
                                .isIgnoringBatteryOptimizations(context.packageName)
                        }
                    }
                    activity?.lifecycle?.addObserver(observer)
                    onDispose { activity?.lifecycle?.removeObserver(observer) }
                }
                Spacer(Modifier.height(12.dp))
                if (SignalServer.ready) RealtimeSignalCard()
                Spacer(Modifier.height(16.dp))
                if (!batteryOk) {
                    Explain("기록이 빠지지 않게\n아래 버튼을 누르고\n허용을 눌러주세요.")
                    Spacer(Modifier.height(12.dp))
                    PrimaryButton("👉 기록이 빠지지 않게 하기") {
                        runCatching {
                            context.startActivity(
                                android.content.Intent(
                                    android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                    Uri.parse("package:${context.packageName}")
                                )
                            )
                        }
                        returnedFrom = screen
                    }
                    SecondaryButton("나중에 할게요, 기록 보러 가기") {
                        Prefs.wizardStep = 0
                        onDone()
                    }
                } else {
                    PrimaryButton("👉 기록 보러 가기") {
                        Prefs.wizardStep = 0
                        onDone()
                    }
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
                TextButton(onClick = { go(if (screen == 8 && SignalServer.ready) 0 else screen - 1) }) {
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
