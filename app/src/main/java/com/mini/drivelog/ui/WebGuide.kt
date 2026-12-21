package com.mini.drivelog.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.view.MotionEvent
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.mini.drivelog.data.ChromeUserAgent
import org.json.JSONObject

/**
 * 단계 안내 바가 고정된 인앱 WebView.
 * - GitHub/Tesla 페이지를 앱 안에서 열고, 상단에 "지금 할 일"을 항상 표시한다.
 * - drivelog:// 딥링크는 가로채서 AuthCallbackBus로 전달한다(OAuth 콜백).
 * - autofillJs가 있으면 페이지 로드 완료마다 주입한다(테슬라 개발자 폼 자동완성).
 * - onGithubUsername이 있으면 로그인된 GitHub 이름을 자동으로 감지해 알려준다.
 *   GitHub은 로그인 상태 페이지에 <meta name="user-login"> 태그를 넣는다.
 *   사용자는 자기 아이디를 몰라도 되고, 적을 필요도 없다.
 * - 로그인/비밀번호는 사용자가 직접 입력하며 앱은 저장하지 않는다.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebGuideScreen(
    title: String,
    guide: String,
    url: String,
    autofillJs: String? = null,
    // autofillJs를 주입할 주소에 포함돼야 하는 문자열 (null이면 모든 페이지)
    autofillHostContains: String? = "developer.tesla.com",
    onGithubUsername: ((String) -> Unit)? = null,
    // 1.5초마다 실행해 페이지에서 값을 읽어오는 JS. 결과(JSON 문자열)를 콜백으로 넘긴다.
    // 예: 테슬라 등록 후 화면에 나온 코드를 사용자가 복사하지 않아도 앱이 직접 읽는다.
    pollJs: String? = null,
    onPollResult: ((String) -> Unit)? = null,
    // true면 github.com/signup에서 Google 로그인 버튼을 찾아
    // 화면에 보이게 스크롤+강조하고 자동으로 눌러준다.
    // (구글 계정으로 만든 GitHub 계정은 비밀번호 로그인이 안 된다)
    githubGoogleLogin: Boolean = false,
    // 폰에서 고른 구글 계정 이메일. 구글 로그인 페이지에서 자동으로 채우고 다음을 누른다.
    googleEmail: String = "",
    // true면 GitHub 파일 편집 페이지에서 Commit changes를 자동으로 눌러준다
    // (다이얼로그 확인 버튼까지). 커밋 후 편집 페이지를 벗어나면 onAutoDone 호출.
    githubAutoCommit: Boolean = false,
    // 저장소 이름(<사용자>.github.io)을 주면 Create repository를 자동으로 눌러준다.
    // 이미 있는 저장소면 그것도 완료로 보고 onAutoDone 호출.
    githubAutoCreateRepo: String? = null,
    // true면 GitHub Pages Save 자동 클릭 완료를 감지해 onAutoDone 호출
    githubPagesAuto: Boolean = false,
    // true면 테슬라 개발자 등록 폼 제출 버튼을 자동으로 눌러준다
    // (필수 칸이 비어 있으면 누르지 않고 안내만 바꾼다)
    teslaAutoSubmit: Boolean = false,
    // true면 테슬라 로그인/등록/허용 화면에서 "지금 할 일"을 큰 노란 글씨로
    // 화면마다 알려주고, 직접 적어야 할 칸을 노랗게 칠해 보여준다.
    teslaGuide: Boolean = false,
    // 내 테슬라 개발자 앱 이름. 주면 목록에서 그 앱을 찾아 열고(이미 있으면 새로
    // 만들지 않는다) Client ID/Secret 화면까지 앱이 이동한다.
    teslaAppName: String? = null,
    // 기존 파일 내용을 이 값으로 바꿔야 할 때(재설치로 키가 바뀐 경우 등)
    // 편집기 내용을 이 값으로 교체한 뒤 자동 커밋한다.
    githubEditorContent: String? = null,
    // 자동 확인이 막혀도 사용자가 직접 넘어갈 수 있는 큰 버튼.
    // null이 아니면 안내 바 아래에 항상 표시한다.
    onManualDone: (() -> Unit)? = null,
    // 수동 완료 버튼을 눌렀지만 검증에서 아직 안 된 것으로 나오면 보여줄 안내.
    // 검증 없이 다음 단계로 넘어가지 않기 위한 것이다.
    manualDoneMessage: String = "",
    // 자동 동작이 끝나면 호출된다. 위저드는 웹 화면을 닫고 다음 단계로 넘어간다.
    onAutoDone: (() -> Unit)? = null,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    var loading by remember { mutableStateOf(true) }
    var currentUrl by remember { mutableStateOf(url) }
    var usernameFound by remember { mutableStateOf(false) }
    var autoDoneFired by remember { mutableStateOf(false) }
    fun fireAutoDone() {
        if (autoDoneFired) return
        autoDoneFired = true
        onAutoDone?.invoke()
    }
    // 안내 문구. Google 버튼을 못 찾으면 폴백 문구로 바뀐다.
    var guideText by remember { mutableStateOf(guide) }
    // 테슬라 화면용 큰 안내 (노란 바)
    var bigText by remember { mutableStateOf("") }
    var bigHandsOn by remember { mutableStateOf(false) }

    // 로그인된 GitHub 이름 자동 감지 (한 번만 알린다)
    fun detectGithubUsername(view: WebView?) {
        if (onGithubUsername == null || usernameFound || view == null) return
        view.evaluateJavascript(GITHUB_USERNAME_JS) { result ->
            if (usernameFound) return@evaluateJavascript
            // evaluateJavascript 결과는 JSON 문자열이라 따옴표가 붙어 온다
            val name = result?.trim()?.trim('"')?.trim().orEmpty()
            if (name != "null" && name.matches(GITHUB_USERNAME_REGEX)) {
                usernameFound = true
                onGithubUsername(name)
            }
        }
    }

    BackHandler { onClose() }

    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // ---- 단계 안내 바 ----
        // 안내 바는 한 줄 고정. 길면 말줄임 처리해 페이지와 겹치지 않는다.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f))
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onClose, modifier = Modifier.height(48.dp)) {
                Icon(Icons.Default.Close, contentDescription = null)
                Text(" 닫기", fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1)
            }
            Text(
                guideText,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.9f),
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp)
            )
            IconButton(onClick = { openUrl(context, currentUrl) }) {
                Icon(Icons.Default.OpenInBrowser, contentDescription = "외부 브라우저로 열기")
            }
        }
        // 자동 확인이 막혀도 사용자가 직접 넘어갈 수 있게 항상 보여준다
        if (onManualDone != null) {
            TextButton(
                onClick = onManualDone,
                modifier = Modifier.fillMaxWidth().height(56.dp)
            ) {
                Text(
                    "✅ 다 했어요, 다음으로",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
        }
        if (manualDoneMessage.isNotEmpty()) {
            Text(
                manualDoneMessage,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.error,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
            )
        }
        if (bigText.isNotEmpty()) BigInstruction(bigText, bigHandsOn)
        if (loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())

        val webView = remember {
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                // 크롬과 똑같이 보이게 한다. 기본 WebView UA의 "; wv" 표식이
                // 있으면 GitHub이 인앱 WebView로 알아보고 크롬과 다르게
                // 동작해 편집기 Commit 버튼이 눌리지 않았다.
                settings.userAgentString = ChromeUserAgent.get(context)
                @Suppress("DEPRECATION")
                settings.databaseEnabled = true
                settings.javaScriptCanOpenWindowsAutomatically = true
                settings.setSupportMultipleWindows(false)
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                settings.cacheMode = WebSettings.LOAD_DEFAULT
                settings.builtInZoomControls = false
                settings.displayZoomControls = false
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val uri: Uri = request?.url ?: return false
                        val myDomain = com.mini.drivelog.data.Prefs.domain
                        val teslaRedirect = myDomain.isNotBlank() &&
                            uri.host.equals(myDomain, ignoreCase = true) &&
                            uri.path == "/auth/callback.html" &&
                            (uri.getQueryParameter("code") != null ||
                                uri.getQueryParameter("error") != null)
                        if ((uri.scheme == "drivelog" && uri.host == "auth-callback") || teslaRedirect) {
                            AuthCallbackBus.deliver(
                                code = uri.getQueryParameter("code"),
                                state = uri.getQueryParameter("state"),
                                error = uri.getQueryParameter("error")
                            )
                            onClose()
                            return true
                        }
                        // 비밀번호 폼이 있는 GitHub 로그인 페이지는 보여주지 않는다.
                        // 가입 페이지의 큰 Google 버튼이 기존 구글 계정 로그인도 겸하므로
                        // 로그인 페이지로 가려는 이동은 가입 페이지로 돌린다.
                        // (비밀번호 재설정 흐름은 githubGoogleLogin이 꺼져 있어 영향 없음)
                        if (githubGoogleLogin && uri.host == "github.com" &&
                            uri.path == "/login"
                        ) {
                            view?.loadUrl("https://github.com/signup")
                            return true
                        }
                        return false
                    }

                    override fun onPageStarted(view: WebView?, pageUrl: String?, favicon: Bitmap?) {
                        loading = true
                        if (pageUrl != null) currentUrl = pageUrl
                        // 서버 리다이렉트로 로그인 페이지에 도착한 경우도 가입 페이지로 돌린다
                        if (githubGoogleLogin && pageUrl != null &&
                            Uri.parse(pageUrl).let { it.host == "github.com" && it.path == "/login" }
                        ) {
                            view?.loadUrl("https://github.com/signup")
                        }
                    }

                    override fun onPageFinished(view: WebView?, pageUrl: String?) {
                        loading = false
                        if (pageUrl != null) currentUrl = pageUrl
                        if (autofillJs != null && pageUrl != null &&
                            (autofillHostContains == null || pageUrl.contains(autofillHostContains)) &&
                            !Uri.parse(pageUrl).path.orEmpty().startsWith("/dashboard")
                        ) {
                            view?.evaluateJavascript(autofillJs, null)
                        }
                        // 페이지가 바뀔 때마다 GitHub 로그인 이름 확인
                        detectGithubUsername(view)
                    }
                }
                loadUrl(url)
            }
        }
        DisposableEffect(Unit) {
            onDispose { webView.destroy() }
        }

        // ---- 네이티브 터치 주입 ----
        // 실기기에서 JS 합성 클릭(MouseEvent + .click())이 GitHub React에
        // 먹히지 않아 버튼이 강조만 되고 눌리지 않았다. 그래서 JS는 대상
        // 버튼의 위치(rect + 뷰포트 크기)만 알려주고, 실제 누름은 Kotlin이
        // 진짜 MotionEvent(ACTION_DOWN/UP)로 주입한다.
        // 좌표 변환: CSS px -> WebView px 비율은
        //   scaleX = webView.width / window.innerWidth
        //   scaleY = webView.height / window.innerHeight
        // 이다. useWideViewPort/loadWithOverviewMode에서도 innerWidth가
        // 레이아웃 뷰포트(CSS px)라 이 비율이 그대로 맞는다.
        val touchScope = rememberCoroutineScope()
        val lastTouchAt = remember { mutableMapOf<String, Long>() }

        // JS 로케이터 결과(JSON 문자열)를 파싱한다.
        // evaluateJavascript 결과는 JSON으로 한 번 감싸져 오므로 풀어준다.
        fun parseTouchTarget(result: String?): JSONObject? {
            val raw = result?.trim().orEmpty()
            if (raw.isEmpty() || raw == "null") return null
            return runCatching {
                val inner = org.json.JSONTokener(raw).nextValue()
                when (inner) {
                    is String -> JSONObject(inner)
                    is JSONObject -> inner
                    else -> null
                }
            }.getOrNull()
        }

        // 대상 버튼 중심에 진짜 터치를 주입한다. 같은 대상은 3초 간격으로만
        // 다시 누른다(폴링이 1초 주기라 과하게 누르지 않기 위함).
        // 터치 뒤에는 JS .click()을 백업으로 한 번 더 보낸다. 단, 브랜치
        // 버튼처럼 다시 누르면 닫히는 토글은 backupClick=false로 막는다.
        fun dispatchTouch(key: String, target: JSONObject?, backupClick: Boolean = true) {
            if (target == null) return
            val iw = target.optDouble("iw", 0.0)
            val ih = target.optDouble("ih", 0.0)
            val w = target.optDouble("width", 0.0)
            val h = target.optDouble("height", 0.0)
            if (iw <= 0 || ih <= 0 || w <= 0 || h <= 0) return
            if (webView.width <= 0 || webView.height <= 0) return
            val now = SystemClock.uptimeMillis()
            if (now - (lastTouchAt[key] ?: 0L) < 3000L) return
            lastTouchAt[key] = now
            val scaleX = webView.width / iw
            val scaleY = webView.height / ih
            val x = ((target.optDouble("left") + w / 2) * scaleX)
                .toFloat().coerceIn(1f, webView.width - 1f)
            val y = ((target.optDouble("top") + h / 2) * scaleY)
                .toFloat().coerceIn(1f, webView.height - 1f)
            val downTime = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
            webView.dispatchTouchEvent(down)
            down.recycle()
            touchScope.launch {
                delay(90)
                val up = MotionEvent.obtain(
                    downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0
                )
                webView.dispatchTouchEvent(up)
                up.recycle()
                if (backupClick) {
                    delay(300)
                    webView.evaluateJavascript(
                        "(function(){var el=window.__dlTouchTarget;" +
                            "if(el&&document.contains(el))el.click();})()",
                        null
                    )
                }
            }
        }
        // 로그인 후 대시보드로 이동하는 등 페이지 로드 완료를 놓쳐도
        // 1.5초마다 다시 확인해서 이름을 찾아낸다.
        if (onGithubUsername != null) {
            LaunchedEffect(Unit) {
                while (!usernameFound) {
                    delay(1500)
                    detectGithubUsername(webView)
                }
            }
        }
        // GitHub 가입 페이지에서 Google 버튼을 찾아 자동으로 눌러준다.
        // 버튼은 비밀번호 폼 아래에 있어 모바일 화면 밖에 있는 경우가 많다.
        if (githubGoogleLogin) {
            LaunchedEffect(Unit) {
                var notFoundCount = 0
                var emailFilled = false
                while (!usernameFound) {
                    delay(1200)
                    val page = currentUrl
                    // 구글 로그인 페이지: 고른 계정 이메일을 자동으로 채우고 다음을 누른다.
                    // 사용자는 비밀번호/패스키만 입력하면 된다 (본인 인증).
                    if (page.contains("accounts.google.com")) {
                        if (googleEmail.isNotEmpty() && !emailFilled) {
                            webView.evaluateJavascript(googleEmailFillJs(googleEmail)) { result ->
                                when (result?.trim()?.trim('"').orEmpty()) {
                                    "filled" -> {
                                        emailFilled = true
                                        guideText = "비밀번호만 입력하세요"
                                    }
                                    "chooser" -> guideText = "구글 계정만 골라주세요"
                                }
                            }
                        } else if (!emailFilled) {
                            guideText = "구글 계정만 골라주세요"
                        }
                        continue
                    }
                    val isGithubAuthPage = page.contains("github.com/login") ||
                        page.contains("github.com/signup")
                    if (!isGithubAuthPage) continue
                    webView.evaluateJavascript(GITHUB_GOOGLE_LOGIN_JS) { result ->
                        val target = parseTouchTarget(result)
                        when (target?.optString("status").orEmpty()) {
                            "found" -> {
                                notFoundCount = 0
                                guideText = "구글 계정만 골라주세요"
                                dispatchTouch("google", target)
                            }
                            "notfound" -> {
                                notFoundCount++
                                // 몇 번 찾아도 없으면 직접 누르라고 안내한다
                                if (notFoundCount >= 4) {
                                    guideText = "Google 버튼을 눌러주세요"
                                }
                            }
                        }
                    }
                }
            }
        }

        // GitHub 파일 올리기: Commit changes(다이얼로그 확인까지) 자동 클릭.
        // 커밋이 끝나 편집 페이지를 벗어나면 자동으로 닫고 다음 단계로.
        if (githubAutoCommit) {
            LaunchedEffect(Unit) {
                var commitClicked = false
                var contentSet = githubEditorContent == null
                var editorSinceMs: Long? = null
                var manualCommitGuideShown = false
                while (!autoDoneFired) {
                    delay(1000)
                    val page = currentUrl
                    val isEditor = page.contains("github.com/") &&
                        (page.contains("/new/") || page.contains("/edit/"))
                    if (isEditor) {
                        // 내용이 교체된 뒤부터 시간을 잰다. 교체 전에 커밋 버튼을
                        // 누르라고 안내하면 옛 내용이 올라갈 수 있기 때문이다.
                        if (contentSet) {
                            val since = editorSinceMs ?: System.currentTimeMillis().also {
                                editorSinceMs = it
                            }
                            if (!manualCommitGuideShown &&
                                System.currentTimeMillis() - since >= 10_000L
                            ) {
                                manualCommitGuideShown = true
                                guideText = "초록색 Commit changes 버튼을 직접 눌러주세요"
                            }
                        }
                        // 기존 파일 내용을 바꿔야 하면 결합 시퀀스를 주입한다:
                        // 편집기 내용 교체 → Commit changes... 클릭 →
                        // 확인 모달의 Commit changes 클릭까지 페이지 안에서 이어서 한다.
                        // 페이지 로드당 한 번만 돌고(JS 플래그), 내용이 안 들어가면
                        // 플래그가 풀려 다음 폴링에서 다시 시도한다.
                        // 기존 로케이터+터치 경로는 내용이 들어간 뒤 보완으로 계속 돈다.
                        if (!contentSet && githubEditorContent != null) {
                            webView.evaluateJavascript(
                                githubEditorCommitJs(githubEditorContent)
                            ) { result ->
                                val status = result?.trim()?.trim('"').orEmpty()
                                if (status == "submitted" || status == "already") {
                                    contentSet = true
                                    commitClicked = true
                                    if (!manualCommitGuideShown) {
                                        guideText = "자동으로 올리고 있어요…"
                                    }
                                }
                            }
                        } else {
                            webView.evaluateJavascript(GITHUB_COMMIT_JS) { result ->
                                val target = parseTouchTarget(result)
                                val status = target?.optString("status").orEmpty()
                                if (status == "clicked" || status == "dialog") {
                                    commitClicked = true
                                    if (!manualCommitGuideShown) {
                                        guideText = "자동으로 올리고 있어요…"
                                    }
                                    // JS 클릭이 안 먹혀서 진짜 터치를 주입한다
                                    dispatchTouch("commit-$status", target)
                                }
                            }
                        }
                    } else {
                        editorSinceMs = null
                        if (commitClicked && page.contains("github.com/")) {
                            // 커밋 완료 후 파일/저장소 페이지로 이동한 상태
                            delay(800)
                            fireAutoDone()
                        }
                    }
                }
            }
        }
        // GitHub 저장소 만들기: 이름이 미리 채워진 경우에만 Create repository 자동 클릭.
        // 이미 있는 저장소면 완료로 보고 넘어간다.
        if (githubAutoCreateRepo != null) {
            LaunchedEffect(Unit) {
                while (!autoDoneFired) {
                    delay(1000)
                    val page = currentUrl
                    val path = runCatching { Uri.parse(page).path.orEmpty() }.getOrDefault("")
                    val segments = path.trim('/').split('/').filter { it.isNotEmpty() }
                    if (segments.size >= 2 && segments[1] == githubAutoCreateRepo) {
                        // 저장소 페이지에 도착 = 만들기 완료
                        delay(800)
                        fireAutoDone()
                    } else if (page.contains("github.com/new")) {
                        webView.evaluateJavascript(githubCreateRepoJs(githubAutoCreateRepo)) { result ->
                            val target = parseTouchTarget(result)
                            when (target?.optString("status").orEmpty()) {
                                "exists" -> fireAutoDone()
                                "clicked" -> {
                                    guideText = "자동으로 만들고 있어요…"
                                    dispatchTouch("create-repo", target)
                                }
                            }
                        }
                    }
                }
            }
        }
        // GitHub Pages 켜기: 브랜치 버튼/옵션/Save를 찾아 진짜 터치로 누른다.
        // 이미 켜져 있으면(done) 두 번 연속 확인한 뒤 자동으로 닫는다.
        if (githubPagesAuto) {
            LaunchedEffect(Unit) {
                var doneCount = 0
                while (!autoDoneFired) {
                    delay(1200)
                    if (!currentUrl.contains("settings/pages")) continue
                    webView.evaluateJavascript(GITHUB_PAGES_TARGET_JS) { result ->
                        val target = parseTouchTarget(result)
                        when (target?.optString("status").orEmpty()) {
                            "done" -> {
                                guideText = "다 켰어요…"
                                // Save 직후 새로고침될 수 있어 두 번 확인하고 닫는다
                                if (++doneCount >= 2) fireAutoDone()
                            }
                            "branch" -> {
                                doneCount = 0
                                guideText = "자동으로 켜고 있어요…"
                                // 브랜치 버튼은 토글이라 JS 백업 클릭을 보내면
                                // 열린 목록이 다시 닫힌다. 터치만 보낸다.
                                dispatchTouch("pages-branch", target, backupClick = false)
                            }
                            "option", "save" -> {
                                doneCount = 0
                                guideText = "자동으로 켜고 있어요…"
                                dispatchTouch(
                                    "pages-" + target?.optString("status"),
                                    target
                                )
                            }
                            else -> doneCount = 0
                        }
                    }
                }
            }
        }
        // 테슬라 개발자 등록: 서식 자동완성이 끝난 뒤 제출 버튼 자동 클릭.
        // 필수 칸이 비어 있으면 누르지 않고 안내만 바꾼다.
        // 로그인 화면에서는 누르지 않는다 (본인 인증).
        if (teslaAutoSubmit) {
            LaunchedEffect(Unit) {
                var autofillDone = autofillJs == null
                var cycles = 0
                var formSeenCycles = 0
                while (!autoDoneFired) {
                    delay(1500)
                    cycles++
                    if (!currentUrl.contains("developer.tesla.com") &&
                        !currentUrl.contains("auth.tesla.com")
                    ) continue
                    // 로그인 화면: 로그인 안내만. 서식 안내/복사 안내는 아직 보여주지 않는다.
                    if (currentUrl.contains("auth.tesla.com")) {
                        guideText = "테슬라 계정으로 로그인해 주세요"
                        formSeenCycles = 0
                        continue
                    }
                    // 소개 화면(로그인 전 첫 화면)에 머물면 등록 화면으로 바로 보낸다
                    val path = Uri.parse(currentUrl).path.orEmpty().trimEnd('/')
                    if (path.isEmpty() || path.matches(Regex("/[a-z]{2}_[A-Z]{2}"))) {
                        guideText = "내 앱 목록을 열고 있어요…"
                        webView.loadUrl("https://developer.tesla.com/dashboard")
                        delay(2500)
                        continue
                    }
                    // 앱 목록/앱 정보 화면에서는 아무것도 채우거나 누르지 않는다
                    // (다른 앱 설정을 바꾸거나 새 앱을 또 만들지 않게). 이동은 아래 탐색 루프가 한다.
                    if (path.startsWith("/dashboard")) {
                        formSeenCycles = 0
                        continue
                    }
                    // 서식이 실제로 보일 때만 자동완성 실패 여부를 센다
                    webView.evaluateJavascript(
                        "(function(){return document.querySelectorAll('input:not([type=hidden]):not([type=password]), textarea').length})()"
                    ) { n -> if ((n?.trim()?.toIntOrNull() ?: 0) >= 2) formSeenCycles++ else formSeenCycles = 0 }
                    // 자동완성은 페이지 로드 때 한 번만 주입하면 SPA 폼이
                    // 늦게 그려지는 경우를 놓친다. 채워질 때까지 같은 주기로
                    // 계속 다시 주입한다 (로그인 후 폼이 나타나는 경우 포함).
                    if (autofillJs != null &&
                        currentUrl.contains(autofillHostContains ?: "developer.tesla.com")
                    ) {
                        webView.evaluateJavascript(autofillJs) { result ->
                            val status = result?.trim()?.trim('"').orEmpty()
                            if (status == "filled") {
                                formSeenCycles = 0
                            } else if (formSeenCycles >= 14) {
                                // 약 20초 넘게 안 채워지면 복사 폴백을 안내한다.
                                // 그래도 자동완성 재시도는 계속한다.
                                guideText = "빈 칸만 직접 적고 '다음'을 눌러주세요"
                            }
                        }
                    }
                    if (false) webView.evaluateJavascript(TESLA_SUBMIT_JS) { result ->
                        val status = result?.trim()?.trim('"').orEmpty()
                        guideText = when (status) {
                            "login" -> "테슬라 계정으로 로그인해 주세요"
                            "empty" -> "빈 칸만 적어주세요"
                            "submitted" -> "다음 화면으로 넘어가요…"
                            else -> guideText
                        }
                    }
                }
            }
        }
        // 테슬라 화면마다 "지금 할 일"을 알려준다 (어르신용 큰 안내)
        if (teslaGuide) {
            LaunchedEffect(Unit) {
                while (true) {
                    delay(1200)
                    webView.evaluateJavascript(TESLA_GUIDE_JS) { result ->
                        val status = result?.trim()?.trim('"').orEmpty()
                        val kind = status.substringBefore(':')
                        val n = status.substringAfter(':', "").toIntOrNull() ?: 0
                        val (text, handsOn) = when (kind) {
                            "email" -> "테슬라 계정 이메일을 적고\n'다음' 버튼을 누르세요" to true
                            "password" -> "비밀번호를 적고\n'로그인' 버튼을 누르세요" to true
                            "mfa" -> "인증 앱(또는 문자)에 나온\n숫자 6자리를 적어주세요" to true
                            "captcha" -> "'로봇이 아닙니다' 칸을\n눌러주세요" to true
                            "consent-check" -> "노란 네모 칸 ${n}개를 눌러 체크하고\n아래 '허용(Allow)'을 누르세요" to true
                            "consent-allow" -> "노랗게 표시된\n'허용(Allow)' 버튼을 누르세요" to true
                            "form-empty" -> "노란 칸 ${n}개만 직접 적어주세요\n다 적으면 맨 아래 '다음'을 누르세요" to true
                            "form-full" -> "다 채워졌어요.\n맨 아래 노란 테두리 '다음'(또는 '제출')을 누르세요" to true
                            "billing" -> "카드 정보는 직접 넣어주세요\n매달 10달러까지는 무료예요" to true
                            "loading" -> "잠시만 기다려 주세요…" to false
                            else -> "" to false
                        }
                        if (!(kind == "other" && (teslaAppName != null || currentUrl.contains("/dashboard")))) {
                            bigText = text
                            bigHandsOn = handsOn
                        }
                    }
                }
            }
        }
        // 테슬라 "내 앱" 화면: 화면마다 어디를 누를지 크게 안내 + 안전한 이동은 앱이 대신.
        // 목록에 내 앱이 없을 때(처음 사용자)만 새로 만드는 화면으로 보낸다.
        if (teslaAppName != null) {
            LaunchedEffect(Unit) {
                var noneCount = 0
                var requestOpened = false
                var dashKind = ""
                var lastClipKind = ""
                var dashSince = 0L
                val dashJs = teslaDashJs(teslaAppName, com.mini.drivelog.data.Prefs.domain)
                while (!autoDoneFired) {
                    delay(1200)
                    if (!currentUrl.contains("developer.tesla.com")) continue
                    webView.evaluateJavascript(dashJs) { result ->
                        val obj = parseTouchTarget(result)
                        val kind = obj?.optString("kind").orEmpty()
                        if (kind != "none") noneCount = 0
                        // 붙여넣을 주소를 그 단계에 맞게 미리 복사해 둔다 (단계가 바뀔 때만)
                        if (kind != lastClipKind && (kind == "edit-origin-paste" || kind == "edit-redirect-paste")) {
                            val dom = com.mini.drivelog.data.Prefs.domain
                            val value = if (kind == "edit-origin-paste") "https://$dom" else "https://$dom/auth/callback.html"
                            val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                                as android.content.ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("주소", value))
                        }
                        lastClipKind = kind
                        // 앱은 누르지 않는다. 어디를 누를지 노란 테두리 + 큰 글씨로만 알려준다.
                        val (text, handsOn) = when (kind) {
                            "dash-list" -> "① '$teslaAppName' 상자 안의\n노란 테두리 '세부내역 확인'을 누르세요" to true
                            "dash-tab" -> "② 화면 위쪽의 노란 테두리\n'자격 증명 및 API'를 누르세요" to true
                            "dash-fix" -> "③ '고객 세부 정보' 오른쪽의\n노란 테두리 '수정하기'를 누르세요" to true
                            "dash-grant" -> "④ 노란 테두리 'authorization-code'\n네모 칸을 눌러 체크하세요" to true
                            "dash-edit" -> "주소 칸이 안 보여요.\n화면을 위아래로 움직여 '허용되는 출처' 칸을 찾아주세요" to true
                            "dash-save" -> "⑤ 주소는 앱이 넣어뒀어요.\n노란 테두리 '저장'을 누르세요\n(칸 옆에 '추가'가 있으면 그것부터)" to true
                            "dash-eye" -> "⑥ 점(•••) 오른쪽의\n노란 테두리 눈 모양을 누르세요" to true
                            "dash-ready" -> "끝났어요! 아무것도 누르지 마세요.\n앱이 코드를 읽고 넘어가요…" to false
                            "edit-origin-paste" -> "① '허용되는 출처 URL' 노란 칸을 한 번 누르고,\n다시 꾹 눌러 '붙여넣기'를 누르세요 ('+'는 누르지 마세요)" to true
                            "edit-origin-remove", "edit-redirect-remove", "edit-return-remove" ->
                                "늘어난 빈 칸을 지워야 해요.\n그 칸 오른쪽의 노란 테두리 '×'를 누르세요\n('+'는 누르지 마세요)" to true
                            "edit-redirect-paste" -> "② '허용되는 리디렉션 URI' 노란 칸을 한 번 누르고,\n다시 꾹 눌러 '붙여넣기'를 누르세요 ('+'는 누르지 마세요)" to true
                            "edit-submit" -> "③ 맨 아래 노란 테두리\n'${obj?.optString("label").orEmpty()}' 버튼을 누르세요" to true
                            "edit-wait" -> "잠시만요… 화면을 읽고 있어요" to false
                            "none" -> {
                                if (++noneCount >= 3 && teslaAutoSubmit && !requestOpened) {
                                    requestOpened = true
                                    webView.loadUrl("https://developer.tesla.com/request")
                                }
                                (if (teslaAutoSubmit) "새 앱을 만드는 화면을 열고 있어요…"
                                else "아직 앱이 없어요. 앱으로 돌아가\n'테슬라에 등록하기'부터 해주세요") to !teslaAutoSubmit
                            }
                            "error" -> {
                                guideText = "화면 읽기 오류: " + obj?.optString("msg").orEmpty()
                                "화면을 읽지 못했어요.\n아래 '📋 화면 정보 복사'를 눌러 보내주세요" to true
                            }
                            else -> null to false
                        }
                        if (text != null) {
                            bigText = text
                            bigHandsOn = handsOn
                            guideText = "노란 글씨대로 하나씩 눌러주세요"
                        }
                    }
                }
            }
        }
        // 페이지에서 값 읽어오기 (테슬라 코드 자동 찾기 등)
        if (pollJs != null && onPollResult != null) {
            LaunchedEffect(Unit) {
                while (true) {
                    delay(1500)
                    webView.evaluateJavascript(pollJs) { result ->
                        val raw = result?.trim().orEmpty()
                        if (raw.isNotEmpty() && raw != "null") onPollResult(raw)
                    }
                }
            }
        }
        if (teslaGuide) {
            TextButton(
                onClick = {
                    webView.evaluateJavascript(PAGE_OUTLINE_JS) { raw ->
                        val outline = runCatching {
                            org.json.JSONTokener(raw).nextValue() as? String
                        }.getOrNull().orEmpty()
                        val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                            as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("화면 정보", outline))
                        android.widget.Toast.makeText(context, "복사했어요. 대화창에 붙여넣어 보내주세요", android.widget.Toast.LENGTH_LONG).show()
                    }
                },
                modifier = Modifier.fillMaxWidth().height(40.dp)
            ) { Text("📋 막히면: 화면 정보 복사 (붙여넣어 보내주세요)", fontSize = 15.sp) }
        }
        AndroidView(factory = { webView }, modifier = Modifier.fillMaxSize())
        Spacer(Modifier.size(0.dp))
    }
}

/** GitHub이 로그인 상태 페이지에 넣는 meta 태그에서 사용자명을 읽는다. */
private const val GITHUB_USERNAME_JS =
    "(function(){var m=document.querySelector('meta[name=\"user-login\"]');" +
        "return m?m.content:'';})()"

