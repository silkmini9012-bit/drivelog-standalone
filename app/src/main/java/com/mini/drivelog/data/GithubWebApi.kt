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

    private fun parseCsrf(html: String): String? =
        CSRF_META.find(html)?.groupValues?.get(1)
            ?: CSRF_META_REVERSED.find(html)?.groupValues?.get(1)
            ?: AUTH_TOKEN_INPUT.find(html)?.groupValues?.get(1)
            ?: AUTH_TOKEN_INPUT_REVERSED.find(html)?.groupValues?.get(1)

    /** 페이지를 받아 CSRF 토큰을 꺼낸다. 로그인으로 튕기면 null. */
    private fun fetchCsrf(context: Context, pageUrl: String): String? {
        val page = get(context, pageUrl)
        if (page.code != 200) return null
        return parseCsrf(page.body)
    }

    private fun encodePath(path: String): String =
        path.split('/').joinToString("/") { Uri.encode(it) }

    // ------------------------------------------------------------------
    // 저장소 만들기: POST /repositories
    // ------------------------------------------------------------------

    suspend fun createRepo(context: Context, username: String): Result =
        withContext(Dispatchers.IO) {
            val repo = "$username.github.io"
            runCatching {
                val formUrl = "$BASE/new?name=${Uri.encode(repo)}&visibility=public"
                val csrf = fetchCsrf(context, formUrl)
                    ?: return@runCatching Result(false, "csrf-missing")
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
                    else -> Result(false, "http-${page.code}")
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
            val formUrl = "$BASE/$username/$repo/new/main?filename=${Uri.encode(path)}"
            val csrf = fetchCsrf(context, formUrl)
                ?: return@runCatching Result(false, "csrf-missing")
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
            when {
                isLoginRedirect(page.location) ->
                    Result(false, "login-required")
                page.code in 301..308 ->
                    Result(true, "created")
                // 이미 있는 파일이면 422. 내용 교체(update)로 이어서 시도한다.
                page.code == 422 ->
                    updateFileInternal(context, username, path, content)
                else -> Result(false, "http-${page.code}")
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

    private fun updateFileInternal(
        context: Context,
        username: String,
        path: String,
        content: String
    ): Result {
        val repo = "$username.github.io"
        val editUrl = "$BASE/$username/$repo/edit/main/${encodePath(path)}"
        val page = get(context, editUrl)
        if (page.code != 200) return Result(false, "edit-http-${page.code}")
        val csrf = parseCsrf(page.body) ?: return Result(false, "csrf-missing")
        val sha = SHA_PATTERNS.firstNotNullOfOrNull { pattern ->
            pattern.find(page.body)?.groupValues?.get(1)
        } ?: return Result(false, "sha-missing")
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
        return when {
            isLoginRedirect(result.location) -> Result(false, "login-required")
            result.code in 301..308 -> Result(true, "updated")
            else -> Result(false, "http-${result.code}")
        }
    }
}
