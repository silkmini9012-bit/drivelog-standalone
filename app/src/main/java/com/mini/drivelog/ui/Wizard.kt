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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mini.drivelog.data.KeyManager
import com.mini.drivelog.data.Prefs
import com.mini.drivelog.data.TeslaApi
import com.mini.drivelog.data.TeslaApiException
import com.mini.drivelog.data.VehicleInfo
import com.mini.drivelog.service.PollService
import kotlinx.coroutines.launch
import java.security.SecureRandom

private const val TOTAL_STEPS = 8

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

/**
 * 원터치 설정 마법사.
 * 원칙: 화면마다 지금 누를 큰 버튼 하나, 주소 입력은 GitHub 사용자명과
 * Client ID/Secret 붙여넣기만, 나머지는 앱이 URL을 만들어 열고 자동 검증한다.
 *
 * 1 키 생성 → 2 GitHub 사용자명 → 3 저장소+파일 3개(사전입력 URL) →
 * 4 Pages 켜기+자동 검증 → 5 테슬라 개발자 등록(자동완성)+ID/Secret →
 * 6 파트너 등록(자동) → 7 테슬라 로그인(OAuth) → 8 차량 선택
 */
@Composable
fun WizardScreen(onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by remember { mutableIntStateOf(Prefs.wizardStep.coerceIn(0, TOTAL_STEPS - 1)) }
    var webTask by remember { mutableStateOf<WebTask?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var info by remember { mutableStateOf("") }

    fun go(next: Int) {
        step = next.coerceIn(0, TOTAL_STEPS - 1)
        Prefs.wizardStep = step
        error = ""
        info = ""
    }

    val username = remember { mutableStateOf(Prefs.domain.removeSuffix(".github.io")) }
    val domain = "${username.value.trim().lowercase()}.github.io"

    // OAuth 콜백 수신 (7단계)
    val callback by AuthCallbackBus.callbacks.collectAsState()
    LaunchedEffect(callback) {
        val cb = callback ?: return@LaunchedEffect
        AuthCallbackBus.consume()
        if (step != 6) return@LaunchedEffect
        when {
            cb.error != null -> error = "테슬라 로그인이 취소/실패했습니다: ${cb.error}"
            cb.code.isNullOrEmpty() -> error = "인증 코드를 받지 못했습니다. 다시 시도하세요."
            cb.state != Prefs.oauthState -> error = "state 검증에 실패했습니다. 다시 로그인하세요."
            else -> {
                busy = true
                try {
                    TeslaApi.exchangeCode(
                        code = cb.code,
                        redirectUri = "https://${Prefs.domain}/auth/callback.html"
                    )
                    info = "테슬라 계정 연결 완료!"
                    go(7)
                } catch (e: TeslaApiException) {
                    error = "토큰 교환 실패\n${e.message}"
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
            onClose = { webTask = null }
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp)
    ) {
        when (step) {
            // ------------------------------------------------ 1. 키 생성
            0 -> {
                StepHeader(1, TOTAL_STEPS, "암호 키 만들기",
                    "테슬라가 내 앱을 식별하는 데 쓰는 키를 폰 안에서 만듭니다. 버튼 한 번이면 끝납니다.")
                var hasKey by remember { mutableStateOf(Prefs.publicKeyPem.isNotEmpty()) }
                if (hasKey) {
                    DoneBadge("키가 준비됐습니다")
                    Spacer(Modifier.height(12.dp))
                    CodeBlock("공개키 (다음 단계에서 자동으로 올라갑니다)", Prefs.publicKeyPem)
                    Spacer(Modifier.height(12.dp))
                    PrimaryButton("다음") { go(1) }
                    TextButton(onClick = {
                        val pair = KeyManager.generate()
                        Prefs.publicKeyPem = pair.publicKeyPem
                        Prefs.privateKeyPem = pair.privateKeyPem
                        Prefs.partnerRegistered = false
                        info = "새 키를 만들었습니다. 공개키 파일을 다시 올려야 합니다."
                    }) { Text("키 새로 만들기 (기존 키 폐기)") }
                } else {
                    PrimaryButton("키 만들기") {
                        val pair = KeyManager.generate()
                        Prefs.publicKeyPem = pair.publicKeyPem
                        Prefs.privateKeyPem = pair.privateKeyPem
                        hasKey = true
                    }
                }
            }

            // ------------------------------------------------ 2. GitHub 사용자명
            1 -> {
                StepHeader(2, TOTAL_STEPS, "GitHub 사용자명 입력",
                    "공개키를 올릴 무료 주소(GitHub Pages)를 만듭니다. GitHub 계정이 없으면 아래 버튼으로 먼저 가입하세요.")
                OutlinedTextField(
                    value = username.value,
                    onValueChange = { username.value = it.trim() },
                    label = { Text("GitHub 사용자명") },
                    placeholder = { Text("예: mini9012") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                if (username.value.isNotBlank()) {
                    Text("내 주소: https://$domain", fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(16.dp))
                val valid = username.value.matches(Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?$"))
                PrimaryButton("다음", enabled = valid) {
                    Prefs.domain = domain
                    go(2)
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        webTask = WebTask(
                            "GitHub 가입",
                            "이메일/비밀번호로 가입한 뒤, 가입한 사용자명을 앱에 입력하세요.",
                            "https://github.com/signup"
                        )
                    },
                    modifier = Modifier.fillMaxWidth().height(48.dp)
                ) { Text("GitHub 계정이 없어요 (가입하기)") }
            }

            // ------------------------------------------------ 3. 저장소 + 파일
            2 -> {
                StepHeader(3, TOTAL_STEPS, "GitHub에 파일 올리기",
                    "버튼을 누르면 이름과 내용이 미리 채워진 화면이 열립니다. 로그인만 하고 초록색 버튼(Commit/Create)만 누르면 됩니다. 4개를 순서대로 하세요.")
                val user = username.value.trim().lowercase()
                val repo = "$user.github.io"
                var doneCount by remember { mutableIntStateOf(0) }

                fun fileUrl(filename: String, content: String): String =
                    "https://github.com/$user/$repo/new/main" +
                        "?filename=${Uri.encode(filename)}&value=${Uri.encode(content)}"

                val tasks = listOf(
                    Triple(
                        "① 저장소 만들기",
                        "로그인 후 아래쪽 초록색 'Create repository' 버튼만 누르세요.",
                        "https://github.com/new?name=$repo&visibility=public"
                    ),
                    Triple(
                        "② .nojekyll 파일",
                        "오른쪽 위 초록색 'Commit changes' 버튼만 누르세요.",
                        fileUrl(".nojekyll", "")
                    ),
                    Triple(
                        "③ 공개키 파일",
                        "내용이 미리 채워져 있습니다. 'Commit changes'만 누르세요.",
                        fileUrl(".well-known/appspecific/com.tesla.3p.public-key.pem", Prefs.publicKeyPem)
                    ),
                    Triple(
                        "④ 로그인 복귀 페이지",
                        "내용이 미리 채워져 있습니다. 'Commit changes'만 누르세요.",
                        fileUrl("auth/callback.html", REDIRECT_HTML)
                    )
                )
                tasks.forEachIndexed { index, (label, guide, url) ->
                    val done = index < doneCount
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (done) {
                            OutlinedButton(onClick = {}, enabled = false, modifier = Modifier.weight(1f).height(52.dp)) {
                                Text("$label ✓")
                            }
                        } else {
                            PrimaryButton(label) {
                                webTask = WebTask(label, guide, url)
                            }
                        }
                    }
                    if (!done && index == doneCount) {
                        TextButton(onClick = { doneCount++ }) {
                            Text("했어요, 다음 파일로 →")
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                PrimaryButton("4개 다 했어요, 다음", enabled = doneCount >= 4) { go(3) }
                Text(
                    "이미 만들어 둔 경우: 각 버튼을 눌러 파일이 있는지 확인하고 '했어요'로 넘어가면 됩니다. " +
                        "파일이 이미 있으면 GitHub가 편집 화면을 보여주는데, 내용이 같으면 그냥 닫으세요.",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                    modifier = Modifier.padding(top = 10.dp)
                )
            }

            // ------------------------------------------------ 4. Pages + 검증
            3 -> {
                StepHeader(4, TOTAL_STEPS, "웹 주소 켜기 + 자동 확인",
                    "GitHub Pages를 켜면 내 주소가 살아납니다. 켠 뒤 앱이 자동으로 확인합니다.")
                val user = username.value.trim().lowercase()
                var verified by remember { mutableStateOf(false) }
                PrimaryButton("① Pages 설정 열기") {
                    webTask = WebTask(
                        "Pages 켜기",
                        "'Branch' 항목에서 main을 선택하고 Save를 누르세요. (Source는 'Deploy from a branch')",
                        "https://github.com/$user/$user.github.io/settings/pages"
                    )
                }
                Spacer(Modifier.height(10.dp))
                PrimaryButton("② 자동으로 확인하기", enabled = !busy) {
                    busy = true
                    error = ""
                    info = ""
                    scope.launch {
                        try {
                            val keyUrl = "https://${Prefs.domain}/.well-known/appspecific/com.tesla.3p.public-key.pem"
                            val fetched = TeslaApi.fetchText(keyUrl)
                            if (KeyManager.normalizePem(fetched) != KeyManager.normalizePem(Prefs.publicKeyPem)) {
                                error = "공개키 내용이 앱의 키와 다릅니다. 3단계 ③ 파일을 다시 확인하세요."
                            } else {
                                val callback = TeslaApi.fetchText("https://${Prefs.domain}/auth/callback.html")
                                if (!callback.contains("drivelog://auth-callback")) {
                                    error = "로그인 복귀 페이지 내용이 다릅니다. 3단계 ④ 파일을 다시 확인하세요."
                                } else {
                                    verified = true
                                    info = "공개키와 복귀 페이지 모두 정상입니다!"
                                }
                            }
                        } catch (e: TeslaApiException) {
                            error = "아직 주소가 안 열립니다. Pages를 켠 직후면 1~2분 걸릴 수 있어요. " +
                                "잠시 후 다시 눌러보세요.\n(${e.message})"
                        } finally {
                            busy = false
                        }
                    }
                }
                if (busy) {
                    Spacer(Modifier.height(10.dp))
                    CircularProgressIndicator()
                }
                if (verified) {
                    Spacer(Modifier.height(12.dp))
                    DoneBadge("검증 통과")
                    Spacer(Modifier.height(12.dp))
                    PrimaryButton("다음") { go(4) }
                }
            }

            // ------------------------------------------------ 5. 테슬라 개발자 등록
            4 -> {
                StepHeader(5, TOTAL_STEPS, "테슬라 개발자 앱 등록",
                    "버튼을 누르면 등록 화면이 열리고 양식이 자동으로 채워집니다. 테슬라 계정 로그인(MFA 포함)만 직접 하고, 제출 후 발급되는 Client ID와 Secret을 아래에 붙여넣으세요.")
                var clientId by remember { mutableStateOf(Prefs.clientId) }
                var clientSecret by remember { mutableStateOf(Prefs.clientSecret) }
                PrimaryButton("테슬라 개발자 등록 열기") {
                    webTask = WebTask(
                        "테슬라 개발자 앱 등록",
                        "로그인 → 앱 등록 양식이 자동으로 채워집니다. 확인 후 제출하고 Client ID/Secret을 복사하세요.",
                        "https://developer.tesla.com/",
                        autofill = teslaDevAutofillJs(Prefs.domain)
                    )
                }
                Spacer(Modifier.height(14.dp))
                OutlinedTextField(
                    value = clientId,
                    onValueChange = { clientId = it },
                    label = { Text("Client ID 붙여넣기") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = clientSecret,
                    onValueChange = { clientSecret = it },
                    label = { Text("Client Secret 붙여넣기") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(14.dp))
                PrimaryButton(
                    "저장하고 다음",
                    enabled = clientId.isNotBlank() && clientSecret.isNotBlank()
                ) {
                    Prefs.clientId = clientId
                    Prefs.clientSecret = clientSecret
                    go(5)
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    "자동완성이 안 채워졌으면 아래 값을 복사해 직접 붙여넣으세요.",
                    fontWeight = FontWeight.SemiBold, fontSize = 14.sp
                )
                CopyRow("앱 이름 (Name)", "DriveLog 단독", monospace = false)
                CopyRow("설명 (Description)", "개인 차량 주행/충전 기록을 본인 기기에만 저장하는 개인용 로거", monospace = false)
                CopyRow("Allowed Origins", "https://${Prefs.domain}")
                CopyRow("Redirect URIs", "https://${Prefs.domain}/auth/callback.html")
                CopyRow("스코프 (체크할 항목)", "openid, offline_access, vehicle_device_data, vehicle_location")
            }

            // ------------------------------------------------ 6. 파트너 등록 (자동)
            5 -> {
                StepHeader(6, TOTAL_STEPS, "테슬라에 내 주소 등록",
                    "버튼 하나로 앱이 자동으로 등록합니다. 테슬라가 내 주소에서 공개키를 가져가 확인합니다.")
                if (Prefs.partnerRegistered) {
                    DoneBadge("등록 완료")
                    Spacer(Modifier.height(12.dp))
                    PrimaryButton("다음") { go(6) }
                } else {
                    PrimaryButton(if (busy) "등록 중…" else "자동 등록하기", enabled = !busy) {
                        busy = true
                        error = ""
                        scope.launch {
                            try {
                                val token = TeslaApi.partnerToken(Prefs.clientId, Prefs.clientSecret)
                                TeslaApi.registerPartner(token, Prefs.domain)
                                Prefs.partnerRegistered = true
                                info = "등록 완료! 다음 단계로 넘어가세요."
                            } catch (e: TeslaApiException) {
                                error = "등록 실패\n${e.message}\n\n" +
                                    "공개키 주소가 열리는지, Client ID/Secret이 맞는지 확인하세요."
                            } finally {
                                busy = false
                            }
                        }
                    }
                    if (busy) {
                        Spacer(Modifier.height(10.dp))
                        CircularProgressIndicator()
                    }
                }
            }

            // ------------------------------------------------ 7. 테슬라 로그인
            6 -> {
                StepHeader(7, TOTAL_STEPS, "테슬라 계정 연결",
                    "버튼을 누르면 테슬라 로그인 화면이 열립니다. 로그인하고 권한 허용을 누르면 자동으로 앱으로 돌아옵니다.")
                PrimaryButton(if (busy) "연결 중…" else "테슬라 로그인", enabled = !busy) {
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
                        "테슬라 로그인",
                        "테슬라 계정으로 로그인하고 '허용'을 누르세요. 자동으로 앱으로 돌아옵니다.",
                        url
                    )
                }
                if (busy) {
                    Spacer(Modifier.height(10.dp))
                    CircularProgressIndicator()
                }
                if (Prefs.refreshToken.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    DoneBadge("이미 연결된 계정이 있습니다")
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { go(7) }, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                        Text("다시 로그인하지 않고 다음")
                    }
                }
            }

            // ------------------------------------------------ 8. 차량 선택
            else -> {
                StepHeader(8, TOTAL_STEPS, "차량 선택",
                    "기록할 차량을 고르면 설정이 끝납니다.")
                var vehicles by remember { mutableStateOf<List<VehicleInfo>>(emptyList()) }
                LaunchedEffect(Unit) {
                    busy = true
                    try {
                        vehicles = TeslaApi.listVehicles()
                        if (vehicles.isEmpty()) error = "계정에 차량이 없습니다."
                    } catch (e: TeslaApiException) {
                        error = "차량 목록 조회 실패\n${e.message}"
                    } finally {
                        busy = false
                    }
                }
                if (busy) CircularProgressIndicator()
                vehicles.forEach { vehicle ->
                    Spacer(Modifier.height(8.dp))
                    PrimaryButton("${vehicle.displayName}  (${vehicle.vin.takeLast(6)})") {
                        Prefs.vin = vehicle.vin
                        Prefs.vehicleName = vehicle.displayName
                        Prefs.setupDone = true
                        Prefs.wizardStep = 0
                        PollService.start(context)
                        onDone()
                    }
                }
            }
        }

        if (info.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Text(info, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
        }
        if (error.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Text(error, color = MaterialTheme.colorScheme.error)
        }

        Spacer(Modifier.height(24.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            if (step > 0) {
                TextButton(onClick = { go(step - 1) }) { Text("← 이전 단계") }
            } else {
                Spacer(Modifier.height(1.dp))
            }
            if (Prefs.setupDone) {
                TextButton(onClick = onDone) { Text("설정 닫기") }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            "비밀번호는 앱이 받거나 저장하지 않습니다. 로그인 화면은 GitHub/테슬라 공식 페이지입니다.",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
        )
    }
}