private val GITHUB_USERNAME_REGEX =
    Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?$")

/**
 * github.com/signup에서 Google 로그인 버튼을 찾아
 * 화면 가운데로 스크롤하고 굵게 강조한 뒤 위치를 알려준다.
 * 구글 계정으로 만든 계정은 비밀번호 로그인이 안 되고,
 * Google 버튼은 폼 아래쪽이라 모바일에서는 화면 밖에 숨어 있다.
 * 반환값: JSON {status:"found",left,top,width,height,iw,ih} / {status:"notfound"}
 * 누름은 Kotlin이 rect 중심에 진짜 터치(MotionEvent)를 주입한다.
 */
private const val GITHUB_GOOGLE_LOGIN_JS = """
(function() {

  function targetOf(el, status, color) {
    el.scrollIntoView({block: 'center'});
    el.style.outline = '5px solid ' + (color || '#2EA043');
    el.style.outlineOffset = '3px';
    el.style.borderRadius = '10px';
    window.__dlTouchTarget = el;
    var r = el.getBoundingClientRect();
    return JSON.stringify({
      status: status, left: r.left, top: r.top,
      width: r.width, height: r.height,
      iw: window.innerWidth, ih: window.innerHeight
    });
  }
  function plain(status) { return JSON.stringify({status: status}); }

  var els = document.querySelectorAll('a, button, [role="button"], input[type="submit"], input[type="button"]');
  for (var i = 0; i < els.length; i++) {
    var el = els[i];
    var t = ((el.innerText || '') + ' ' + (el.getAttribute('aria-label') || '') +
             ' ' + (el.value || '') + ' ' + (el.title || '')).toLowerCase();
    if (t.indexOf('google') < 0) continue;
    var r = el.getBoundingClientRect();
    if (r.width === 0 && r.height === 0) continue;
    // 누르는 건 Kotlin이 진짜 터치로 한다. 여기서는 위치만 알려준다.
    return targetOf(el, 'found', '#4285F4');
  }
  return plain('notfound');
})();
"""

