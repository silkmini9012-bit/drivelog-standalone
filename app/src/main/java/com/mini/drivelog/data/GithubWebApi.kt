package com.mini.drivelog.data

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * GitHub 웹 화면의 버튼을 누르는 대신, 로그인된 WebView 쿠키로
 * 웹 폼과 똑같은 POST를 앱이 직접 보낸다.
 *
 * 실기기에서 JS 합성 클릭과 네이티브 터치 주입 모두 GitHub
 * "Commit changes" 버튼을 활성화하지 못해 이 방식으로 바꿨다.
 * 사용자는 GitHub 로그인(본인 인증)만 하고, 저장소/파일 단계는
 * 웹 화면 없이 조용히 처리된다.
 *
 * 성공 판정은 여기서 끝내지 않는다. 호출한 쪽이 기존 raw 내용
 * 검증(GithubApi)으로 실제 반영을 확인한 뒤에만 다음 단계로 간다.
 * 여기서 실패하면(403/422/로그인으로 튕김 등) 기존 WebView 흐름으로
 * 폴백한다.
 */
object GithubWebApi {

    data class Result(val success: Boolean, val detail: String)

    // 리다이렉트를 직접 봐야 로그인으로 튕겼는지/어디로 갔는지 알 수 있다.
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private const val BASE = "https://github.com"

    // ------------------------------------------------------------------
    // 쿠키 / 공통 요청
    // ------------------------------------------------------------------

    /** WebView 로그인 쿠키를 읽는다. 로그인 직후에는 flush가 먼저다. */
    private fun cookieHeader(): String {
        val manager = CookieManager.getInstance()
        manager.flush()
        return manager.getCookie(BASE).orEmpty()
    }

    /** 응답 Set-Cookie를 CookieManager에 되돌려 넣어 세션을 최신으로 유지한다. */
    private fun storeCookies(response: Response) {
        val manager = CookieManager.getInstance()
        response.headers("Set-Cookie").forEach { header ->
            manager.setCookie(BASE, header)
        }
        manager.flush()
    }

    private fun userAgent(context: Context): String =
        runCatching { WebSettings.getDefaultUserAgent(context) }
            .getOrDefault("Mozilla/5.0 (Linux; Android) AppleWebKit/537.36")

    private fun requestBuilder(context: Context, url: String): Request.Builder =
        Request.Builder()
            .url(url)
            .header("User-Agent", userAgent(context))
            .header("Accept", "text/html,application/xhtml+xml")
            .header("Accept-Language", "ko-KR,ko;q=0.9,en;q=0.8")
            .apply {
                val cookies = cookieHeader()
                if (cookies.isNotEmpty()) header("Cookie", cookies)
            }

    private class Page(val code: Int, val location: String?, val body: String)

    /** GET. 리다이렉트는 최대 5회까지 직접 따라가며 쿠키를 갱신한다. */
    private fun get(context: Context, url: String): Page {
        var current = url
        repeat(6) {
            client.newCall(requestBuilder(context, current).get().build())
                .execute().use { response ->
                    storeCookies(response)
                    val location = response.header("Location")
                    if (response.code in 301..308 && location != null) {
                        current = absolute(location)
                        return@use
                    }
                    return Page(response.code, location, response.body?.string().orEmpty())
                }
        }
        return Page(0, current, "")
    }

    /** 폼 POST. 리다이렉트는 따라가지 않고 Location을 그대로 돌려준다. */
    private fun postForm(
        context: Context,
        url: String,
        referer: String,
        csrf: String,
        fields: List<Pair<String, String>>
    ): Page {
        val form = FormBody.Builder().apply {
            fields.forEach { (name, value) -> add(name, value) }
        }.build()
        val request = requestBuilder(context, url)
            .header("Referer", referer)
            .header("Origin", BASE)
            .header("X-CSRF-Token", csrf)
            .header("X-Requested-With", "XMLHttpRequest")
            .post(form)
            .build()
        return client.newCall(request).execute().use { response ->
            storeCookies(response)
            Page(
                response.code,
                response.header("Location"),
                response.body?.string().orEmpty()
            )
        }
    }

    private fun absolute(location: String): String =
        if (location.startsWith("http")) location else BASE + location

