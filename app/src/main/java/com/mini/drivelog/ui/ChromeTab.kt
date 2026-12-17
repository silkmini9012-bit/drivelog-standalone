package com.mini.drivelog.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.browser.customtabs.CustomTabsIntent

/**
 * GitHub 페이지를 크롬(Custom Tab)으로 연다.
 *
 * 인앱 WebView에서는 GitHub 편집기 Commit 버튼이 눌리지 않아,
 * 자동 처리가 실패했을 때의 폴백으로만 쓴다. 크롬에서는 커밋이
 * 정상 동작하는 것을 실기기에서 확인했다.
 * 제목 표시, 닫기 버튼 기본 제공, 공유 메뉴는 끈다.
 * Custom Tab을 쓸 수 없으면 일반 브라우저(ACTION_VIEW)로 연다.
 */
fun openChromeCustomTab(context: Context, url: String) {
    val uri = Uri.parse(url)
    val customTab = CustomTabsIntent.Builder()
        .setShowTitle(true)
        .setShareState(CustomTabsIntent.SHARE_STATE_OFF)
        .build()
    runCatching {
        customTab.launchUrl(context, uri)
    }.onFailure {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri))
        }.onFailure {
            Toast.makeText(context, "브라우저를 열 수 없습니다", Toast.LENGTH_SHORT).show()
        }
    }
}
