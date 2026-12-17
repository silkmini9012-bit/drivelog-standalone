package com.mini.drivelog.data

import android.content.Context
import android.webkit.WebSettings

/**
 * WebView와 GithubWebApi가 똑같이 쓰는 크롬 안드로이드 User-Agent.
 *
 * 기본 WebView UA에는 "; wv" 표식이 들어 있어 GitHub 같은 사이트가
 * 인앱 WebView로 알아보고 크롬과 다르게 동작할 수 있다(실기기에서
 * GitHub 편집기 Commit 버튼이 눌리지 않았다). 그래서 기본 UA에서
 * "; wv"만 떼어 크롬처럼 보이게 하고, 직접 POST를 보내는
 * GithubWebApi도 같은 UA를 써서 세션이 한 브라우저에서 온 것처럼
 * 보이게 한다.
 */
object ChromeUserAgent {

    private const val FALLBACK =
        "Mozilla/5.0 (Linux; Android 14; SM-S928N) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    fun get(context: Context): String {
        val defaultUa = runCatching { WebSettings.getDefaultUserAgent(context) }
            .getOrNull()
            ?.trim()
            .orEmpty()
        if (defaultUa.isEmpty() || !defaultUa.contains("Chrome/")) return FALLBACK
        // "; wv" 표식만 제거한다. 나머지는 기기 기본값을 그대로 둔다.
        return defaultUa.replace(Regex(";\\s*wv(?=[;)])"), "")
    }
}
