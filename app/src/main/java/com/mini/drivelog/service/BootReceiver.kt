package com.mini.drivelog.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.mini.drivelog.data.Prefs

/**
 * 폰 재부팅 후 수집 서비스를 다시 켠다.
 * 설정이 끝나 있고 수집이 켜져 있던 경우에만 시작한다.
 *
 * 주의: Android 15부터 dataSync 포그라운드 서비스는 하루 6시간 제한이 있고,
 * 부팅 직후 시작이 제한될 수 있다. 실패하면 앱을 한 번 열면 복원된다
 * (DriveLogApp.onCreate에서도 복원 시도).
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        Prefs.init(context)
        if (Prefs.setupDone && Prefs.serviceEnabled) {
            runCatching { PollService.start(context) }
        }
    }
}
