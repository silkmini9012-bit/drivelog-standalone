package com.mini.drivelog.data

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * GitHub 웹 폼 제출을 페이지 내부 JS fetch로 실행한다 (주 경로).
 *
 * 앱 밖(OkHttp)에서 쿠키를 들고 POST하면 GitHub이 422로 거절하는 경우가
 * 있어, 로그인된 github.com 페이지를 숨은 WebView로 열고 그 안에서
 * 같은 출처(same-origin) fetch로 폼 페이지를 받아 CSRF 토큰을 꺼낸 뒤
 * FormData로 POST한다. 브라우저가 직접 보내는 요청이라 쿠키/헤더가
 * 실제 웹 UI와 똑같다.
 *
 * 사용자는 아무 버튼도 누르지 않는다. 성공 판정은 여기서 끝내지 않고
 * 호출한 쪽이 raw 내용 검증(GithubApi)으로 실제 반영을 확인한다.
 * 여기서 실패하면 OkHttp POST를 한 번 더 시도하고, 그래도 안 되면
 * 크롬(Custom Tab) 폴백 안내를 보여준다.
 */
object GithubJsApi {

    private const val BASE = "https://github.com"
    private const val TIMEOUT_MS = 30_000L

    /** 진단 문자열에서 토큰/세션으로 보이는 값을 지운다 (GithubWebApi와 같은 규칙). */
    private fun maskForDiagnostic(text: String): String {
        var masked = text
        masked = masked.replace(
            Regex("""(?i)(csrf-token["'][^>]*content=["'])[^"']+"""), "$1<hidden>"
        )
        masked = masked.replace(
            Regex("""(?i)(authenticity_token["'][^>]*value=["'])[^"']+"""), "$1<hidden>"
        )
        masked = masked.replace(
            Regex("""(?i)("(?:csrf|csrfToken|csrf_token|authenticity_token|token|session|cookie)"\s*:\s*")[^"]+"""),
            "$1<hidden>"
        )
        masked = masked.replace(
            Regex("""(?i)(data-csrf=["'])[^"']+"""), "$1<hidden>"
        )
        // 긴 hex/base64 덩어리(토큰·세션으로 보이는 값) 제거
        masked = masked.replace(Regex("""[0-9a-fA-F]{32,}"""), "<hidden>")
        masked = masked.replace(Regex("""[A-Za-z0-9+/=_-]{40,}"""), "<hidden>")
        return masked.replace(Regex("""\s+"""), " ").trim()
    }

    private fun encodePath(path: String): String =
        path.split('/').joinToString("/") { Uri.encode(it) }

    // ------------------------------------------------------------------
    // 저장소 만들기: GET /new 토큰 → POST /repositories
    // ------------------------------------------------------------------

    suspend fun createRepo(context: Context, username: String): GithubWebApi.Result {
        val repo = "$username.github.io"
        val result = runJs(
            context = context,
            baseUrl = "$BASE/",
            formUrl = "/new",
            postUrl = "/repositories",
            fields = linkedMapOf(
                "owner" to username,
                "repository[name]" to repo,
                "repository[visibility]" to "public",
                "repository[description]" to "",
                "repository[auto_init]" to "0",
                "repository[gitignore_template]" to "",
                "repository[license_template]" to ""
            ),
            needSha = false
        ) { path -> path == "/$username/$repo" || path == "/$username/$repo/" }
        // 이미 있으면 422. 실제 존재 확인으로 완료 처리한다.
        if (!result.success && result.detail.startsWith("422") &&
            GithubApi.repoCheck(username) == GithubApi.Check.DONE
        ) {
            return GithubWebApi.Result(true, "already-exists")
        }
        return result
    }

    // ------------------------------------------------------------------
    // 파일 만들기: GET /<user>/<repo>/new/main?filename=… 토큰
    //              → POST /<user>/<repo>/create/main/<path>
    // ------------------------------------------------------------------

    suspend fun createFile(
        context: Context,
        username: String,
        path: String,
        content: String
    ): GithubWebApi.Result {
        val repo = "$username.github.io"
        val result = runJs(
            context = context,
            baseUrl = "$BASE/$username/$repo",
            formUrl = "/$username/$repo/new/main?filename=${Uri.encode(path)}",
            postUrl = "/$username/$repo/create/main/${encodePath(path)}",
            fields = linkedMapOf(
                "filename" to path,
                "value" to content,
                "message" to "Create ${path.substringAfterLast('/')}",
                "description" to "",
                "commit_choice" to "direct",
                "target_branch" to "main",
                "quick_pull" to ""
            ),
            needSha = false
        ) { finalPath ->
            finalPath.contains("/blob/") || finalPath.contains("/tree/") ||
                finalPath == "/$username/$repo" || finalPath == "/$username/$repo/"
        }
        // 이미 있는 파일이면 내용 교체(update)로 이어서 시도한다.
        if (!result.success && result.detail.startsWith("422")) {
            return updateFile(context, username, path, content)
        }
        return result
    }

