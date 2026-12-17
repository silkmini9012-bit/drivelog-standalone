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
    onClose: () -> Unit
) {
    val context = LocalContext.current
    var loading by remember { mutableStateOf(true) }
    var currentUrl by remember { mutableStateOf(url) }
    var usernameFound by remember { mutableStateOf(false) }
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
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f))
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onClose, modifier = Modifier.height(56.dp)) {
                Icon(Icons.Default.Close, contentDescription = null)
                Text(" 닫기", fontWeight = FontWeight.Bold, fontSize = 19.sp)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                Text(
                    guideText,
                    fontSize = 19.sp,
                    lineHeight = 26.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.9f)
                )
            }
            IconButton(onClick = { openUrl(context, currentUrl) }) {
                Icon(Icons.Default.OpenInBrowser, contentDescription = "외부 브라우저로 열기")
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
                while (!usernameFound) {
                    delay(1200)
                    val page = currentUrl
                    val isGithubAuthPage = page.contains("github.com/login") ||
                        page.contains("github.com/signup")
                    if (!isGithubAuthPage) continue
                    webView.evaluateJavascript(GITHUB_GOOGLE_LOGIN_JS) { result ->
                        val status = result?.trim()?.trim('"').orEmpty()
                        when (status) {
                            "clicked", "found" -> {
                                notFoundCount = 0
                                guideText = "구글 계정으로 로그인하세요."
                            }
                            "notfound" -> {
                                notFoundCount++
                                // 몇 번 찾아도 없으면 직접 누르라고 안내한다
                                if (notFoundCount >= 4) {
                                    guideText = "아래로 내려서 Google 버튼을 누르세요."
                                }
                            }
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
            if (t.indexOf(keywords[k]) >= 0) { setValue(fields[i], value); return; }
          }
        }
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
        fill(['allowed origin', 'origin'], $origin);
        fill(['redirect'], $redirect);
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
      }
      run();
      // SPA라 폼이 늦게 그려지는 경우를 위해 몇 번 더 시도
      var tries = 0;
      var timer = setInterval(function() {
        run();
        if (++tries >= 6) clearInterval(timer);
      }, 1200);
    })();
    """.trimIndent()
}

/**
 * GitHub Pages 설정 페이지에서 main 브랜치를 고르고 Save까지 자동으로 누르는 JS.
 * 사용자는 Branch/Save가 뭔지 몰라도 된다. best-effort이며,
 * 실패하면 위저드의 안내 문구가 폴백이다.
 */
fun githubPagesAutoJs(): String = """
(function() {
  if (window.__dlPagesDone) return;
  function fire(el) {
    el.dispatchEvent(new Event('input', {bubbles: true}));
    el.dispatchEvent(new Event('change', {bubbles: true}));
  }
  function clickSave() {
    var btns = document.querySelectorAll('button, input[type=submit]');
    for (var i = 0; i < btns.length; i++) {
      var t = (btns[i].innerText || btns[i].value || '').trim().toLowerCase();
      if (t === 'save' && !btns[i].disabled) {
        btns[i].click();
        window.__dlPagesDone = true;
        return true;
      }
    }
    return false;
  }
  function tryOnce() {
    if (window.__dlPagesDone) return true;
    // 1) 일반 <select> 브랜치 선택
    var selects = document.querySelectorAll('select');
    for (var i = 0; i < selects.length; i++) {
      var opts = selects[i].options;
      for (var j = 0; j < opts.length; j++) {
        if (opts[j].value === 'main' || opts[j].text.trim() === 'main') {
          if (selects[i].value !== opts[j].value) {
            selects[i].value = opts[j].value;
            fire(selects[i]);
          }
          setTimeout(clickSave, 600);
          return true;
        }
      }
    }
    // 2) 커스텀 드롭다운: "None" 버튼을 열어 main 항목 클릭
    var btns = document.querySelectorAll('button');
    for (var b = 0; b < btns.length; b++) {
      var bt = (btns[b].innerText || '').trim();
      if (bt === 'main') { setTimeout(clickSave, 600); return true; }
    }
    for (var c = 0; c < btns.length; c++) {
      var ct = (btns[c].innerText || '').trim();
      if (ct === 'None' || ct.indexOf('Branch') >= 0) {
        btns[c].click();
        setTimeout(function() {
          var items = document.querySelectorAll('button, [role=option], [role=menuitem], li, a');
          for (var k = 0; k < items.length; k++) {
            if ((items[k].innerText || '').trim() === 'main') {
              items[k].click();
              setTimeout(clickSave, 800);
              return;
            }
          }
        }, 700);
        return true;
      }
    }
    return false;
  }
  var tries = 0;
  var timer = setInterval(function() {
    if (tryOnce() || ++tries >= 8) clearInterval(timer);
  }, 1200);
  tryOnce();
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
  secret = afterLabel(/client\s*secret/i, /[A-Za-z0-9_\-]{20,}/);
  if (secret === id) secret = '';
  // 라벨로 못 찾으면 입력칸 값 중 코드처럼 생긴 것을 쓴다
  if (!secret) {
    for (var v = 0; v < values.length; v++) {
      var val = values[v];
      if (val !== id && /^[A-Za-z0-9_\-]{24,}$/.test(val) && !uuidRe.test(val)) {
        secret = val; break;
      }
    }
  }
  return JSON.stringify({id: id, secret: secret});
})();
""".trimIndent()
