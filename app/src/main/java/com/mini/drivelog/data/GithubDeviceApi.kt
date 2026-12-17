package com.mini.drivelog.data

import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * GitHub OAuth Device Flow + REST API 자동화.
 *
 * 사용자는 크롬(Custom Tab)에서 구글 로그인하고 짧은 코드만 입력하면,
 * 이후 저장소 만들기/파일 올리기/Pages 켜기는 앱이 API 토큰으로
 * 전부 자동으로 한다. 인앱 WebView에서 Commit 버튼이 눌리지 않던
 * 문제를 우회하는 주 경로다.
 *
 * 토큰은 암호화 저장소(Prefs.githubToken)에만 두고 절대 로그/진단에
 * 남기지 않는다. 진단 문자열에는 상태 코드와 GitHub 오류 문구만 넣는다.
 */
object GithubDeviceApi {

    // TODO: GitHub OAuth App을 만들고 Device Flow를 켠 뒤 client_id를 넣는다.
    const val CLIENT_ID = "Ov23liouYy98X4KpS9CX"

    private const val SCOPE = "repo"
    private const val API = "https://api.github.com"

    val isConfigured: Boolean
        get() = CLIENT_ID.isNotBlank()

    fun hasToken(): Boolean = Prefs.githubToken.isNotBlank()

    data class DeviceCode(
        val deviceCode: String,
        val userCode: String,
        val verificationUri: String,
        val intervalSec: Long,
        val expiresInSec: Long
    )

    data class DeviceCodeResult(
        val code: DeviceCode?,
        val detail: String
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    // ------------------------------------------------------------------
    // Device Flow
    // ------------------------------------------------------------------

    /** POST /login/device/code — 사용자에게 보여줄 짧은 코드를 받는다. */
    suspend fun requestDeviceCode(): DeviceCodeResult = withContext(Dispatchers.IO) {
        if (!isConfigured) {
            return@withContext DeviceCodeResult(null, "client-id-missing")
        }
        runCatching {
            val body = FormBody.Builder()
                .add("client_id", CLIENT_ID)
                .add("scope", SCOPE)
                .build()
            val request = Request.Builder()
                .url("https://github.com/login/device/code")
                .header("Accept", "application/json")
                .post(body)
                .build()
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                val obj = runCatching { JSONObject(text) }.getOrNull()
                val deviceCode = obj?.optString("device_code").orEmpty()
                val userCode = obj?.optString("user_code").orEmpty()
                if (response.isSuccessful && deviceCode.isNotEmpty() &&
                    userCode.isNotEmpty()
                ) {
                    DeviceCodeResult(
                        DeviceCode(
                            deviceCode = deviceCode,
                            userCode = userCode,
                            verificationUri = obj?.optString("verification_uri")
                                ?.takeIf { it.isNotBlank() }
                                ?: "https://github.com/login/device",
                            intervalSec = obj?.optLong("interval", 5L)
                                ?.coerceAtLeast(1L) ?: 5L,
                            expiresInSec = obj?.optLong("expires_in", 900L)
                                ?.coerceAtLeast(60L) ?: 900L
                        ),
                        "ok"
                    )
                } else {
                    DeviceCodeResult(null, failureDetail(response.code, obj))
                }
            }
        }.getOrElse {
            DeviceCodeResult(null, "error-${it.javaClass.simpleName}")
        }
    }

