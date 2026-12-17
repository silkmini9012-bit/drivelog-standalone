package com.mini.drivelog.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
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
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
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
    // 기존 파일 내용을 이 값으로 바꿔야 할 때(재설치로 키가 바뀐 경우 등)
    // 편집기 내용을 이 값으로 교체한 뒤 자동 커밋한다.
    githubEditorContent: String? = null,
    // 자동 확인이 막혀도 사용자가 직접 넘어갈 수 있는 큰 버튼.
    // null이 아니면 안내 바 아래에 항상 표시한다.
    onManualDone: (() -> Unit)? = null,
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
        if (loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())

        val webView = remember {
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val uri: Uri = request?.url ?: return false
                        if (uri.scheme == "drivelog" && uri.host == "auth-callback") {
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
                            (autofillHostContains == null || pageUrl.contains(autofillHostContains))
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
                        val status = result?.trim()?.trim('"').orEmpty()
                        when (status) {
                            "clicked", "found" -> {
                                notFoundCount = 0
                                guideText = "구글 계정만 골라주세요"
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
                                System.currentTimeMillis() - since >= 25_000L
                            ) {
                                manualCommitGuideShown = true
                                guideText = "초록색 Commit changes 버튼을 눌러주세요"
                            }
                        }
                        // 기존 파일 내용을 바꿔야 하면 먼저 편집기 내용을 교체한다.
                        // 교체가 확인된 뒤에만 커밋을 누른다 (옛 내용 재커밋 방지).
                        if (!contentSet && githubEditorContent != null) {
                            webView.evaluateJavascript(
                                githubEditorSetJs(githubEditorContent)
                            ) { result ->
                                val status = result?.trim()?.trim('"').orEmpty()
                                if (status == "set" || status == "already") {
                                    contentSet = true
                                    if (!manualCommitGuideShown) {
                                        guideText = "자동으로 올리고 있어요…"
                                    }
                                }
                            }
                        } else {
                            webView.evaluateJavascript(GITHUB_COMMIT_JS) { result ->
                                val status = result?.trim()?.trim('"').orEmpty()
                                if (status == "clicked" || status == "dialog") {
                                    commitClicked = true
                                    if (!manualCommitGuideShown) {
                                        guideText = "자동으로 올리고 있어요…"
                                    }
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
                            val status = result?.trim()?.trim('"').orEmpty()
                            when (status) {
                                "exists" -> fireAutoDone()
                                "clicked" ->
                                    guideText = "자동으로 만들고 있어요…"
                            }
                        }
                    }
                }
            }
        }
        // GitHub Pages 켜기: Save 자동 클릭(autofillJs)이 끝나면 자동으로 닫는다.
        if (githubPagesAuto) {
            LaunchedEffect(Unit) {
                var doneCount = 0
                while (!autoDoneFired) {
                    delay(1500)
                    if (!currentUrl.contains("settings/pages")) continue
                    webView.evaluateJavascript(GITHUB_PAGES_DONE_JS) { result ->
                        val status = result?.trim()?.trim('"').orEmpty()
                        if (status == "done") {
                            guideText = "다 켰어요…"
                            // Save 클릭 직후 새로고침될 수 있어 두 번 확인하고 닫는다
                            if (++doneCount >= 2) fireAutoDone()
                        } else {
                            doneCount = 0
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
                while (!autoDoneFired) {
                    delay(1500)
                    cycles++
                    if (!currentUrl.contains("developer.tesla.com") &&
                        !currentUrl.contains("auth.tesla.com")
                    ) continue
                    // 자동완성은 페이지 로드 때 한 번만 주입하면 SPA 폼이
                    // 늦게 그려지는 경우를 놓친다. 채워질 때까지 같은 주기로
                    // 계속 다시 주입한다 (로그인 후 폼이 나타나는 경우 포함).
                    if (!autofillDone && autofillJs != null &&
                        currentUrl.contains(autofillHostContains ?: "developer.tesla.com")
                    ) {
                        webView.evaluateJavascript(autofillJs) { result ->
                            val status = result?.trim()?.trim('"').orEmpty()
                            if (status == "filled") {
                                autofillDone = true
                            } else if (cycles >= 14) {
                                // 약 20초 넘게 안 채워지면 복사 폴백을 안내한다.
                                // 그래도 자동완성 재시도는 계속한다.
                                guideText = "안 채워지면 닫고 복사 버튼을 쓰세요"
                            }
                        }
                    }
                    webView.evaluateJavascript(TESLA_SUBMIT_JS) { result ->
                        val status = result?.trim()?.trim('"').orEmpty()
                        guideText = when (status) {
                            "login" -> "로그인만 해주세요"
                            "empty" -> "빈 칸만 적어주세요"
                            "submitted" -> "제출했어요…"
                            else -> guideText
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
 * 화면 가운데로 스크롤하고 굵게 강조한 뒤 0.8초 뒤 자동으로 누른다.
 * 구글 계정으로 만든 계정은 비밀번호 로그인이 안 되고,
 * Google 버튼은 폼 아래쪽이라 모바일에서는 화면 밖에 숨어 있다.
 * 반환값: "clicked"(이미 눌렀음) / "found"(찾아서 누를 예정) / "notfound"
 */
private const val GITHUB_GOOGLE_LOGIN_JS = """
(function() {
  if (window.__dlGoogleClicked) return 'clicked';
  var els = document.querySelectorAll('a, button, [role="button"], input[type="submit"], input[type="button"]');
  for (var i = 0; i < els.length; i++) {
    var el = els[i];
    var t = ((el.innerText || '') + ' ' + (el.getAttribute('aria-label') || '') +
             ' ' + (el.value || '') + ' ' + (el.title || '')).toLowerCase();
    if (t.indexOf('google') < 0) continue;
    // 화면에 보이는 것만 (숨은 요소 제외)
    var r = el.getBoundingClientRect();
    if (r.width === 0 && r.height === 0) continue;
    el.scrollIntoView({block: 'center', behavior: 'smooth'});
    el.style.outline = '5px solid #4285F4';
    el.style.outlineOffset = '3px';
    el.style.borderRadius = '10px';
    if (!window.__dlGoogleScheduled) {
      window.__dlGoogleScheduled = true;
      setTimeout(function() {
        window.__dlGoogleClicked = true;
        el.click();
      }, 800);
    }
    return 'found';
  }
  return 'notfound';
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
    val appName = JSONObject.quote("DriveLog 단독")
    val description = JSONObject.quote("개인 차량 주행/충전 기록을 본인 기기에만 저장하는 개인용 로거")
    val origin = JSONObject.quote("https://$domain")
    val redirect = JSONObject.quote("https://$domain/auth/callback.html")
    return """
    (function() {
      function labelText(el) {
        var t = '';
        if (el.id) {
          var lab = document.querySelector('label[for="' + el.id + '"]');
          if (lab) t += lab.innerText + ' ';
        }
        var p = el.closest('label');
        if (p) t += p.innerText + ' ';
        t += (el.placeholder || '') + ' ' + (el.name || '') + ' ' +
             (el.getAttribute('aria-label') || '') + ' ' + (el.id || '');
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
        return true;
      }
      function fill(keywords, value) {
        var fields = document.querySelectorAll('input:not([type=password]):not([type=checkbox]):not([type=radio]), textarea');
        for (var i = 0; i < fields.length; i++) {
          var t = labelText(fields[i]);
          for (var k = 0; k < keywords.length; k++) {
            if (t.indexOf(keywords[k]) >= 0) {
              setValue(fields[i], value);
              return fields[i].value === value;
            }
          }
        }
        return false;
      }
      function checkScope(scope) {
        var boxes = document.querySelectorAll('input[type=checkbox]');
        for (var i = 0; i < boxes.length; i++) {
          var t = labelText(boxes[i]).replace(/[\s_-]/g, '');
          if (t.indexOf(scope.replace(/_/g, '')) >= 0 && !boxes[i].checked) {
            boxes[i].click();
          }
        }
      }
      function fillEmpty(keywords, value) {
        // 이미 값이 있는 칸(로그인 이메일 등)은 건드리지 않는다
        var fields = document.querySelectorAll('input:not([type=password]):not([type=checkbox]):not([type=radio]), textarea');
        for (var i = 0; i < fields.length; i++) {
          if (fields[i].value) continue;
          var t = labelText(fields[i]);
          for (var k = 0; k < keywords.length; k++) {
            if (t.indexOf(keywords[k]) >= 0) { setValue(fields[i], value); return; }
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
            if (ot.indexOf('korea') >= 0 || ot.indexOf('한국') >= 0) {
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
        // 구체적인 칸부터 채우고, 일반적인 'name' 칸은 맨 마지막에 빈 칸만 채운다
        var originOk = fill(['allowed origin', 'origin'], $origin);
        var redirectOk = fill(['redirect'], $redirect);
        fill(['app name', 'application name', '앱 이름'], $appName);
        fill(['description', 'purpose', '설명'], $description);
        fillEmpty(['company', 'organization', 'business name', '회사'], 'DriveLog');
        fillEmpty(['website', 'homepage', 'domain', '웹사이트'], $origin);
        fillEmpty(['name', '이름'], $appName);
        pickCountry();
        checkScope('vehicle_device_data');
        checkScope('vehicle_location');
        checkScope('offline_access');
        checkScope('openid');
        // 핵심 두 칸이 채워졌으면 자동완성 완료로 본다
        return originOk && redirectOk;
      }
      var doneNow = run();
      // SPA라 폼이 늦게 그려지는 경우를 위해 몇 번 더 시도.
      // 앱이 1.5초마다 다시 주입하므로 타이머가 겹쳐 쌓이지 않게 막는다.
      if (!window.__dlAutofillTimer) {
        var tries = 0;
        window.__dlAutofillTimer = setInterval(function() {
          run();
          if (++tries >= 6) {
            clearInterval(window.__dlAutofillTimer);
            window.__dlAutofillTimer = null;
          }
        }, 1200);
      }
      return doneNow ? 'filled' : 'waiting';
    })();
    """.trimIndent()
}

/**
 * GitHub Pages 설정 페이지에서 main 브랜치를 고르고 Save까지 자동으로 누르는 JS.
 * 실제 구조(2026-12-17 로그인 브라우저로 확인):
 * - 이미 켜져 있으면 "Your site is live at" + 링크가 보인다 → 즉시 완료.
 * - 브랜치 선택기는 <select>가 아니라 button "main"/"None" (haspopup=dialog)이고,
 *   옆에 button "/ (root)"와 button "Save"(변경 없으면 disabled)가 있다.
 * - Custom domain 영역에도 "Save" 버튼이 또 있어서, 텍스트만으로 찾으면
 *   엉뚱한 Save를 누를 수 있다. 브랜치 버튼 뒤, "Custom domain" 글자 앞에
 *   있는 Save만 누른다.
 * - 브랜치 버튼이 "None"이면 눌러서 dialog "Select branch"의
 *   listbox 옵션 main을 고른 뒤 Save를 누른다.
 * 사용자는 Branch/Save가 뭔지 몰라도 된다. best-effort이며,
 * 실패하면 위저드의 안내 문구와 수동 완료 버튼이 폴백이다.
 */
fun githubPagesAutoJs(): String = """
(function() {
  if (window.__dlPagesDone) return 'done';
  function visible(el) {
    if (!el) return false;
    var r = el.getBoundingClientRect();
    return r.width > 0 && r.height > 0;
  }
  function pageText() {
    return document.body ? document.body.innerText : '';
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
  function clickBranchSave() {
    var save = branchSaveButton(branchButton());
    if (save && !save.disabled) {
      save.click();
      window.__dlPagesDone = true;
      return true;
    }
    return false;
  }
  function tryOnce() {
    if (window.__dlPagesDone) return true;
    // 이미 켜진 상태면 더 할 게 없다
    if (pageText().indexOf('Your site is live') >= 0) {
      window.__dlPagesDone = true;
      return true;
    }
    var branchBtn = branchButton();
    if (!branchBtn) return false;
    var bt = (branchBtn.innerText || '').trim();
    if (bt === 'main') {
      // 이미 main 선택됨. Save가 활성화돼 있으면 누르고,
      // 비활성이면 이미 저장된 상태이므로 완료로 본다.
      var save = branchSaveButton(branchBtn);
      if (!save || save.disabled) {
        window.__dlPagesDone = true;
        return true;
      }
      setTimeout(clickBranchSave, 600);
      return true;
    }
    // "None"이면 눌러서 옵션 main을 고른다
    if (!window.__dlPagesBranchOpened) {
      window.__dlPagesBranchOpened = true;
      branchBtn.click();
    }
    setTimeout(function() {
      var items = document.querySelectorAll(
        '[role=option], [role=menuitem], [role=listbox] button, [role=dialog] button, [role=dialog] li');
      for (var k = 0; k < items.length; k++) {
        if ((items[k].innerText || '').trim() === 'main' && visible(items[k])) {
          items[k].click();
          setTimeout(clickBranchSave, 800);
          return;
        }
      }
      // 옵션을 못 찾았으면 다음 시도에서 다시 열 수 있게 풀어준다
      window.__dlPagesBranchOpened = false;
    }, 700);
    return true;
  }
  var tries = 0;
  var timer = setInterval(function() {
    if (tryOnce() || ++tries >= 10) clearInterval(timer);
  }, 1200);
  tryOnce();
  return window.__dlPagesDone ? 'done' : 'waiting';
})();
""".trimIndent()

/**
 * 테슬라 개발자 페이지에 표시된 두 코드(Client ID/Secret)를 읽어오는 JS.
 * 사용자가 복사-붙여넣기를 하지 않아도 앱이 직접 찾는다.
 * 결과는 JSON 문자열: {"id":"...","secret":"..."} (못 찾으면 빈 문자열)
 */
fun teslaCodesScrapeJs(): String = """
(function() {
  var text = document.body ? document.body.innerText : '';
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
    return t ? t[0] : '';
  }
  id = afterLabel(/client\s*id/i, uuidRe);
  if (!id) { var um = all.match(uuidRe); if (um) id = um[0]; }
  secret = afterLabel(/client\s*secret/i, /[A-Za-z0-9._-]{20,}/);
  if (secret === id) secret = '';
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
 * GitHub 파일 편집 페이지에서 Commit changes를 자동으로 누른다.
 * 1) 커밋 다이얼로그가 떠 있으면 그 안의 확인 버튼을 누른다.
 * 2) 아니면 편집 화면의 Commit changes 버튼을 누른다 (활성화된 경우만).
 * 한 번만 누르고 끝내지 않는다: 눌렀는데도 편집 페이지에 남아 있고
 * 버튼이 여전히 활성화돼 있으면 3초 뒤 다시 누른다.
 * React가 .click()만으로는 반응하지 않는 경우가 있어
 * mousedown/mouseup/click 전체 마우스 이벤트를 순서대로 보낸다.
 * 반환값: "dialog" / "clicked" / "disabled" / "notfound"
 */
private const val GITHUB_COMMIT_JS = """
(function() {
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
  function realClick(el) {
    var opts = {bubbles: true, cancelable: true, view: window};
    el.dispatchEvent(new MouseEvent('mousedown', opts));
    el.dispatchEvent(new MouseEvent('mouseup', opts));
    el.dispatchEvent(new MouseEvent('click', opts));
    el.click();
  }
  function press(btn, stampKey) {
    btn.scrollIntoView({block: 'center', behavior: 'smooth'});
    btn.style.outline = '5px solid #2EA043';
    btn.style.outlineOffset = '3px';
    var now = Date.now();
    // 마지막으로 누른 지 3초가 안 됐으면 기다린다. 3초가 지났는데도
    // 아직 이 페이지에 버튼이 활성화된 채 남아 있으면 다시 누른다.
    if (window[stampKey] && now - window[stampKey] < 3000) return;
    window[stampKey] = now;
    setTimeout(function() {
      if (btn.disabled || btn.getAttribute('aria-disabled') === 'true') return;
      realClick(btn);
    }, 800);
  }
  // 다이얼로그가 떠 있으면 그 안의 확인 버튼("Commit changes")만 누른다.
  // 다이얼로그 뒤의 편집 화면 버튼("Commit changes...")을 잘못 누르지 않는다.
  var dlgs = document.querySelectorAll('[role=dialog], dialog');
  for (var d = 0; d < dlgs.length; d++) {
    if (!visible(dlgs[d])) continue;
    var db = findCommit(dlgs[d], true);
    if (db && !db.disabled) { press(db, '__dlDialogLastClick'); return 'dialog'; }
    if (db) return 'disabled';
  }
  var btn = findCommit(document, false);
  if (!btn) return 'notfound';
  if (btn.disabled || btn.getAttribute('aria-disabled') === 'true') return 'disabled';
  press(btn, '__dlCommitLastClick');
  return 'clicked';
})();
"""

/**
 * GitHub 저장소 만들기 페이지에서 Create repository를 자동으로 누른다.
 * 이름 칸이 기대한 이름(<사용자>.github.io)일 때만 누른다.
 * 반환값: "clicked" / "exists"(이미 있음) / "waiting"
 */
fun githubCreateRepoJs(expectedRepo: String): String {
  val expected = JSONObject.quote(expectedRepo)
  return """
  (function() {
    var expected = $expected;
    var text = document.body ? document.body.innerText : '';
    if (/already exists/i.test(text)) return 'exists';
    var input = document.querySelector(
      '#repository_name, input[name="repository[name]"], input[name*="name" i][type="text"]');
    if (!input || input.value.trim() !== expected) return 'waiting';
    var btns = document.querySelectorAll('button, input[type=submit]');
    for (var i = 0; i < btns.length; i++) {
      var t = (btns[i].innerText || btns[i].value || '').trim();
      if (t !== 'Create repository') continue;
      if (btns[i].disabled) return 'waiting';
      btns[i].scrollIntoView({block: 'center', behavior: 'smooth'});
      btns[i].style.outline = '5px solid #2EA043';
      btns[i].style.outlineOffset = '3px';
      if (!window.__dlCreateClicked) {
        window.__dlCreateClicked = true;
        var b = btns[i];
        setTimeout(function() { b.click(); }, 800);
      }
      return 'clicked';
    }
    return 'waiting';
  })();
  """.trimIndent()
}

/** Pages Save 자동 클릭이 끝났는지 확인한다. */
private const val GITHUB_PAGES_DONE_JS = """
(function() {
  if (window.__dlPagesDone) return 'done';
  var text = document.body ? document.body.innerText : '';
  if (text.indexOf('Your site is live') >= 0) return 'done';
  return 'waiting';
})();
"""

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
  if (window.__dlTeslaSubmitted) return 'submitted';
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
  var keywords = ['submit', 'create app', 'create application', 'register',
                  '제출', '등록하기', '앱 만들기'];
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
  // 자동완성 재시도(최대 약 7초)가 끝나도록 준비 상태를 몇 번 확인한 뒤 누른다
  window.__dlTeslaReadyCount = (window.__dlTeslaReadyCount || 0) + 1;
  if (window.__dlTeslaReadyCount < 3) return 'waiting';
  btn.scrollIntoView({block: 'center', behavior: 'smooth'});
  btn.style.outline = '5px solid #2EA043';
  btn.style.outlineOffset = '3px';
  if (!window.__dlTeslaSubmitScheduled) {
    window.__dlTeslaSubmitScheduled = true;
    setTimeout(function() {
      window.__dlTeslaSubmitted = true;
      btn.click();
    }, 800);
  }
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
