package com.mini.drivelog.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock

/**
 * 폰 화면이 꺼지면 CPU가 잠들어 앱의 타이머(30초·15분 대기)가 멈춘다.
 * 그래서 아침 내내 확인을 못 하고 주행을 놓쳤다.
 * 다음 확인 시각에 시스템 알람으로 폰을 깨워 서비스에 "지금 확인해" 신호를 보낸다.
 * (배터리 최적화 예외가 켜져 있으면 절전 상태에서도 거의 제시간에 울린다)
 */
class PollAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DriveLog::alarm").acquire(30_000L)
        val svc = PollService.instance
        if (svc != null) {
            context.startService(Intent(context, PollService::class.java).setAction(PollService.ACTION_WAKE))
        } else {
            // 서비스가 죽어 있으면 다시 살린다 (사용자가 직접 끈 경우는 제외)
            com.mini.drivelog.data.Prefs.init(context)
            if (com.mini.drivelog.data.Prefs.serviceEnabled) runCatching { PollService.start(context) }
        }
    }

    companion object {
        fun schedule(context: Context, delayMs: Long) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pi = PendingIntent.getBroadcast(
                context, 0, Intent(context, PollAlarmReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + delayMs, pi)
        }
    }
}
