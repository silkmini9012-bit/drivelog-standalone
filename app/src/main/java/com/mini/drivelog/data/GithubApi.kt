package com.mini.drivelog.data

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * GitHub에 "실제로 됐는지"만 확인한다 (로그인/토큰 불필요).
 * 마법사 자동 진행을 WebView 클릭·이동 감지에 기대지 않기 위한 것이다.
 *
 * 파일 확인은 api.github.com이 아니라 raw.githubusercontent.com으로 한다.
 * - 인증 없는 api.github.com은 시간당 60회 제한이라 자주 확인하면 막힌다.
 * - raw는 그 제한이 없고, 내용까지 받아서 비교할 수 있다.
 *   (재설치 시 키가 새로 만들어지면 옛 공개키 파일이 남아 있는데,
 *    존재만 확인하면 옛 키로 진행돼서 영원히 막힌다. 그래서 내용 비교가 필수다.)
 * 저장소 존재 확인만 api.github.com을 쓰고 간격을 길게 둔다.
 */
object GithubApi {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    /** 확인 결과. MISMATCH = 파일은 있는데 내용이 다름(다시 올려야 함). */
    enum class Check { DONE, NOT_DONE, MISMATCH, RATE_LIMITED }

    // api.github.com 응답 ETag. 안 바뀐 응답(304)은 제한 횟수에 안 들어간다.
    private val etags = ConcurrentHashMap<String, String>()

    fun repoApiUrl(username: String): String =
        "https://api.github.com/repos/${Uri.encode(username)}/${Uri.encode("$username.github.io")}"

    fun rawFileUrl(username: String, path: String): String {
        val encodedPath = path.split('/').joinToString("/") { Uri.encode(it) }
        // raw CDN 캐시(최대 5분)를 피하려고 캐시 무효화 쿼리를 붙인다.
        // 방금 커밋한 내용이 옛 내용으로 보이면 불일치로 오판하기 때문이다.
        return "https://raw.githubusercontent.com/${Uri.encode(username)}/" +
            "${Uri.encode("$username.github.io")}/main/$encodedPath" +
            "?dl=${System.currentTimeMillis()}"
    }

    /** 저장소가 있는지 api.github.com으로 확인한다. 403/429면 RATE_LIMITED. */
    suspend fun repoCheck(username: String): Check = withContext(Dispatchers.IO) {
        if (username.isBlank()) return@withContext Check.NOT_DONE
        val url = repoApiUrl(username)
        runCatching {
            val builder = Request.Builder()
                .url(url)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "DriveLog-standalone")
            etags[url]?.let { builder.header("If-None-Match", it) }
            client.newCall(builder.build()).execute().use { response ->
                when (response.code) {
                    200 -> {
                        response.header("ETag")?.let { etags[url] = it }
                        Check.DONE
                    }
                    // ETag가 있을 때만 보냈으므로 304 = 이전에 확인된 존재가 그대로
                    304 -> Check.DONE
                    403, 429 -> Check.RATE_LIMITED
                    else -> Check.NOT_DONE
                }
            }
        }.getOrDefault(Check.NOT_DONE)
    }

    /**
     * 파일 내용을 raw로 받아 [matches]로 검사한다.
     * - 200이고 내용 일치 → DONE
     * - 200인데 내용 불일치 → MISMATCH (편집 페이지로 다시 올려야 함)
     * - 404 → NOT_DONE (아직 없음)
     * - 403/429 → RATE_LIMITED
     */
    suspend fun fileContentCheck(
        username: String,
        path: String,
        matches: (String) -> Boolean
    ): Check = withContext(Dispatchers.IO) {
        if (username.isBlank()) return@withContext Check.NOT_DONE
        runCatching {
            // 로그인 토큰이 있으면 API로 바로 확인한다. raw CDN은 쿼리를 붙여도
            // 최대 5분 동안 옛 내용을 돌려줘서, 올린 직후 "다른 내용"으로 멈춰 보였다.
            val token = Prefs.githubToken
            val request = if (token.isNotBlank()) {
                val encodedPath = path.split('/').joinToString("/") { Uri.encode(it) }
                Request.Builder()
                    .url(
                        "https://api.github.com/repos/${Uri.encode(username)}/" +
                            "${Uri.encode("$username.github.io")}/contents/$encodedPath?ref=main"
                    )
                    .header("Accept", "application/vnd.github.raw+json")
                    .header("Authorization", "Bearer $token")
                    .header("X-GitHub-Api-Version", "2022-11-28")
                    .header("Cache-Control", "no-cache")
                    .header("User-Agent", "DriveLog-standalone")
                    .build()
            } else {
                Request.Builder()
                    .url(rawFileUrl(username, path))
                    .header("User-Agent", "DriveLog-standalone")
                    .build()
            }
            client.newCall(request).execute().use { response ->
                when (response.code) {
                    200 -> {
                        val body = response.body?.string().orEmpty()
                        if (matches(body)) Check.DONE else Check.MISMATCH
                    }
                    403, 429 -> Check.RATE_LIMITED
                    else -> Check.NOT_DONE
                }
            }
        }.getOrDefault(Check.NOT_DONE)
    }

    /** 내용과 무관하게 파일 존재만 확인한다 (.nojekyll용). */
    suspend fun fileExistsCheck(username: String, path: String): Check =
        fileContentCheck(username, path) { true }
}