    // ------------------------------------------------------------------
    // 파일 내용 교체: GET /<user>/<repo>/edit/main/<path> 토큰+sha
    //                 → POST /<user>/<repo>/update/main/<path>
    // ------------------------------------------------------------------

    suspend fun updateFile(
        context: Context,
        username: String,
        path: String,
        content: String
    ): GithubWebApi.Result {
        val repo = "$username.github.io"
        return runJs(
            context = context,
            baseUrl = "$BASE/$username/$repo",
            formUrl = "/$username/$repo/edit/main/${encodePath(path)}",
            postUrl = "/$username/$repo/update/main/${encodePath(path)}",
            fields = linkedMapOf(
                "filename" to path,
                "value" to content,
                "message" to "Update ${path.substringAfterLast('/')}",
                "description" to "",
                "commit_choice" to "direct",
                "target_branch" to "main",
                "quick_pull" to ""
            ),
            needSha = true
        ) { finalPath ->
            finalPath.contains("/blob/") || finalPath.contains("/tree/") ||
                finalPath == "/$username/$repo" || finalPath == "/$username/$repo/"
        }
    }

    // ------------------------------------------------------------------
    // 숨은 WebView에서 JS 실행
    // ------------------------------------------------------------------

    private class Bridge(private val deferred: CompletableDeferred<String>) {
        @JavascriptInterface
        fun onResult(json: String) {
            deferred.complete(json)
        }
    }

