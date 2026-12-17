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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
 * - 로그인/비밀번호는 사용자가 직접 입력하며 앱은 저장하지 않는다.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebGuideScreen(
    title: String,
    guide: String,
    url: String,
    autofillJs: String? = null,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    var loading by remember { mutableStateOf(true) }
    var currentUrl by remember { mutableStateOf(url) }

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
                    guide,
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
                        return false
                    }

                    override fun onPageStarted(view: WebView?, pageUrl: String?, favicon: Bitmap?) {
                        loading = true
                        if (pageUrl != null) currentUrl = pageUrl
                    }

                    override fun onPageFinished(view: WebView?, pageUrl: String?) {
                        loading = false
                        if (pageUrl != null) currentUrl = pageUrl
                        if (autofillJs != null && pageUrl != null &&
                            pageUrl.contains("developer.tesla.com")
                        ) {
                            view?.evaluateJavascript(autofillJs, null)
                        }
                    }
                }
                loadUrl(url)
            }
        }
        DisposableEffect(Unit) {
            onDispose { webView.destroy() }
        }
        AndroidView(factory = { webView }, modifier = Modifier.fillMaxSize())
        Spacer(Modifier.size(0.dp))
    }
}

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
      function run() {
        fill(['app name', 'application name', 'name'], $appName);
        fill(['description', 'purpose', '설명'], $description);
        fill(['allowed origin', 'origin'], $origin);
        fill(['redirect'], $redirect);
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