/**
 * developer.tesla.com 앱 등록 폼 자동완성 JS (best-effort).
 * label/placeholder/name/aria-label 텍스트 매칭으로 필드를 찾아 값을 채우고,
 * 스코프 체크박스는 라벨 텍스트로 찾아 체크한다.
 * 폼 구조가 바뀌면 실패할 수 있으며, 그 경우 위저드의 복사 버튼이 폴백이다.
 * 비밀번호 필드는 절대 건드리지 않는다.
 */
fun teslaDevAutofillJs(domain: String): String {
    // 앱 이름은 영문/숫자만 받는다("올바른 앱 이름을 입력하세요"). 이름이 이미 있으면
    // 거절되므로 GitHub 이름을 붙여 사람마다 다르게 만든다.
    val suffix = domain.substringBefore('.').replace(Regex("[^A-Za-z0-9]"), "").take(20)
    val appName = JSONObject.quote(if (suffix.isEmpty()) "DriveLog Personal" else "DriveLog $suffix")
    val description = JSONObject.quote("Personal trip and charging log for my own Tesla, stored only on my phone.")
    val purpose = JSONObject.quote(
        "Personal, non-commercial use. I read my own vehicle's location, speed, odometer and " +
            "battery level to keep a private driving and charging log on my own phone. " +
            "No data is shared with anyone else."
    )
    val origin = JSONObject.quote("https://$domain")
    val redirect = JSONObject.quote("https://$domain/auth/callback.html")
    return """
    (function() {
      function visible(el) {
        var r = el.getBoundingClientRect();
        return r.width > 0 && r.height > 0;
      }
      // 칸 위에 따로 적힌 글자(라벨이 for로 연결 안 된 경우)까지 읽는다
      function nearText(el) {
        var n = el;
        for (var d = 0; d < 4 && n; d++) {
          var sib = n.previousElementSibling;
          while (sib) {
            var t = (sib.innerText || '').trim();
            if (t) return t;
            sib = sib.previousElementSibling;
          }
          n = n.parentElement;
        }
        return '';
      }
      function labelText(el) {
        var t = '';
        if (el.id) {
          var lab = document.querySelector('label[for="' + el.id + '"]');
          if (lab) t += lab.innerText + ' ';
        }
        var p = el.closest('label');
        if (p) t += p.innerText + ' ';
        t += (el.placeholder || '') + ' ' + (el.name || '') + ' ' +
             (el.getAttribute('aria-label') || '') + ' ' + (el.id || '') + ' ' + nearText(el);
        return t.toLowerCase();
      }
      function setValue(el, value) {
        if (!el || el.value === value) return false;
        var proto = el.tagName === 'TEXTAREA'
          ? window.HTMLTextAreaElement.prototype
          : window.HTMLInputElement.prototype;
        var setter = Object.getOwnPropertyDescriptor(proto, 'value').set;
        setter.call(el, value);
        el.dispatchEvent(new Event('input', {bubbles: true}));
        el.dispatchEvent(new Event('change', {bubbles: true}));
        el.dispatchEvent(new Event('blur', {bubbles: true}));
        return true;
      }
      function textFields() {
        var all = document.querySelectorAll('input:not([type=password]):not([type=checkbox]):not([type=radio]):not([type=hidden]), textarea');
        var out = [];
        for (var i = 0; i < all.length; i++) if (visible(all[i])) out.push(all[i]);
        return out;
      }
      var used = [];
      // 칸마다 한 번만 쓴다. 앞 규칙이 차지한 칸은 다음 규칙이 건너뛴다.
      function fill(keywords, value, onlyEmpty) {
        var fields = textFields();
        for (var i = 0; i < fields.length; i++) {
          if (used.indexOf(fields[i]) >= 0) continue;
          if (onlyEmpty && fields[i].value) continue;
          var t = labelText(fields[i]);
          for (var k = 0; k < keywords.length; k++) {
            if (t.indexOf(keywords[k]) >= 0) {
              used.push(fields[i]);
              setValue(fields[i], value);
              return true;
            }
          }
        }
        return false;
      }
      function check(keywordSets) {
        var boxes = document.querySelectorAll('input[type=checkbox]');
        for (var i = 0; i < boxes.length; i++) {
          var t = labelText(boxes[i]).replace(/[\s_-]/g, '');
          for (var k = 0; k < keywordSets.length; k++) {
            var ok = keywordSets[k].every(function(w) { return t.indexOf(w) >= 0; });
            if (ok) {
              if (!boxes[i].checked) boxes[i].click();
              break;
            }
          }
        }
      }
      function pickCountry() {
        var selects = document.querySelectorAll('select');
        for (var i = 0; i < selects.length; i++) {
          var t = labelText(selects[i]);
          if (t.indexOf('country') < 0 && t.indexOf('국가') < 0) continue;
          var opts = selects[i].options;
          for (var j = 0; j < opts.length; j++) {
            var ot = (opts[j].text + ' ' + opts[j].value).toLowerCase();
            if (ot.indexOf('korea') >= 0 || ot.indexOf('한국') >= 0 || ot === 'kr') {
              if (selects[i].value !== opts[j].value) {
                selects[i].value = opts[j].value;
                selects[i].dispatchEvent(new Event('change', {bubbles: true}));
              }
              return;
            }
          }
        }
      }
      function run() {
        used = [];
        // 1페이지: 애플리케이션 세부 정보
        fill(['purpose', 'usage', '사용 목적', '목적'], $purpose);
        fill(['app name', 'application name', '앱 이름', '애플리케이션 이름'], $appName);
        fill(['description', '설명'], $description);
        // 3페이지: API 및 범위 (OAuth 설정)
        fill(['allowed origin', 'origin', '출처', '오리진'], $origin);
        fill(['redirect', '리디렉션', '리다이렉트', '리디렉트'], $redirect);
        // 2페이지: 고객 세부 정보 (빈 칸만)
        fill(['company', 'organization', 'business name', '회사', '기업', '조직'], 'DriveLog', true);
        fill(['website', 'homepage', 'domain', '웹사이트', '홈페이지'], $origin, true);
        pickCountry();
        // OAuth 방식: 인증 코드 + 머신 간
        // 라디오(둘 중 하나)는 '인증 코드' 쪽만, 그리고 한 번만 고른다.
        // 예전에는 두 라디오 글자를 모두 맞는다고 보고 둘 다 계속 눌러서,
        // 오른쪽 '사물 통신만'이 마지막에 눌려 사용자가 왼쪽을 못 고르게 막았다 (12/21 영상).
        if (!window.__dlGrantPicked) {
          var radios = document.querySelectorAll('input[type=radio]');
          for (var r = 0; r < radios.length; r++) {
            var own = ((radios[r].closest('label') || radios[r].parentElement || {}).innerText || '').replace(/[\s_-]/g, '').toLowerCase();
            if (own.indexOf('인증코드') >= 0 || own.indexOf('authorizationcode') >= 0) {
              if (!radios[r].checked) radios[r].click();
              window.__dlGrantPicked = true;
              break;
            }
          }
        }
        // 체크박스(여러 개 고를 수 있는 경우)
        Array.prototype.forEach.call(document.querySelectorAll('input[type=checkbox]'), function(b) {
          var t = labelText(b).replace(/[\s_-]/g, '');
          if (/machine|머신|기기간|m2m|authorizationcode|인증코드/i.test(t) && !b.checked && !b.__dlDone) { b.click(); b.__dlDone = true; }
        });
        // 범위
        check([['vehicledevicedata'], ['vehicleinformation'], ['차량정보'],
               ['vehiclelocation'], ['차량위치'],
               ['offlineaccess'], ['openid'], ['프로필']]);
        // 보이는 텍스트 칸이 모두 찼으면 이 페이지는 끝
        var fields = textFields();
        for (var i = 0; i < fields.length; i++) {
          if (!fields[i].value || !fields[i].value.trim()) return false;
        }
        return fields.length > 0;
      }
      return run() ? 'filled' : 'waiting';
    })();
    """.trimIndent()
}

