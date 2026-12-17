package com.mini.drivelog.data

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * GitHub 공개 API로 "이미 됐는지"만 확인한다 (로그인/토큰 불필요).
 * 마법사 자동 진행을 WebView 클릭·이동 감지에 기대지 않기 위한 것이다.
 * 커밋이 실제로 올라갔으면 파일이 존재하므로, 그 사실만으로 다음 단계로 넘어간다.
 *
 * 확인 주소:
 * - 저장소: https://api.github.com/repos/<사용자>/<사용자>.github.io
 * - 파일:   https://api.github.com/repos/<사용자>/<사용자>.github.io/contents/<경로>
 *   (경로는 구간별로 URL 인코딩하고 슬래시는 유지)
 */
object GithubApi {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    // 인증 없는 API는 시간당 60회 제한이 있다. ETag를 기억해 두면
    // 안 바뀐 응답(304)은 제한 횟수에 안 들어가서 3초 간격 확인이 안전하다.
    private val etags = ConcurrentHashMap<String, String>()

    fun repoUrl(username: String): String =
        "https://api.github.com/repos/${Uri.encode(username)}/${Uri.encode("$username.github.io")}"

    fun fileUrl(username: String, path: String): String {
        val encodedPath = path.split('/').joinToString("/") { Uri.encode(it) }
        return "${repoUrl(username)}/contents/$encodedPath"
    }

    /** 주소가 200이면 true. 네트워크 오류/404/제한 초과면 false (다음 확인에서 재시도). */
    suspend fun exists(url: String): Boolean = withContext(Dispatchers.IO) {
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
                        true
                    }
                    // ETag가 있을 때만 보냈으므로 304 = 이전에 확인된 존재가 그대로
                    304 -> true
                    else -> false
                }
            }
        }.getOrDefault(false)
    }

    suspend fun repoExists(username: String): Boolean =
        username.isNotBlank() && exists(repoUrl(username))

    suspend fun fileExists(username: String, path: String): Boolean =
        username.isNotBlank() && exists(fileUrl(username, path))
}
