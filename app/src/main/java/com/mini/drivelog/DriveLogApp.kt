package com.mini.drivelog

import android.app.Application
import com.mini.drivelog.data.Prefs
import com.mini.drivelog.service.PollService
import org.osmdroid.config.Configuration

class DriveLogApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        com.mini.drivelog.data.SignalServer.migrate()
        // osmdroid 타일 서버 정책상 User-Agent 설정 필수
        Configuration.getInstance().userAgentValue = packageName
        // 수집이 켜져 있었다면 앱 프로세스 재시작 시 서비스 복원
        if (Prefs.serviceEnabled && Prefs.setupDone) {
            runCatching { PollService.start(this) }
        }
    }
}