/**
 * GitHub Pages 설정 페이지에서 다음에 눌러야 할 버튼의 위치를 알려준다.
 * 실제 구조(2026-12-17 로그인 브라우저로 확인):
 * - 이미 켜져 있으면 "Your site is live at" + 링크가 보인다 → done.
 * - 브랜치 선택기는 <select>가 아니라 button "main"/"None" (haspopup=dialog)이고,
 *   옆에 button "/ (root)"와 button "Save"(변경 없으면 disabled)가 있다.
 * - Custom domain 영역에도 "Save" 버튼이 또 있어서, 텍스트만으로 찾으면
 *   엉뚱한 Save를 누를 수 있다. 브랜치 버튼 뒤, "Custom domain" 글자 앞에
 *   있는 Save만 고른다.
 * - 브랜치 버튼이 "None"이면 branch, 목록이 열려 있으면 option(main),
 *   main인데 Save가 활성화돼 있으면 save를 알려준다.
 * 누름은 Kotlin이 진짜 터치로 한다(JS 합성 클릭이 실기기에서 안 먹혔다).
 * 반환값: JSON {status:"done"|"branch"|"option"|"save"|"waiting", rect...}
 */
private const val GITHUB_PAGES_TARGET_JS = """
(function() {

  function targetOf(el, status, color) {
    el.scrollIntoView({block: 'center'});
    el.style.outline = '5px solid ' + (color || '#2EA043');
    el.style.outlineOffset = '3px';
    el.style.borderRadius = '10px';
    window.__dlTouchTarget = el;
    var r = el.getBoundingClientRect();
    return JSON.stringify({
      status: status, left: r.left, top: r.top,
      width: r.width, height: r.height,
      iw: window.innerWidth, ih: window.innerHeight
    });
  }
  function plain(status) { return JSON.stringify({status: status}); }

  function visible(el) {
    if (!el) return false;
    var r = el.getBoundingClientRect();
    return r.width > 0 && r.height > 0;
  }
  var text = document.body ? document.body.innerText : '';
  if (text.indexOf('Your site is live') >= 0) return plain('done');
  // 브랜치 목록이 열려 있으면 옵션 main이 먼저다
  var items = document.querySelectorAll(
    '[role=option], [role=menuitem], [role=listbox] button, [role=dialog] button, [role=dialog] li');
  for (var k = 0; k < items.length; k++) {
    if ((items[k].innerText || '').trim() === 'main' && visible(items[k])) {
      return targetOf(items[k], 'option');
    }
  }
  function branchButton() {
    var btns = document.querySelectorAll('button');
    for (var i = 0; i < btns.length; i++) {
      var t = (btns[i].innerText || '').trim();
      if ((t === 'main' || t === 'None') && visible(btns[i])) return btns[i];
    }
    return null;
  }
  function customDomainEl() {
    var els = document.querySelectorAll('h2, h3, label, div, span, p');
    for (var i = 0; i < els.length; i++) {
      if ((els[i].innerText || '').indexOf('Custom domain') >= 0 &&
          els[i].children.length === 0) return els[i];
    }
    return null;
  }
  // Branch 영역의 Save만 고른다: 브랜치 버튼 뒤에 있고
  // "Custom domain" 글자보다 앞에 있는 Save.
  function branchSaveButton(branchBtn) {
    var cd = customDomainEl();
    var btns = document.querySelectorAll('button, input[type=submit]');
    for (var i = 0; i < btns.length; i++) {
      var t = (btns[i].innerText || btns[i].value || '').trim().toLowerCase();
      if (t !== 'save' || !visible(btns[i])) continue;
      if (branchBtn) {
        var rel = branchBtn.compareDocumentPosition(btns[i]);
        if (!(rel & Node.DOCUMENT_POSITION_FOLLOWING)) continue;
      }
      if (cd) {
        var relCd = btns[i].compareDocumentPosition(cd);
        if (!(relCd & Node.DOCUMENT_POSITION_FOLLOWING)) continue;
      }
      return btns[i];
    }
    return null;
  }
  var branchBtn = branchButton();
  if (!branchBtn) return plain('waiting');
  var bt = (branchBtn.innerText || '').trim();
  if (bt === 'main') {
    var save = branchSaveButton(branchBtn);
    if (!save || save.disabled) return plain('done');
    return targetOf(save, 'save');
  }
  return targetOf(branchBtn, 'branch');
})();
"""