    /**
     * baseUrl(github.com 페이지)을 숨은 WebView로 열고, 로드가 끝나면
     * fetch 스크립트를 주입한다. 결과는 JS 브리지로 받고 30초 타임아웃.
     * 성공 판정: HTTP 2xx + 최종 URL 경로가 successPath를 만족할 때만.
     * (fetch가 리다이렉트를 따라가므로 최종 URL이 파일/저장소 페이지면 성공,
     *  편집/새 파일 페이지로 돌아오면 실패다.)
     */
    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun runJs(
        context: Context,
        baseUrl: String,
        formUrl: String,
        postUrl: String,
        fields: Map<String, String>,
        needSha: Boolean,
        successPath: (String) -> Boolean
    ): GithubWebApi.Result = withContext(Dispatchers.Main) {
        val deferred = CompletableDeferred<String>()
        var injected = false
        val webView = WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString = ChromeUserAgent.get(context)
            @Suppress("DEPRECATION")
            settings.databaseEnabled = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            addJavascriptInterface(Bridge(deferred), "DriveLogBridge")
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, pageUrl: String?) {
                    if (injected || view == null || pageUrl == null) return
                    val uri = runCatching { Uri.parse(pageUrl) }.getOrNull() ?: return
                    if (uri.host != "github.com") return
                    if (uri.path == "/login" || uri.path == "/signup") {
                        deferred.complete(
                            JSONObject()
                                .put("status", 0)
                                .put("detail", "login-required")
                                .toString()
                        )
                        return
                    }
                    injected = true
                    view.evaluateJavascript(
                        buildScript(formUrl, postUrl, fields, needSha),
                        null
                    )
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    if (request?.isForMainFrame == true && !injected) {
                        deferred.complete(
                            JSONObject()
                                .put("status", 0)
                                .put("detail", "page-load-failed")
                                .toString()
                        )
                    }
                }
            }
        }
        try {
            CookieManager.getInstance().flush()
            webView.loadUrl(baseUrl)
            val raw = withTimeoutOrNull(TIMEOUT_MS) { deferred.await() }
                ?: return@withContext GithubWebApi.Result(false, "js-timeout")
            parseResult(raw, successPath)
        } catch (e: Exception) {
            GithubWebApi.Result(false, "js-error-${e.javaClass.simpleName}")
        } finally {
            webView.stopLoading()
            webView.removeJavascriptInterface("DriveLogBridge")
            webView.destroy()
        }
    }

    private fun parseResult(
        raw: String,
        successPath: (String) -> Boolean
    ): GithubWebApi.Result {
        val obj = runCatching { JSONObject(raw) }.getOrNull()
            ?: return GithubWebApi.Result(false, "js-bad-result")
        val detail = obj.optString("detail").trim()
        if (detail.isNotEmpty()) {
            // csrf-missing / sha-missing / login-required 등
            return GithubWebApi.Result(false, maskForDiagnostic(detail))
        }
        val status = obj.optInt("status", 0)
        val finalUrl = obj.optString("url")
        val finalPath = runCatching { Uri.parse(finalUrl).path.orEmpty() }
            .getOrDefault("")
        if (finalPath == "/login" || finalPath == "/signup" ||
            finalPath.startsWith("/login/")
        ) {
            return GithubWebApi.Result(false, "login-required")
        }
        if (status in 200..299 && successPath(finalPath)) {
            return GithubWebApi.Result(true, "$status ok")
        }
        val title = obj.optString("title").trim()
        val error = obj.optString("error").trim()
        val summary = listOf(title, error)
            .filter { it.isNotEmpty() }
            .joinToString(" — ")
            .ifEmpty { finalPath }
        return GithubWebApi.Result(
            false,
            maskForDiagnostic("$status $summary").take(220)
        )
    }

    /**
     * 같은 출처 fetch 스크립트.
     * 1) 폼 페이지 HTML을 받아 CSRF 토큰 추출
     *    (meta csrf-token / authenticity_token input / 임베디드 JSON)
     * 2) update면 같은 HTML에서 파일 sha도 추출
     * 3) FormData로 POST (X-CSRF-Token, X-Requested-With 헤더)
     * 4) status/최종 URL/오류 제목을 브리지로 반환
     */
    private fun buildScript(
        formUrl: String,
        postUrl: String,
        fields: Map<String, String>,
        needSha: Boolean
    ): String {
        val config = JSONObject()
            .put("formUrl", formUrl)
            .put("postUrl", postUrl)
            .put("needSha", needSha)
            .put("fields", JSONObject(fields as Map<*, *>))
        return """
        (function() {
          var cfg = $config;
          function done(obj) {
            try { DriveLogBridge.onResult(JSON.stringify(obj)); } catch (e) {}
          }
          function csrfFrom(html) {
            var patterns = [
              /<meta[^>]*name=["']csrf-token["'][^>]*content=["']([^"']+)["']/i,
              /<meta[^>]*content=["']([^"']+)["'][^>]*name=["']csrf-token["']/i,
              /"(?:csrfToken|csrf_token)"\s*:\s*"([^"]+)"/,
              /<input[^>]*name=["']authenticity_token["'][^>]*value=["']([^"']+)["']/i,
              /<input[^>]*value=["']([^"']+)["'][^>]*name=["']authenticity_token["']/i,
              /data-csrf=["']([^"']+)["']/i
            ];
            for (var i = 0; i < patterns.length; i++) {
              var m = html.match(patterns[i]);
              if (m) return m[1];
            }
            var meta = document.querySelector('meta[name="csrf-token"]');
            return meta ? meta.getAttribute('content') : null;
          }
          function shaFrom(html) {
            var patterns = [
              /name=["']sha["'][^>]*value=["']([0-9a-f]{40})["']/,
              /value=["']([0-9a-f]{40})["'][^>]*name=["']sha["']/,
              /"oid"\s*:\s*"([0-9a-f]{40})"/,
              /"currentOid"\s*:\s*"([0-9a-f]{40})"/,
              /[?&]sha=([0-9a-f]{40})/
            ];
            for (var i = 0; i < patterns.length; i++) {
              var m = html.match(patterns[i]);
              if (m) return m[1];
            }
            return null;
          }
          function textOf(html, re) {
            var m = html.match(re);
            if (!m) return '';
            var d = document.createElement('div');
            d.innerHTML = m[1];
            return (d.textContent || '').replace(/\s+/g, ' ').trim();
          }
          (async function() {
            try {
              var formRes = await fetch(cfg.formUrl, {
                credentials: 'same-origin',
                headers: { 'Accept': 'text/html' }
              });
              var formUrlFinal = formRes.url || '';
              if (/\/login(\/|${'$'}|\?)/.test(formUrlFinal) ||
                  /\/signup(\/|${'$'}|\?)/.test(formUrlFinal)) {
                done({ status: 0, detail: 'login-required' });
                return;
              }
              var html = await formRes.text();
              var csrf = csrfFrom(html);
              if (!csrf) {
                done({ status: 0, detail: 'csrf-missing:' + cfg.formUrl });
                return;
              }
              var fd = new FormData();
              fd.append('authenticity_token', csrf);
              Object.keys(cfg.fields).forEach(function(k) {
                fd.append(k, cfg.fields[k]);
              });
              if (cfg.needSha) {
                var sha = shaFrom(html);
                if (!sha) {
                  done({ status: 0, detail: 'sha-missing' });
                  return;
                }
                fd.append('sha', sha);
              }
              var res = await fetch(cfg.postUrl, {
                method: 'POST',
                credentials: 'same-origin',
                headers: {
                  'X-CSRF-Token': csrf,
                  'X-Requested-With': 'XMLHttpRequest'
                },
                body: fd
              });
              var body = '';
              try { body = await res.text(); } catch (e) {}
              done({
                status: res.status,
                url: res.url || '',
                title: textOf(body, /<title[^>]*>([\s\S]*?)<\/title>/i),
                error: textOf(body,
                  /class=["'][^"']*(?:flash|error)[^"']*["'][^>]*>([\s\S]*?)<\/(?:div|p|span|li)>/i)
              });
            } catch (e) {
              done({ status: 0, detail: 'js-fetch-error:' + (e && e.message ? e.message : e) });
            }
          })();
        })();
        """.trimIndent()
    }
}