    /**
     * POST /login/oauth/access_token 폴링.
     * authorization_pending이면 interval만큼 기다리고, slow_down이면
     * 간격을 5초 늘린다. 성공하면 토큰을 암호화 저장하고
     * GET /user로 사용자 이름까지 알아낸다.
     */
    suspend fun pollForToken(code: DeviceCode): GithubWebApi.Result {
        var intervalMs = code.intervalSec * 1000L
        val deadline = System.currentTimeMillis() + code.expiresInSec * 1000L
        while (System.currentTimeMillis() < deadline) {
            delay(intervalMs)
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val body = FormBody.Builder()
                        .add("client_id", CLIENT_ID)
                        .add("device_code", code.deviceCode)
                        .add(
                            "grant_type",
                            "urn:ietf:params:oauth:grant-type:device_code"
                        )
                        .build()
                    val request = Request.Builder()
                        .url("https://github.com/login/oauth/access_token")
                        .header("Accept", "application/json")
                        .post(body)
                        .build()
                    client.newCall(request).execute().use { response ->
                        val text = response.body?.string().orEmpty()
                        val obj = runCatching { JSONObject(text) }.getOrNull()
                        val token = obj?.optString("access_token").orEmpty()
                        val error = obj?.optString("error").orEmpty()
                        when {
                            token.isNotEmpty() -> PollOutcome.Token(token)
                            error == "authorization_pending" -> PollOutcome.Pending
                            error == "slow_down" -> PollOutcome.SlowDown
                            error == "expired_token" -> PollOutcome.Done(
                                GithubWebApi.Result(false, "expired")
                            )
                            error == "access_denied" -> PollOutcome.Done(
                                GithubWebApi.Result(false, "denied")
                            )
                            else -> PollOutcome.Done(
                                GithubWebApi.Result(
                                    false, failureDetail(response.code, obj)
                                )
                            )
                        }
                    }
                }.getOrElse {
                    // 일시적 네트워크 오류는 만료 전까지 계속 시도한다
                    PollOutcome.Pending
                }
            }
            when (result) {
                is PollOutcome.Token -> {
                    Prefs.githubToken = result.token
                    val name = fetchUsername()
                    return if (name.isNotEmpty()) {
                        GithubWebApi.Result(true, "ok")
                    } else {
                        GithubWebApi.Result(false, "username-missing")
                    }
                }
                PollOutcome.Pending -> Unit
                PollOutcome.SlowDown -> intervalMs += 5_000L
                is PollOutcome.Done -> return result.result
            }
        }
        return GithubWebApi.Result(false, "expired")
    }

    private sealed interface PollOutcome {
        data class Token(val token: String) : PollOutcome
        data object Pending : PollOutcome
        data object SlowDown : PollOutcome
        data class Done(val result: GithubWebApi.Result) : PollOutcome
    }

    // ------------------------------------------------------------------
    // REST API (토큰 사용)
    // ------------------------------------------------------------------

    /** GET /user — 로그인한 사용자 이름을 알아내 저장한다. 실패하면 "". */
    suspend fun fetchUsername(): String = withContext(Dispatchers.IO) {
        if (!hasToken()) return@withContext ""
        runCatching {
            val request = apiRequest("$API/user").get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use ""
                val obj = runCatching {
                    JSONObject(response.body?.string().orEmpty())
                }.getOrNull()
                val login = obj?.optString("login").orEmpty().trim().lowercase()
                if (login.isNotEmpty()) {
                    Prefs.githubUsername = login
                    Prefs.domain = "$login.github.io"
                }
                login
            }
        }.getOrDefault("")
    }

    /** 저장소가 없으면 POST /user/repos로 만든다 (auto_init). */
    suspend fun ensureRepo(username: String): GithubWebApi.Result =
        withContext(Dispatchers.IO) {
            if (!hasToken()) {
                return@withContext GithubWebApi.Result(false, "no-token")
            }
            val user = username.trim().lowercase()
            val repo = "$user.github.io"
            runCatching {
                // 이미 있으면 그대로 완료
                val check = apiRequest(
                    "$API/repos/${Uri.encode(user)}/${Uri.encode(repo)}"
                ).get().build()
                client.newCall(check).execute().use { response ->
                    if (response.code == 200) {
                        return@withContext GithubWebApi.Result(true, "200 exists")
                    }
                }
                val payload = JSONObject()
                    .put("name", repo)
                    .put("private", false)
                    .put("auto_init", true)
                    .toString()
                val create = apiRequest("$API/user/repos")
                    .post(payload.toRequestBody(jsonType))
                    .build()
                client.newCall(create).execute().use { response ->
                    val obj = runCatching {
                        JSONObject(response.body?.string().orEmpty())
                    }.getOrNull()
                    when (response.code) {
                        201 -> GithubWebApi.Result(true, "201 created")
                        // 422 = 이미 있음 등. 실제로 있는지 다시 확인한다
                        422 -> {
                            val again = apiRequest(
                                "$API/repos/${Uri.encode(user)}/${Uri.encode(repo)}"
                            ).get().build()
                            val exists = client.newCall(again).execute()
                                .use { it.code == 200 }
                            if (exists) {
                                GithubWebApi.Result(true, "422 exists")
                            } else {
                                GithubWebApi.Result(
                                    false, failureDetail(response.code, obj)
                                )
                            }
                        }
                        else -> GithubWebApi.Result(
                            false, failureDetail(response.code, obj)
                        )
                    }
                }
            }.getOrElse {
                GithubWebApi.Result(false, "error-${it.javaClass.simpleName}")
            }
        }

    /**
     * PUT /repos/<user>/<repo>/contents/<path> — 파일 생성/교체.
     * 기존 파일이면 GET contents로 sha를 받아 함께 보낸다.
     */
    suspend fun putFile(
        username: String,
        path: String,
        content: String,
        message: String = "Add $path via DriveLog"
    ): GithubWebApi.Result = withContext(Dispatchers.IO) {
        if (!hasToken()) {
            return@withContext GithubWebApi.Result(false, "no-token")
        }
        val user = username.trim().lowercase()
        val repo = "$user.github.io"
        val encodedPath = path.split('/').joinToString("/") { Uri.encode(it) }
        val url = "$API/repos/${Uri.encode(user)}/${Uri.encode(repo)}" +
            "/contents/$encodedPath"
        runCatching {
            // 기존 파일 sha (없으면 404 → sha 없이 생성)
            var sha = ""
            val get = apiRequest("$url?ref=main").get().build()
            client.newCall(get).execute().use { response ->
                if (response.code == 200) {
                    val obj = runCatching {
                        JSONObject(response.body?.string().orEmpty())
                    }.getOrNull()
                    sha = obj?.optString("sha").orEmpty()
                }
            }
            val payload = JSONObject()
                .put("message", message)
                .put(
                    "content",
                    Base64.encodeToString(
                        content.toByteArray(Charsets.UTF_8), Base64.NO_WRAP
                    )
                )
                .put("branch", "main")
            if (sha.isNotEmpty()) payload.put("sha", sha)
            val put = apiRequest(url)
                .put(payload.toString().toRequestBody(jsonType))
                .build()
            client.newCall(put).execute().use { response ->
                if (response.code in 200..201) {
                    GithubWebApi.Result(true, "${response.code} ok")
                } else {
                    val obj = runCatching {
                        JSONObject(response.body?.string().orEmpty())
                    }.getOrNull()
                    GithubWebApi.Result(false, failureDetail(response.code, obj))
                }
            }
        }.getOrElse {
            GithubWebApi.Result(false, "error-${it.javaClass.simpleName}")
        }
    }

    /** POST /repos/<user>/<repo>/pages — main 브랜치 루트로 게시. 409는 이미 켜짐. */
    suspend fun enablePages(username: String): GithubWebApi.Result =
        withContext(Dispatchers.IO) {
            if (!hasToken()) {
                return@withContext GithubWebApi.Result(false, "no-token")
            }
            val user = username.trim().lowercase()
            val repo = "$user.github.io"
            runCatching {
                val payload = JSONObject()
                    .put(
                        "source",
                        JSONObject().put("branch", "main").put("path", "/")
                    )
                    .toString()
                val request = apiRequest(
                    "$API/repos/${Uri.encode(user)}/${Uri.encode(repo)}/pages"
                ).post(payload.toRequestBody(jsonType)).build()
                client.newCall(request).execute().use { response ->
                    when (response.code) {
                        201 -> GithubWebApi.Result(true, "201 pages")
                        409 -> GithubWebApi.Result(true, "409 pages-exists")
                        else -> {
                            val obj = runCatching {
                                JSONObject(response.body?.string().orEmpty())
                            }.getOrNull()
                            GithubWebApi.Result(
                                false, failureDetail(response.code, obj)
                            )
                        }
                    }
                }
            }.getOrElse {
                GithubWebApi.Result(false, "error-${it.javaClass.simpleName}")
            }
        }

    // ------------------------------------------------------------------
    // 공통
    // ------------------------------------------------------------------

    private fun apiRequest(url: String): Request.Builder =
        Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer ${Prefs.githubToken}")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "DriveLog-standalone")

    /** 진단 문자열: 상태 코드 + GitHub 오류 문구만. 토큰은 절대 넣지 않는다. */
    private fun failureDetail(code: Int, obj: JSONObject?): String {
        val message = obj?.optString("error_description")?.takeIf { it.isNotBlank() }
            ?: obj?.optString("message")?.takeIf { it.isNotBlank() }
            ?: obj?.optString("error")?.takeIf { it.isNotBlank() }
            ?: ""
        val clean = message
            .replace(Regex("""[A-Za-z0-9+/=_-]{40,}"""), "<hidden>")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(160)
        return if (clean.isEmpty()) "$code" else "$code $clean"
    }
}