/**
 * 테슬라 개발자 페이지에 표시된 두 코드(Client ID/Secret)를 읽어오는 JS.
 * 사용자가 복사-붙여넣기를 하지 않아도 앱이 직접 찾는다.
 * 결과는 JSON 문자열: {"id":"...","secret":"..."} (못 찾으면 빈 문자열)
 */
fun teslaCodesScrapeJs(appName: String? = null, domain: String? = null): String = """
(function() {
  var text = document.body ? document.body.innerText : '';
  // 다른 앱(예: 원래 쓰던 앱) 화면의 코드를 잘못 읽지 않게, 내 앱 이름이 보일 때만 읽는다
  var mustName = ${JSONObject.quote(appName ?: "")};
  if (mustName && text.toLowerCase().indexOf(mustName.toLowerCase()) < 0) return JSON.stringify({id: '', secret: ''});
  // 앱 설정에 내 주소가 들어간 뒤에만 넘어간다 (주소가 빠지면 다음 단계가 실패한다)
  var mustDomain = ${JSONObject.quote(domain ?: "")};
  if (mustDomain && text.toLowerCase().indexOf(mustDomain.toLowerCase()) < 0) return JSON.stringify({id: '', secret: ''});
  var inputs = document.querySelectorAll('input:not([type=password]), textarea');
  var values = [];
  for (var i = 0; i < inputs.length; i++) {
    if (inputs[i].value) values.push(inputs[i].value.trim());
  }
  var all = text + '\n' + values.join('\n');
  var uuidRe = /[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/;
  var id = '';
  var secret = '';
  // 라벨 뒤에 오는 값을 우선 찾는다
  function afterLabel(labelRe, tokenRe) {
    var m = all.match(labelRe);
    if (!m) return '';
    var rest = all.substring(m.index + m[0].length, m.index + m[0].length + 300);
    var t = rest.match(tokenRe);
    return t ? (t[1] || t[0]) : '';
  }
  id = afterLabel(/client\s*id/i, uuidRe);
  if (!id) { var um = all.match(uuidRe); if (um) id = um[0]; }
  // 테슬라 비밀 코드는 'ta-secret.'으로 시작한다. 주소(…github.io) 같은 글자를 잘못 읽지 않게
  // 그 모양을 먼저 찾고, 없으면 점·슬래시 없는 긴 글자만 받는다.
  // 비밀 코드에는 @ + / = 같은 기호도 들어간다 (실제 확인). 공백 전까지 전부 읽는다.
  var ts = all.match(/ta-secret\.[^\s'"<>]{10,}/);
  secret = ts ? ts[0] : afterLabel(/client\s*secret/i, /(?:^|[^A-Za-z0-9._\/-])([A-Za-z0-9_-]{24,})(?![A-Za-z0-9._\/-])/);
  if (secret === id || /github\.io|http/.test(secret)) secret = '';
  // 라벨로 못 찾으면 입력칸 값 중 코드처럼 생긴 것을 쓴다
  if (!secret) {
    for (var v = 0; v < values.length; v++) {
      var val = values[v];
      if (val !== id && /^[A-Za-z0-9._-]{24,}$/.test(val) && !uuidRe.test(val) &&
          val.indexOf('.github.io') < 0 && val.indexOf('http') !== 0) {
        secret = val; break;
      }
    }
  }
  return JSON.stringify({id: id, secret: secret});
})();
""".trimIndent()

/**
 * GitHub 파일 편집기 내용을 통째로 교체한다 (기존 파일 수정용).
 * 재설치로 키가 바뀌면 옛 공개키 파일을 새 내용으로 덮어야 하는데,
 * 새 파일 URL로는 기존 파일을 바꿀 수 없어 편집 페이지에서 내용을 교체한다.
 * GitHub 편집기는 CodeMirror(contenteditable .cm-content)라
 * 전체 선택 후 insertText로 넣는 방식이 동작한다. textarea 폴백 포함.
 * 반환값: "already"(이미 같은 내용) / "set"(교체함) / "notfound" / "failed"
 */
fun githubEditorSetJs(content: String): String {
  val quoted = JSONObject.quote(content)
  return """
  (function() {
    var content = $quoted;
    function norm(s) { return (s || '').replace(/\s+/g, ' ').trim(); }
    var cm = document.querySelector('.cm-content');
    if (cm) {
      if (norm(cm.innerText) === norm(content)) return 'already';
      cm.focus();
      document.execCommand('selectAll', false, null);
      var ok = document.execCommand('insertText', false, content);
      if (ok && norm(cm.innerText) === norm(content)) return 'set';
      return ok ? 'set' : 'failed';
    }
    var ta = document.querySelector('textarea');
    if (ta) {
      if (norm(ta.value) === norm(content)) return 'already';
      var setter = Object.getOwnPropertyDescriptor(
        window.HTMLTextAreaElement.prototype, 'value').set;
      setter.call(ta, content);
      ta.dispatchEvent(new Event('input', {bubbles: true}));
      ta.dispatchEvent(new Event('change', {bubbles: true}));
      return 'set';
    }
    return 'notfound';
  })();
  """.trimIndent()
}

/**
 * 기존 파일 교체 결합 시퀀스: 편집기 내용 교체부터 2단계 커밋까지
 * 페이지 안에서 이어서 실행한다.
 * 1) .cm-content[contenteditable=true] 포커스 → 전체 선택 → 새 내용 삽입
 *    (React 상태 동기화). 내용이 실제로 들어갔는지 확인한다.
 * 2) 500ms 뒤 "Commit changes"로 시작하는 버튼 클릭.
 * 3) 300ms 간격으로 최대 6초, [role=dialog] 안의 정확한 "Commit changes"
 *    확인 버튼을 찾아 클릭.
 * 페이지 로드당 한 번만 돈다(window 플래그). 편집기가 없거나 내용이
 * 안 들어가면 플래그를 풀어 다음 폴링에서 다시 시도한다.
 * 반환값: "submitted" / "already" / "editor-not-found" / "not-set" / "running"
 */