    private fun isLoginRedirect(location: String?): Boolean {
        if (location == null) return false
        val path = runCatching { Uri.parse(absolute(location)).path.orEmpty() }
            .getOrDefault("")
        return path == "/login" || path == "/signup" || path.startsWith("/login/")
    }

    /**
     * 실패 진단용 응답 요약. 스크린샷으로 원인을 볼 수 있게 상태 코드와
     * 본문 앞부분을 남기되, 토큰/쿠키 같은 비밀 값은 절대 보여주지 않는다.
     */
    /** 토큰/세션으로 보이는 값을 진단 문자열에서 지운다. */
    private fun maskSecrets(text: String): String {
        var masked = text
        // CSRF/인증 토큰 값 제거 (meta, input, JSON 형태 모두)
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
        return masked
    }

    private fun snippet(body: String): String =
        maskSecrets(body).replace(Regex("""\s+"""), " ").trim().take(200)

    private fun cleanHtmlText(html: String): String =
        maskSecrets(html)
            .replace(Regex("""<[^>]+>"""), " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

    private val TITLE_PATTERN = Regex(
        """<title[^>]*>(.*?)</title>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    // flash/error 계열 클래스가 붙은 요소의 안쪽 텍스트
    private val ERROR_TEXT_PATTERN = Regex(
        """class=["'][^"']*(?:flash|error)[^"']*["'][^>]*>(.*?)</(?:div|p|span|li)>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    /**
     * 실패 진단용 응답 요약. 원본 HTML 머리말 대신 <title>과
     * flash/error 문구만 뽑아 스크린샷에서 거절 이유가 바로 보이게 한다.
     * 둘 다 없으면 기존처럼 본문 앞부분을 남긴다. 비밀 값은 지운다.
     */
    private fun failure(page: Page): Result {
        val title = TITLE_PATTERN.find(page.body)
            ?.groupValues?.get(1)?.let { cleanHtmlText(it) }.orEmpty()
        val errorText = ERROR_TEXT_PATTERN.findAll(page.body)
            .map { cleanHtmlText(it.groupValues[1]) }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(" / ")
        val detail = listOf(title, errorText)
            .filter { it.isNotEmpty() }
            .joinToString(" — ")
            .ifEmpty { snippet(page.body) }
        return Result(false, "${page.code} $detail".trim().take(220))
    }

    // ------------------------------------------------------------------
    // CSRF 토큰 파싱
    // ------------------------------------------------------------------

    private val CSRF_META = Regex(
        """<meta[^>]*name=["']csrf-token["'][^>]*content=["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val CSRF_META_REVERSED = Regex(
        """<meta[^>]*content=["']([^"']+)["'][^>]*name=["']csrf-token["']""",
        RegexOption.IGNORE_CASE
    )
    private val AUTH_TOKEN_INPUT = Regex(
        """<input[^>]*name=["']authenticity_token["'][^>]*value=["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val AUTH_TOKEN_INPUT_REVERSED = Regex(
        """<input[^>]*value=["']([^"']+)["'][^>]*name=["']authenticity_token["']""",
        RegexOption.IGNORE_CASE
    )
    // React 페이지 임베디드 JSON 형태: "csrfToken":"X" / "csrf_token":"X"
    private val CSRF_JSON = Regex(
        """"(?:csrfToken|csrf_token)"\s*:\s*"([^"]+)""""
    )
    private val CSRF_DATA_ATTR = Regex(
        """data-csrf=["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )

    private fun parseCsrf(html: String): String? =
        CSRF_META.find(html)?.groupValues?.get(1)
            ?: CSRF_META_REVERSED.find(html)?.groupValues?.get(1)
            ?: CSRF_JSON.find(html)?.groupValues?.get(1)
            ?: AUTH_TOKEN_INPUT.find(html)?.groupValues?.get(1)
            ?: AUTH_TOKEN_INPUT_REVERSED.find(html)?.groupValues?.get(1)
            ?: CSRF_DATA_ATTR.find(html)?.groupValues?.get(1)

    /**
     * GitHub authenticity 토큰은 폼/액션 단위로 묶여 있다(scope).
     * 다른 페이지(저장소 첫 화면 등)에서 받은 토큰을 재사용하면
     * create/update POST가 422로 거절된다. 그래서 토큰은 캐시하지 않고,
     * 매번 제출할 폼 페이지 그 자체에서만 꺼낸다.
     */
    private class FormPage(val page: Page, val csrf: String?)

    /** 폼 페이지를 받아 그 페이지의 CSRF 토큰만 꺼낸다. */
    private fun fetchFormPage(context: Context, formUrl: String): FormPage {
        val page = get(context, formUrl)
        val csrf = if (page.code == 200) parseCsrf(page.body) else null
        return FormPage(page, csrf)
    }

    /** 토큰을 못 찾았을 때 어느 폼 페이지였는지 진단에 남긴다. */
    private fun csrfMissing(formUrl: String): Result =
        Result(false, "csrf-missing:${formUrl.removePrefix(BASE)}")

    private fun encodePath(path: String): String =
        path.split('/').joinToString("/") { Uri.encode(it) }

    // ------------------------------------------------------------------
    // 저장소 만들기: POST /repositories
    // ------------------------------------------------------------------

    suspend fun createRepo(context: Context, username: String): Result =
        withContext(Dispatchers.IO) {
            val repo = "$username.github.io"
            runCatching {
                // 토큰은 저장소 만들기 폼 페이지(/new)에서만 꺼낸다.
                val formUrl = "$BASE/new"
                val csrf = fetchFormPage(context, formUrl).csrf
                    ?: return@runCatching csrfMissing(formUrl)
                val page = postForm(
                    context = context,
                    url = "$BASE/repositories",
                    referer = formUrl,
                    csrf = csrf,
                    fields = listOf(
                        "authenticity_token" to csrf,
                        "owner" to username,
                        "repository[name]" to repo,
                        "repository[visibility]" to "public",
                        "repository[description]" to "",
                        "repository[auto_init]" to "0",
                        "repository[gitignore_template]" to "",
                        "repository[license_template]" to ""
                    )
                )
                when {
                    isLoginRedirect(page.location) ->
                        Result(false, "login-required")
                    page.code in 301..308 &&
                        page.location?.contains("/$username/$repo") == true ->
                        Result(true, "created")
                    // 이미 있으면 422. 실제 존재 확인으로 완료 처리한다.
                    page.code == 422 &&
                        GithubApi.repoCheck(username) == GithubApi.Check.DONE ->
                        Result(true, "already-exists")
                    else -> failure(page)
                }
            }.getOrElse { Result(false, "error-${it.javaClass.simpleName}") }
        }

    // ------------------------------------------------------------------
    // 파일 만들기: POST /<user>/<repo>/create/main/<path>
    // ------------------------------------------------------------------

    suspend fun createFile(
        context: Context,
        username: String,
        path: String,
        content: String
    ): Result = withContext(Dispatchers.IO) {
        val repo = "$username.github.io"
        runCatching {
            // 토큰은 새 파일 폼 페이지에서만 꺼낸다.
            val formUrl = "$BASE/$username/$repo/new/main?filename=${Uri.encode(path)}"
            val csrf = fetchFormPage(context, formUrl).csrf
                ?: return@runCatching csrfMissing(formUrl)
            val page = postForm(
                context = context,
                url = "$BASE/$username/$repo/create/main/${encodePath(path)}",
                referer = formUrl,
                csrf = csrf,
                fields = listOf(
                    "authenticity_token" to csrf,
                    "filename" to path,
                    "value" to content,
                    "message" to "Create ${path.substringAfterLast('/')}",
                    "description" to "",
                    "commit_choice" to "direct",
                    "target_branch" to "main",
                    "quick_pull" to ""
                )
            )
            val locationPath = page.location?.let {
                runCatching { Uri.parse(absolute(it)).path.orEmpty() }.getOrDefault("")
            }.orEmpty()
            when {
                isLoginRedirect(page.location) ->
                    Result(false, "login-required")
                // 생성 성공 시 파일 페이지(/blob/)나 저장소 첫 화면으로 튕긴다
                page.code in 301..308 &&
                    (locationPath.contains("/blob/") ||
                        locationPath.contains("/tree/") ||
                        locationPath == "/$username/$repo" ||
                        locationPath == "/$username/$repo/") ->
                    Result(true, "${page.code} created")
                // 이미 있는 파일이면 422. 내용 교체(update)로 이어서 시도한다.
                page.code == 422 ->
                    updateFileInternal(context, username, path, content)
                else -> failure(page)
            }
        }.getOrElse { Result(false, "error-${it.javaClass.simpleName}") }
    }

    // ------------------------------------------------------------------
    // 파일 내용 교체: POST /<user>/<repo>/update/main/<path>
    // ------------------------------------------------------------------

    suspend fun updateFile(
        context: Context,
        username: String,
        path: String,
        content: String
    ): Result = withContext(Dispatchers.IO) {
        runCatching { updateFileInternal(context, username, path, content) }
            .getOrElse { Result(false, "error-${it.javaClass.simpleName}") }
    }

    private val SHA_PATTERNS = listOf(
        Regex("""name=["']sha["'][^>]*value=["']([0-9a-f]{40})["']"""),
        Regex("""value=["']([0-9a-f]{40})["'][^>]*name=["']sha["']"""),
        Regex(""""oid"\s*:\s*"([0-9a-f]{40})""""),
        Regex(""""currentOid"\s*:\s*"([0-9a-f]{40})""""),
        Regex("""[?&]sha=([0-9a-f]{40})""")
    )

    /**
     * 현재 파일 sha를 인증 없는 GitHub API로 가져온다.
     * 편집 페이지 HTML 파싱보다 확실하다 (React 페이지라 sha가 HTML에
     * 없을 수 있다). 실패하면 null을 돌려 HTML 파싱 폴백을 쓰게 한다.
     */
    // API 제한(시간당 60회)에 걸려도 마지막으로 본 sha로 시도할 수 있게 남긴다.
    private val shaCache = mutableMapOf<String, String>()

    private fun fetchFileShaViaApi(username: String, path: String): String? {
        val repo = "$username.github.io"
        val url = "https://api.github.com/repos/${Uri.encode(username)}/" +
            "${Uri.encode(repo)}/contents/${encodePath(path)}?ref=main"
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "DriveLog-standalone")
            .build()
        val fetched = runCatching {
            client.newCall(request).execute().use { response ->
                if (response.code != 200) return@use null
                val sha = JSONObject(response.body?.string().orEmpty())
                    .optString("sha").trim()
                sha.takeIf { it.matches(Regex("[0-9a-f]{40}")) }
            }
        }.getOrNull()
        if (fetched != null) shaCache["$username/$path"] = fetched
        return fetched ?: shaCache["$username/$path"]
    }

    private fun updateFileInternal(
        context: Context,
        username: String,
        path: String,
        content: String
    ): Result {
        val repo = "$username.github.io"
        val editUrl = "$BASE/$username/$repo/edit/main/${encodePath(path)}"
        var lastFailure = Result(false, "update-not-tried")
        // 422면 토큰/sha가 낡았을 수 있어 편집 페이지를 다시 받아 재시도한다.
        repeat(2) { attempt ->
            // 토큰은 편집 폼 페이지 그 자체에서만 꺼낸다 (캐시/타 페이지 금지).
            val form = fetchFormPage(context, editUrl)
            val page = form.page
            if (page.code != 200) {
                return failure(page)
            }
            val csrf = form.csrf ?: return csrfMissing(editUrl)
            // sha는 API를 우선하고, 안 되면 편집 페이지 HTML에서 찾는다.
            val sha = fetchFileShaViaApi(username, path)
                ?: SHA_PATTERNS.firstNotNullOfOrNull { pattern ->
                    pattern.find(page.body)?.groupValues?.get(1)
                }
                ?: return Result(false, "sha-missing")
            val result = postForm(
                context = context,
                url = "$BASE/$username/$repo/update/main/${encodePath(path)}",
                referer = editUrl,
                csrf = csrf,
                fields = listOf(
                    "authenticity_token" to csrf,
                    "filename" to path,
                    "value" to content,
                    "message" to "Update ${path.substringAfterLast('/')}",
                    "description" to "",
                    "sha" to sha,
                    "commit_choice" to "direct",
                    "target_branch" to "main",
                    "quick_pull" to ""
                )
            )
            when {
                isLoginRedirect(result.location) ->
                    return Result(false, "login-required")
                result.code in 301..308 ->
                    return Result(true, "${result.code} updated")
                result.code == 422 && attempt == 0 ->
                    lastFailure = failure(result) // 새로 받아 재시도
                else -> return failure(result)
            }
        }
        return lastFailure
    }
}