fun githubEditorCommitJs(content: String): String {
  val quoted = JSONObject.quote(content)
  return """
  (function() {
    var newContent = $quoted;
    function norm(s) { return (s || '').replace(/\s+/g, ' ').trim(); }
    if (window.__dlEditorSeqDone) return 'submitted';
    if (window.__dlEditorSeqRunning) return 'running';
    var editor = document.querySelector('.cm-content[contenteditable="true"]');
    if (!editor) return 'editor-not-found';
    if (norm(editor.innerText) === norm(newContent)) {
      // 이미 새 내용이면 교체 없이 커밋 단계로 바로 간다
    } else {
      editor.focus();
      document.execCommand('selectAll', false, null);
      document.execCommand('insertText', false, newContent);
      if (norm(editor.innerText) !== norm(newContent)) return 'not-set';
    }
    window.__dlEditorSeqRunning = true;
    setTimeout(function() {
      var buttons = Array.from(document.querySelectorAll('button'));
      var openBtn = buttons.find(function(b) {
        return b.innerText && b.innerText.trim().indexOf('Commit changes') === 0;
      });
      if (!openBtn || openBtn.disabled) {
        window.__dlEditorSeqRunning = false;
        return;
      }
      openBtn.click();
      var tries = 0;
      var timer = setInterval(function() {
        tries++;
        var dialog = document.querySelector('[role="dialog"]');
        if (dialog) {
          var confirmBtn = Array.from(dialog.querySelectorAll('button')).find(function(b) {
            return b.innerText && b.innerText.trim() === 'Commit changes';
          });
          if (confirmBtn && !confirmBtn.disabled) {
            confirmBtn.click();
            clearInterval(timer);
            window.__dlEditorSeqRunning = false;
            window.__dlEditorSeqDone = true;
            return;
          }
        }
        if (tries > 20) {
          clearInterval(timer);
          window.__dlEditorSeqRunning = false;
        }
      }, 300);
    }, 500);
    return 'submitted';
  })();
  """.trimIndent()
}

/**
 * GitHub 파일 편집 페이지에서 Commit changes 버튼의 위치를 알려준다.
 * 1) 커밋 다이얼로그가 떠 있으면 그 안의 확인 버튼("Commit changes")이 대상.
 * 2) 아니면 편집 화면의 버튼("Commit changes...")이 대상 (활성화된 경우만).
 * JS 합성 클릭(MouseEvent + .click())은 실기기에서 React에 먹히지 않아
 * 강조만 되고 눌리지 않았다. 누름은 Kotlin이 rect 중심에 진짜 터치
 * (MotionEvent DOWN/UP)를 주입하고, JS .click()은 백업으로만 쓴다.
 * 반환값: JSON {status:"dialog"|"clicked"|"disabled"|"notfound", rect...}
 */
private const val GITHUB_COMMIT_JS = """
(function() {

  function targetOf(el, status, color) {
    el.scrollIntoView({block: 'center'});
    el.style.outline = '5px solid ' + (color || '#2EA043');
    el.style.outlineOffset = '3px';
    el.style.borderRadius = '10px';
    window.__dlTouchTarget = el;
    var r = el.getBoundingClientRect();
    return JSON.stringify({
      status: status, left: r.left, top: r.top,
      width: r.width, height: r.height,
      iw: window.innerWidth, ih: window.innerHeight
    });
  }
  function plain(status) { return JSON.stringify({status: status}); }

  function visible(el) {
    var r = el.getBoundingClientRect();
    return r.width > 0 && r.height > 0;
  }
  function findCommit(root, exact) {
    var btns = root.querySelectorAll('button, input[type=submit]');
    for (var i = 0; i < btns.length; i++) {
      var t = (btns[i].innerText || btns[i].value || '').trim();
      // 실제 구조: 편집 화면 버튼은 "Commit changes..."(말줄임표),
      // 다이얼로그 확인 버튼은 "Commit changes"(말줄임표 없음).
      var match = exact ? (t === 'Commit changes')
                        : (t.indexOf('Commit changes') === 0);
      if (match && visible(btns[i])) return btns[i];
    }
    return null;
  }
  // 다이얼로그가 떠 있으면 그 안의 확인 버튼만 대상으로 한다.
  // 다이얼로그 뒤의 편집 화면 버튼을 잘못 누르지 않는다.
  var dlgs = document.querySelectorAll('[role=dialog], dialog');
  for (var d = 0; d < dlgs.length; d++) {
    if (!visible(dlgs[d])) continue;
    var db = findCommit(dlgs[d], true);
    if (db && !db.disabled) return targetOf(db, 'dialog');
    if (db) return plain('disabled');
  }
  var btn = findCommit(document, false);
  if (!btn) return plain('notfound');
  if (btn.disabled || btn.getAttribute('aria-disabled') === 'true') return plain('disabled');
  return targetOf(btn, 'clicked');
})();
"""

/**
 * GitHub 저장소 만들기 페이지에서 Create repository 버튼 위치를 알려준다.
 * 이름 칸이 기대한 이름(<사용자>.github.io)일 때만 대상으로 한다.
 * 누름은 Kotlin이 진짜 터치로 한다.
 * 반환값: JSON {status:"clicked"|"exists"|"waiting", rect...}
 */
fun githubCreateRepoJs(expectedRepo: String): String {
  val expected = JSONObject.quote(expectedRepo)
  return """
  (function() {

  function targetOf(el, status, color) {
    el.scrollIntoView({block: 'center'});
    el.style.outline = '5px solid ' + (color || '#2EA043');
    el.style.outlineOffset = '3px';
    el.style.borderRadius = '10px';
    window.__dlTouchTarget = el;
    var r = el.getBoundingClientRect();
    return JSON.stringify({
      status: status, left: r.left, top: r.top,
      width: r.width, height: r.height,
      iw: window.innerWidth, ih: window.innerHeight
    });
  }
  function plain(status) { return JSON.stringify({status: status}); }

    var expected = $expected;
    var text = document.body ? document.body.innerText : '';
    if (/already exists/i.test(text)) return plain('exists');
    var input = document.querySelector(
      '#repository_name, input[name="repository[name]"], input[name*="name" i][type="text"]');
    if (!input || input.value.trim() !== expected) return plain('waiting');
    var btns = document.querySelectorAll('button, input[type=submit]');
    for (var i = 0; i < btns.length; i++) {
      var t = (btns[i].innerText || btns[i].value || '').trim();
      if (t !== 'Create repository') continue;
      if (btns[i].disabled) return plain('waiting');
      return targetOf(btns[i], 'clicked');
    }
    return plain('waiting');
  })();
  """.trimIndent()
}

/**
 * 테슬라 개발자 등록 폼 제출 버튼을 자동으로 누른다.
 * - 로그인 화면(비밀번호 칸)이면 누르지 않는다: "login"
 * - 필수 칸이 비어 있거나 버튼이 비활성이면 누르지 않는다: "empty"
 * - 이미 코드가 보이는 화면이면 누르지 않는다: "waiting" (스크래핑이 닫아준다)
 * - 자동완성이 끝날 시간을 주기 위해 준비 상태가 3번 연속 확인된 뒤 누른다.
 * 반환값: "submitted" / "login" / "empty" / "waiting"
 */
private const val TESLA_SUBMIT_JS = """
(function() {
  function visible(el) {
    var r = el.getBoundingClientRect();
    return r.width > 0 && r.height > 0;
  }
  var pw = document.querySelector('input[type=password]');
  if (pw && visible(pw)) return 'login';
  var text = document.body ? document.body.innerText : '';
  // 이미 등록된 앱 코드가 보이는 화면이면 제출할 게 없다
  if (/client\s*id/i.test(text) &&
      /[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/.test(text)) {
    return 'waiting';
  }
  var keywords = ['submit', 'create app', 'create application', 'register', 'next', 'continue',
                  '제출', '등록하기', '앱 만들기', '다음', '계속', '생성'];
  var btn = null;
  var btns = document.querySelectorAll('button, input[type=submit]');
  for (var i = 0; i < btns.length; i++) {
    if (!visible(btns[i])) continue;
    var t = (btns[i].innerText || btns[i].value || '').trim().toLowerCase();
    // "Create"는 정확히 그 단어일 때만 (Create account 등과 구분)
    if (t === 'create') { btn = btns[i]; break; }
    for (var k = 0; k < keywords.length; k++) {
      if (t === keywords[k] || t.indexOf(keywords[k]) === 0) { btn = btns[i]; break; }
    }
    if (btn) break;
  }
  if (!btn) return 'waiting';
  // 필수 칸 확인
  var req = document.querySelectorAll(
    'input[required], textarea[required], select[required], [aria-required="true"]');
  for (var r = 0; r < req.length; r++) {
    var el = req[r];
    if (!visible(el)) continue;
    if (el.type === 'checkbox' || el.type === 'radio') {
      if (!el.checked) return 'empty';
    } else if (!el.value || !el.value.trim()) {
      return 'empty';
    }
  }
  if (btn.disabled || btn.getAttribute('aria-disabled') === 'true') return 'empty';
  // 서식이 여러 페이지라 페이지마다 한 번씩 누른다 (같은 페이지는 두 번 누르지 않는다)
  var sig = location.pathname + '|' + (btn.innerText || '').trim() + '|' +
    Array.prototype.map.call(document.querySelectorAll('input, textarea, select'), function(e) {
      return visible(e) ? (e.name || e.id || e.type) : '';
    }).join(',');
  if (window.__dlTeslaPressedSig === sig) return 'submitted';
  if (window.__dlTeslaSig !== sig) { window.__dlTeslaSig = sig; window.__dlTeslaReadyCount = 0; }
  // 자동완성 재시도(최대 약 7초)가 끝나도록 준비 상태를 몇 번 확인한 뒤 누른다
  window.__dlTeslaReadyCount = (window.__dlTeslaReadyCount || 0) + 1;
  if (window.__dlTeslaReadyCount < 3) return 'waiting';
  btn.scrollIntoView({block: 'center', behavior: 'smooth'});
  btn.style.outline = '5px solid #2EA043';
  btn.style.outlineOffset = '3px';
  window.__dlTeslaPressedSig = sig;
  setTimeout(function() { btn.click(); }, 800);
  return 'submitted';
})();
"""

/**
 * 구글 로그인 페이지에서 이메일 칸을 자동으로 채우고 다음 버튼을 누른다.
 * WebView는 크롬 쿠키를 공유할 수 없어 계정 선택 화면이 안 뜨는 경우가 많다.
 * 폰에 등록된 계정 이메일을 대신 넣어주면 사용자는 비밀번호만 입력하면 된다.
 * 반환값: "filled"(채우고 다음 눌렀음) / "chooser"(계정 목록 화면) / "waiting"
 */
fun googleEmailFillJs(email: String): String {
  val quoted = JSONObject.quote(email)
  return """
  (function() {
    if (window.__dlEmailFilled) return 'filled';
    function visible(el) {
      if (!el) return false;
      var r = el.getBoundingClientRect();
      return r.width > 0 && r.height > 0;
    }
    var field = document.querySelector('#identifierId') ||
                document.querySelector('input[type=email]') ||
                document.querySelector('input[name=identifier]');
    if (!visible(field)) {
      // 계정 목록이 보이는 화면이면 사용자가 고르기만 하면 된다
      if (document.querySelector('[data-email]') ||
          /@/.test(document.body ? document.body.innerText : '')) {
        return 'chooser';
      }
      return 'waiting';
    }
    var email = $quoted;
    if (field.value !== email) {
      var setter = Object.getOwnPropertyDescriptor(
        window.HTMLInputElement.prototype, 'value').set;
      setter.call(field, email);
      field.dispatchEvent(new Event('input', {bubbles: true}));
      field.dispatchEvent(new Event('change', {bubbles: true}));
    }
    var btn = document.querySelector('#identifierNext button') ||
              document.querySelector('#identifierNext');
    if (!btn) {
      var btns = document.querySelectorAll('button');
      for (var i = 0; i < btns.length; i++) {
        var t = (btns[i].innerText || '').trim();
        if ((t === '다음' || t === 'Next') && visible(btns[i])) { btn = btns[i]; break; }
      }
    }
    if (!btn) return 'waiting';
    window.__dlEmailFilled = true;
    setTimeout(function() { btn.click(); }, 500);
    return 'filled';
  })();
  """.trimIndent()
}


/**
 * 테슬라 로그인/개발자 등록/권한 허용 화면에서 지금 사람이 할 일을 알아낸다.
 * 직접 적어야 할 빈 칸과 눌러야 할 버튼은 노랗게 칠해 보여준다 (누르지는 않는다).
 * 반환: email / password / mfa / captcha / consent-check:N / consent-allow /
 *       form-empty:N / form-full / billing / loading / other
 */
private const val TESLA_GUIDE_JS = """
(function() {
  function vis(e) { var r = e.getBoundingClientRect(); return r.width > 0 && r.height > 0; }
  function q(sel) { return Array.prototype.filter.call(document.querySelectorAll(sel), vis); }
  function mark(e) {
    if (!e || e.getAttribute('data-dl-mark')) return;
    e.setAttribute('data-dl-mark', '1');
    e.setAttribute('data-dl-old', e.style.cssText || '');
    e.style.outline = '4px solid #FFD43B';
    e.style.outlineOffset = '2px';
    e.style.backgroundColor = '#FFF7CC';
  }
  // 채워진 칸은 노란색을 지운다
  q('[data-dl-mark]').forEach(function(e) {
    var filled = (e.type === 'checkbox') ? e.checked : (e.value && String(e.value).trim());
    var box = e.querySelector ? e.querySelector('input[type=checkbox]') : null;
    if (box) filled = box.checked;
    if (filled) {
      e.style.cssText = e.getAttribute('data-dl-old') || '';
      e.removeAttribute('data-dl-mark');
    }
  });
  if (!document.body) return 'loading';
  var host = location.host;
  var text = (document.body.innerText || '').toLowerCase();
  if (host.indexOf('auth.tesla.com') >= 0 || host.indexOf('fleet-auth') >= 0) {
    if (q('input[type=password]').length) return 'password';
    var otp = q('input[autocomplete=one-time-code], input[inputmode=numeric], input[name*=passcode], input[maxlength="6"], input[maxlength="1"]');
    if (otp.length) { otp.forEach(mark); return 'mfa'; }
    var email = q('input[type=email], input[name=identity], input[name=email]');
    if (email.length) { email.forEach(mark); return 'email'; }
    var allow = q('button, input[type=submit]').filter(function(b) {
      return /allow|authorize|허용|동의/i.test(b.innerText || b.value || '');
    });
    if (allow.length) {
      var un = q('input[type=checkbox]').filter(function(b) { return !b.checked; });
      un.forEach(function(b) { mark(b.closest('label') || b.parentElement || b); });
      allow.forEach(function(b) { b.style.outline = '5px solid #FFD43B'; b.style.outlineOffset = '3px'; });
      return un.length ? 'consent-check:' + un.length : 'consent-allow';
    }
    if (/captcha|robot|로봇/.test(text)) return 'captcha';
    return 'other';
  }
  if (host.indexOf('developer.tesla.com') >= 0) {
    if (location.pathname.indexOf('/dashboard') === 0) return 'other';
    if (/고객 세부 정보 편집|edit client details/.test(text) ||
        q('input').some(function(i) { return /example\.sample\.com/.test(i.placeholder || ''); })) return 'other';
    if (q('iframe[src*="stripe"], iframe[name*="stripe"], iframe[title*="payment" i]').length) return 'billing';
    var fields = q('input:not([type=hidden]):not([type=checkbox]):not([type=radio]):not([type=search]):not([type=password]), textarea, select');
    if (fields.length < 2) return 'other';
    var empty = fields.filter(function(e) { return !e.value || !String(e.value).trim(); });
    var boxes = q('input[type=checkbox][required], input[type=checkbox][aria-required="true"]')
      .filter(function(b) { return !b.checked; });
    empty.forEach(mark);
    boxes.forEach(function(b) { mark(b.closest('label') || b.parentElement || b); });
    var n = empty.length + boxes.length;
    if (n > 0) {
      var first = empty[0] || boxes[0];
      if (window.__dlFirstEmpty !== first) {
        window.__dlFirstEmpty = first;
        first.scrollIntoView({block: 'center', behavior: 'smooth'});
      }
      return 'form-empty:' + n;
    }
    var nexts = q('button, input[type=submit]').filter(function(b) {
      return /^(다음|next|제출|submit|만들기|create|등록|register|계속|continue)/i.test((b.innerText || b.value || '').trim());
    });
    if (nexts.length) {
      var nb = nexts[nexts.length - 1];
      nb.style.outline = '5px solid #FFD43B';
      nb.style.outlineOffset = '3px';
      nb.scrollIntoView({block: 'center'});
    }
    return 'form-full';
  }
  return 'other';
})();
"""


/** 사람마다 다른 영문 앱 이름 (테슬라는 한글 이름과 같은 이름을 거절한다) */
fun teslaAppName(domain: String): String {
    val suffix = domain.substringBefore('.').replace(Regex("[^A-Za-z0-9]"), "").take(20)
    return if (suffix.isEmpty()) "DriveLog Personal" else "DriveLog $suffix"
}

/**
 * 테슬라 개발자 "내 앱" 화면 안내 + 안전한 자동 이동.
 * - 목록: 내 앱 상자의 '세부내역 확인'을 노랗게 표시하고 눌러준다
 * - 앱 정보: '자격 증명 및 API' 탭으로, 주소/방식이 빠졌으면 '수정하기'로
 * - 수정 화면: 주소 칸을 채우고 '저장'을 노랗게 표시 (저장은 사람이 누른다)
 * - 비밀 코드가 점(•••)으로 가려져 있으면 눈 모양을 눌러 보이게 한다
 * 'Generate Secret'(새 비밀 코드 만들기)은 절대 누르지 않는다.
 * 반환: none / dash-list / dash-tab / dash-fix / dash-edit / dash-eye / dash-ready / wait
 */
fun teslaDashJs(appName: String, domain: String): String = """
(function() { try {
  var name = ${JSONObject.quote(appName.lowercase())};
  var domain = ${JSONObject.quote(domain.lowercase())};
  var origin = 'https://' + domain;
  var redirect = origin + '/auth/callback.html';
  function vis(e) { var r = e.getBoundingClientRect(); return r.width > 0 && r.height > 0; }
  function own(e) { return ((e.innerText || e.value || '') + '').trim().toLowerCase(); }
  // 글자가 정확히 맞는 "가장 안쪽" 요소들 (버튼이 아니라 span/div/a여도 찾는다)
  function byText(re) {
    var out = [];
    var all = document.querySelectorAll('body *');
    for (var i = 0; i < all.length; i++) {
      var e = all[i];
      if (!vis(e) || !re.test(own(e))) continue;
      var inner = false;
      for (var c = 0; c < e.children.length; c++) if (re.test(own(e.children[c]))) { inner = true; break; }
      if (!inner) out.push(e);
    }
    return out;
  }
  function clickable(e) {
    return e.closest('button, a, [role=button], [role=link], [role=tab], [tabindex], label') || e;
  }
  // 앱(코틀린)이 진짜 손가락처럼 누르도록 위치를 알려준다
  function target(kind, e) {
    e = clickable(e);
    // 같은 곳을 계속 가리킬 때는 화면을 다시 움직이지 않는다 (사용자가 스크롤할 수 있게)
    if (window.__dlTouchTarget !== e) e.scrollIntoView({block: 'center'});
    window.__dlTouchTarget = e;
    e.style.outline = '5px solid #FFD43B';
    e.style.outlineOffset = '3px';
    e.style.borderRadius = '8px';
    var r = e.getBoundingClientRect();
    return JSON.stringify({kind: kind, left: r.left, top: r.top, width: r.width, height: r.height,
      iw: window.innerWidth, ih: window.innerHeight});
  }
  function plain(kind) { return JSON.stringify({kind: kind}); }
  function nearText(el) {
    var n = el;
    for (var d = 0; d < 4 && n; d++) {
      var sib = n.previousElementSibling;
      while (sib) {
        var t = (sib.innerText || '').trim();
        if (t) return t;
        sib = sib.previousElementSibling;
      }
      n = n.parentElement;
    }
    return '';
  }
  function fieldText(el) {
    var t = '';
    if (el.id) {
      var lab = document.querySelector('label[for="' + el.id + '"]');
      if (lab) t += lab.innerText + ' ';
    }
    var p = el.closest('label');
    if (p) t += p.innerText + ' ';
    t += (el.placeholder || '') + ' ' + (el.name || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + nearText(el);
    return t.toLowerCase();
  }
  function setValue(el, value) {
    if (!el || el.value) return;
    var proto = el.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
    Object.getOwnPropertyDescriptor(proto, 'value').set.call(el, value);
    el.dispatchEvent(new Event('input', {bubbles: true}));
    el.dispatchEvent(new Event('change', {bubbles: true}));
  }
  if (!document.body) return plain('wait');
  var text = (document.body.innerText || '').toLowerCase();

  // 수정 화면: 제목 "고객 세부 정보 편집하기" (이 화면에는 앱 이름이 없다)
  var allInputs = Array.prototype.filter.call(document.querySelectorAll('input:not([type=hidden]), textarea'), vis);
  var isEdit = /고객 세부 정보 편집|edit client details/.test(text) ||
    allInputs.some(function(i) { return /example\.sample\.com/.test(i.placeholder || ''); });
  if (isEdit) {
    function inputFor(re) {
      for (var i = 0; i < allInputs.length; i++) if (re.test(fieldText(allInputs[i]))) return allInputs[i];
      return null;
    }
    function plusNear(inp) {
      var box = inp;
      for (var d = 0; d < 5 && box; d++) {
        box = box.parentElement;
        if (!box) break;
        var b = Array.prototype.filter.call(box.querySelectorAll('button, [role=button]'), function(x) {
          return vis(x) && /^\+?$/.test(own(x));
        });
        if (b.length) return b[0];
      }
      return null;
    }
    // innerText에는 칸 안의 글자가 안 들어간다 → 화면에 글자로 보이면 '+'로 추가된 것
    var originAdded = text.indexOf(origin) >= 0 && text.replace(redirect, '').indexOf(origin) >= 0;
    var redirectAdded = text.indexOf(redirect) >= 0;
    // 실제 화면(확인함): 칸에 주소를 넣으면 그걸로 입력된 것이고, '+'는 빈 칸을 하나 더 만든다.
    // 늘어난 빈 칸 오른쪽에는 '×'가 있다. 칸은 제목 글자 사이의 위치로 묶는다.
    function labelEl(re) { var l = byText(re); return l.length ? l[0] : null; }
    var lOrigin = labelEl(/^허용되는 출처|^allowed origin/);
    var lRedirect = labelEl(/^허용되는 리디렉션|^allowed redirect/);
    var lReturn = labelEl(/^허용되는 반환|^allowed returned/);
    function after(a, b) { return a && b && (a.compareDocumentPosition(b) & Node.DOCUMENT_POSITION_FOLLOWING); }
    function group(start, end) {
      return allInputs.filter(function(i) { return after(start, i) && (!end || after(i, end)); });
    }
    function rowButton(inp) {
      var box = inp;
      for (var d = 0; d < 5 && box; d++) {
        box = box.parentElement;
        if (!box) break;
        var b = Array.prototype.filter.call(box.querySelectorAll('button, [role=button]'), vis);
        if (b.length) return b[b.length - 1];
      }
      return null;
    }
    function isRemove(btn) {
      var t = own(btn) + ' ' + (btn.getAttribute('aria-label') || '').toLowerCase();
      return /^[×xX✕✖]$/.test(own(btn)) || /remove|delete|삭제|제거/.test(t);
    }
    var groups = [
      {key: 'origin', want: origin, inputs: group(lOrigin, lRedirect)},
      {key: 'redirect', want: redirect, inputs: group(lRedirect, lReturn)},
      {key: 'return', want: null, inputs: group(lReturn, null)}
    ];
    if (!lOrigin || !lRedirect || !groups[0].inputs.length || !groups[1].inputs.length) return plain('edit-wait');
    for (var g = 0; g < groups.length; g++) {
      var gr = groups[g];
      var has = gr.inputs.some(function(i) { return (i.value || '').trim() === gr.want; });
      if (gr.want && !has) {
        var empty = gr.inputs.filter(function(i) { return !(i.value || '').trim(); })[0] || gr.inputs[0];
        return target('edit-' + gr.key + '-paste', empty);
      }
      // 실수로 늘어난 빈 칸은 오른쪽 '×'로 지운다 (빈 칸이 남으면 저장이 안 될 수 있다)
      for (var j = 1; j < gr.inputs.length; j++) {
        var inp = gr.inputs[j];
        if ((inp.value || '').trim()) continue;
        var rb = rowButton(inp);
        if (rb && isRemove(rb)) return target('edit-' + gr.key + '-remove', rb);
      }
    }
    // 둘 다 들어갔으면 맨 아래 버튼 (글자는 화면에서 그대로 읽는다)
    var btns = Array.prototype.filter.call(document.querySelectorAll('button'), function(b) {
      return vis(b) && own(b) && !/^\+$|취소|cancel|뒤로|back|menu|메뉴/.test(own(b));
    });
    if (btns.length) {
      var last = btns[btns.length - 1];
      var r = JSON.parse(target('edit-submit', last));
      r.label = (last.innerText || '').trim().slice(0, 20);
      return JSON.stringify(r);
    }
    return plain('edit-wait');
  }
  if (text.indexOf(name) < 0) {
    if (location.pathname.indexOf('dashboard') < 0) return plain('wait');
    return plain(document.readyState === 'complete' && document.querySelectorAll('button').length > 3 ? 'none' : 'wait');
  }

  // 1) 수정 화면: 입력칸 + 저장 버튼
  var inputs = Array.prototype.filter.call(document.querySelectorAll(
    'input:not([type=hidden]):not([type=checkbox]):not([type=radio]):not([type=search]), textarea'), vis);
  var saves = byText(/^(저장|저장하기|save|save changes|update|업데이트|변경 사항 저장|submit|제출|완료|done)$/);
  if (inputs.length > 0 && saves.length > 0) {
    var gotOrigin = false, gotRedirect = false;
    inputs.forEach(function(el) {
      var t = fieldText(el);
      var want = /리디렉션|리다이렉트|redirect/.test(t) ? redirect
        : /출처|origin/.test(t) ? origin
        : /반환|return/.test(t) ? origin : null;
      if (!want) return;
      setValue(el, want);
      el.style.backgroundColor = '#FFF7CC';
      if (el.value && /리디렉션|리다이렉트|redirect/.test(t)) gotRedirect = true;
      if (el.value && /출처|origin/.test(t)) gotOrigin = true;
    });
    // 'authorization-code' 체크는 사람이 누른다 (앱은 노란 테두리만)
    var grants = Array.prototype.filter.call(document.querySelectorAll('input[type=checkbox]'), vis)
      .filter(function(b) { return /authorizationcode|인증코드/.test(fieldText(b).replace(/[\s_-]/g, '')) && !b.checked; });
    if (grants.length) return target('dash-grant', grants[0].closest('label') || grants[0]);
    if (gotOrigin && gotRedirect) return target('dash-save', saves[0]);
    return target('dash-edit', saves[0]);
  }

  // 2) 앱 정보 화면 (Client ID가 보이는 화면)
  if (/고객\s*id|client\s*id/.test(text)) {
    var originOk = text.indexOf(domain) >= 0;
    if (!originOk) {
      var edits = byText(/^(수정하기|수정|edit)$/);
      if (edits.length) return target('dash-fix', edits[edits.length - 1]);
      return plain('dash-fix');
    }
    // 비밀 코드가 점으로 가려져 있으면 눈 모양
    var dots = byText(/^[•●·∙*]{6,}$/);
    if (dots.length) {
      var host = dots[0];
      for (var u = 0; u < 4 && host; u++) {
        host = host.parentElement;
        if (!host) break;
        var eyes = Array.prototype.filter.call(host.querySelectorAll('button, [role=button], svg'), function(b) {
          return vis(b) && !/generate|생성/.test(own(b));
        });
        if (eyes.length) return target('dash-eye', eyes[eyes.length - 1]);
      }
      return plain('dash-eye');
    }
    return plain('dash-ready');
  }

  // 3) 앱 정보 화면인데 다른 탭이 열려 있으면 '자격 증명 및 API' 탭
  var tabs = byText(/자격\s*증명|^credentials/);
  if (tabs.length) return target('dash-tab', tabs[0]);

  // 4) 목록 화면: 내 앱 상자 안의 '세부내역 확인'
  var titles = byText(new RegExp('^' + name.replace(/[.*+?^()|[\]\\]/g, '\\${'$'}&') + '${'$'}'));
  for (var i = 0; i < titles.length; i++) {
    var box = titles[i];
    for (var d = 0; d < 7 && box; d++) {
      box = box.parentElement;
      if (!box) break;
      var cand = Array.prototype.filter.call(box.querySelectorAll('*'), function(b) {
        return vis(b) && /^(세부\s*내역\s*확인|view details|details)$/.test(own(b));
      });
      if (cand.length) return target('dash-list', cand[cand.length - 1]);
    }
  }
  return plain('wait');
} catch (err) { return JSON.stringify({kind: 'error', msg: String(err && err.message || err).slice(0, 80)}); }
})();
"""


/**
 * 지금 화면의 주소와 구조(태그·글자·역할)를 짧게 요약한다. 비밀 값은 지운다.
 * 사용자가 붙여넣어 보내주면 실제 화면 구조를 보고 정확히 고칠 수 있다.
 */
private const val PAGE_OUTLINE_JS = """
(function() {
  var out = [location.href];
  function vis(e) { var r = e.getBoundingClientRect(); return r.width > 0 && r.height > 0; }
  function walk(e, depth) {
    if (out.length > 400 || depth > 25) return;
    for (var i = 0; i < e.children.length; i++) {
      var c = e.children[i];
      if (/^(SCRIPT|STYLE|NOSCRIPT|PATH|DEFS)$/.test(c.tagName) || !vis(c)) continue;
      var own = '';
      for (var j = 0; j < c.childNodes.length; j++) {
        if (c.childNodes[j].nodeType === 3) own += c.childNodes[j].textContent;
      }
      own = own.trim().replace(/\s+/g, ' ').slice(0, 60);
      var attrs = [];
      ['role', 'type', 'aria-label', 'name', 'href'].forEach(function(a) {
        var v = c.getAttribute(a); if (v) attrs.push(a + '=' + v.slice(0, 40));
      });
      if (c.tagName === 'INPUT' || c.tagName === 'TEXTAREA') attrs.push(c.value ? 'value=(있음)' : 'value=(빈칸)');
      if (own || attrs.length || /^(BUTTON|A|INPUT|TEXTAREA|SELECT|LABEL)$/.test(c.tagName)) {
        out.push(Array(depth + 1).join(' ') + c.tagName.toLowerCase() + (attrs.length ? '[' + attrs.join(' ') + ']' : '') + (own ? ' "' + own + '"' : ''));
      }
      walk(c, depth + 1);
    }
  }
  walk(document.body, 0);
  return out.join('\n')
    .replace(/ta-secret\.[A-Za-z0-9._-]+/g, 'ta-secret.(숨김)')
    .replace(/[A-Za-z0-9_-]{32,}/g, '(숨김)');
})();
"""
