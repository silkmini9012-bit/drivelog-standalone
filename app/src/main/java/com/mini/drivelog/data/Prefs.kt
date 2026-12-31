package com.mini.drivelog.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * 앱 전역 설정/비밀 저장소.
 * - 비밀값(client_secret, 토큰, 개인키)은 EncryptedSharedPreferences에 저장한다.
 * - 비밀값이 아닌 상태(마법사 단계, 도메인, VIN 등)는 일반 SharedPreferences에 저장한다.
 */
object Prefs {
    private lateinit var plain: SharedPreferences
    private lateinit var secure: SharedPreferences

    fun init(context: Context) {
        if (::plain.isInitialized) return
        val app = context.applicationContext
        plain = app.getSharedPreferences("drivelog_plain", Context.MODE_PRIVATE)
        val masterKey = MasterKey.Builder(app)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        secure = EncryptedSharedPreferences.create(
            app,
            "drivelog_secure",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    // ---------- 마법사 / 설정 상태 ----------
    var wizardStep: Int
        get() = plain.getInt("wizard_step", 0)
        set(v) = plain.edit().putInt("wizard_step", v).apply()

    var setupDone: Boolean
        get() = plain.getBoolean("setup_done", false)
        set(v) = plain.edit().putBoolean("setup_done", v).apply()

    var domain: String
        get() = plain.getString("domain", "") ?: ""
        set(v) = plain.edit().putString("domain", v.trim().lowercase()).apply()

    /** 폰에서 고른 구글 계정 이메일. 구글 로그인 칸 자동 채우기에만 쓴다. */
    var googleEmail: String
        get() = plain.getString("google_email", "") ?: ""
        set(v) = plain.edit().putString("google_email", v.trim()).apply()

    var partnerRegistered: Boolean
        get() = plain.getBoolean("partner_registered", false)
        set(v) = plain.edit().putBoolean("partner_registered", v).apply()

    var vin: String
        get() = plain.getString("vin", "") ?: ""
        set(v) = plain.edit().putString("vin", v).apply()

    var vehicleName: String
        get() = plain.getString("vehicle_name", "") ?: ""
        set(v) = plain.edit().putString("vehicle_name", v).apply()

    var serviceEnabled: Boolean
        get() = plain.getBoolean("service_enabled", false)
        set(v) = plain.edit().putBoolean("service_enabled", v).apply()

    /** 배터리 용량 추정값(kWh). 주행 에너지 사용량 추정에만 쓴다. */
    var batteryCapacityKwh: Double
        get() = plain.getFloat("battery_capacity_kwh", 75f).toDouble()
        set(v) = plain.edit().putFloat("battery_capacity_kwh", v.toFloat()).apply()

    // ---------- 비밀값 (암호화 저장) ----------
    var publicKeyPem: String
        get() = secure.getString("public_key_pem", "") ?: ""
        set(v) = secure.edit().putString("public_key_pem", v).apply()

    var privateKeyPem: String
        get() = secure.getString("private_key_pem", "") ?: ""
        set(v) = secure.edit().putString("private_key_pem", v).apply()

    var clientId: String
        get() = secure.getString("client_id", "") ?: ""
        set(v) {
            // 코드가 바뀌면 이전 코드로 한 파트너 등록은 무효다. 다시 등록하게 한다.
            if (v.trim() != clientId) partnerRegistered = false
            secure.edit().putString("client_id", v.trim()).apply()
        }

    var clientSecret: String
        get() = secure.getString("client_secret", "") ?: ""
        set(v) {
            if (v.trim() != clientSecret) partnerRegistered = false
            secure.edit().putString("client_secret", v.trim()).apply()
        }

    /** GitHub OAuth 토큰 (Device Flow). 저장소/파일/Pages 자동화에만 쓴다. */
    var githubToken: String
        get() = secure.getString("github_token", "") ?: ""
        set(v) = secure.edit().putString("github_token", v).apply()

    /** GitHub 사용자 이름 (토큰으로 자동 감지). 비밀값이 아니다. */
    var githubUsername: String
        get() = plain.getString("github_username", "") ?: ""
        set(v) = plain.edit().putString("github_username", v.trim().lowercase()).apply()

    /** 신호 서버 기기 토큰 (u-xxxxxxxx.비밀값) */
    /** 내 구글 계정에 만든 내 서버 주소 (https://1-2-3-4.sslip.io) */
    var serverBase: String
        get() = plain.getString("server_base", "") ?: ""
        set(v) = plain.edit().putString("server_base", v.trim().trimEnd('/')).apply()

    /** 내 서버에 이 폰만 연결되게 하는 코드. 처음 볼 때 만들어 둔다 */
    val setupCode: String
        get() = (secure.getString("setup_code", "") ?: "").ifBlank {
            val r = java.security.SecureRandom()
            (1..20).map { "abcdefghijkmnpqrstuvwxyz23456789"[r.nextInt(32)] }.joinToString("")
                .also { secure.edit().putString("setup_code", it).apply() }
        }

    /** 지인의 차를 초대받아 같이 보는 폰인지 (테슬라 로그인·서버 설정 없음, 보기만) */
    var guest: Boolean
        get() = plain.getBoolean("guest", false)
        set(v) = plain.edit().putBoolean("guest", v).apply()

    /** 차 주인 폰에서 지난 기록을 마지막으로 맞춘 때 */
    var guestSyncedAt: Long
        get() = plain.getLong("guest_synced_at", 0L)
        set(v) = plain.edit().putLong("guest_synced_at", v).apply()

    /** 같이 보기가 끝남: 처음 깔았을 때 상태로 */
    fun clearGuest() {
        serverToken = ""; serverBase = ""; vin = ""; vehicleName = ""
        lastLiveAt = 0L; lastServerEventAt = 0L; currentDriveId = -1L; currentChargeId = -1L
        lastBatteryLevel = -1; lastOdometerKm = -1.0; guestSyncedAt = 0L; wizardStep = 0
        serviceEnabled = false; setupDone = false; guest = false
    }

    /** 내 서버를 연결한 때 (구글 무료 체험 90일이 끝나기 전에 알려주려고) */
    var serverSince: Long
        get() = plain.getLong("server_since", 0L)
        set(v) = plain.edit().putLong("server_since", v).apply()

    var serverToken: String
        get() = secure.getString("server_token", "") ?: ""
        set(v) = secure.edit().putString("server_token", v).apply()

    /** 신호 서버가 준 전용 주소 (테슬라 앱 도메인) */
    var serverHost: String
        get() = plain.getString("server_host", "") ?: ""
        set(v) = plain.edit().putString("server_host", v.trim().lowercase()).apply()

    /** 실시간 출발 알림(차 → 서버 기어 신호) 설정 만료 시각 (epoch 초). 0이면 아직 안 켬 */
    var telemetryExp: Long
        get() = plain.getLong("telemetry_exp", 0L)
        set(v) = plain.edit().putLong("telemetry_exp", v).apply()

    /** 서버에서 받은 마지막 신호 시각 (화면 표시용) */
    var lastSignalAt: Long
        get() = plain.getLong("last_signal_at", 0L)
        set(v) = plain.edit().putLong("last_signal_at", v).apply()

    var accessToken: String
        get() = secure.getString("access_token", "") ?: ""
        set(v) = secure.edit().putString("access_token", v).apply()

    var refreshToken: String
        get() = secure.getString("refresh_token", "") ?: ""
        set(v) = secure.edit().putString("refresh_token", v).apply()

    /** access token 만료 시각(epoch millis) */
    var tokenExpiresAt: Long
        get() = secure.getLong("token_expires_at", 0L)
        set(v) = secure.edit().putLong("token_expires_at", v).apply()

    /** OAuth state 검증용 임시값 */
    var oauthState: String
        get() = secure.getString("oauth_state", "") ?: ""
        set(v) = secure.edit().putString("oauth_state", v).apply()

    // ---------- 마지막 차량 상태 (대시보드 표시용) ----------
    var lastSyncAt: Long
        get() = plain.getLong("last_sync_at", 0L)
        set(v) = plain.edit().putLong("last_sync_at", v).apply()

    /** driving / charging / parked / asleep / offline / unknown */
    var lastVehicleState: String
        get() = plain.getString("last_vehicle_state", "unknown") ?: "unknown"
        set(v) = plain.edit().putString("last_vehicle_state", v).apply()

    var lastBatteryLevel: Int
        get() = plain.getInt("last_battery_level", -1)
        set(v) = plain.edit().putInt("last_battery_level", v).apply()

    var lastOdometerKm: Double
        get() = plain.getFloat("last_odometer_km", -1f).toDouble()
        set(v) = plain.edit().putFloat("last_odometer_km", v.toFloat()).apply()

    /** 진단: 마지막 vehicle_data에 어떤 묶음이 왔는지 (예: drive_state✓ charge_state✗ …) */
    var lastDataSections: String
        get() = plain.getString("last_data_sections", "") ?: ""
        set(v) = plain.edit().putString("last_data_sections", v).apply()

    /** 길찾기를 열 지도 앱: naver / kakao, 비어 있으면 아직 안 고름 */
    var routeApp: String
        get() = plain.getString("route_app", "") ?: ""
        set(v) = plain.edit().putString("route_app", v).apply()

    /** PC 알림(ntfy) 받기: 주제 이름. 비어 있으면 안 받음 */
    var ntfyTopic: String
        get() = plain.getString("ntfy_topic", "") ?: ""
        set(v) = plain.edit().putString("ntfy_topic", v.trim()).apply()

    var ntfyServer: String
        get() = plain.getString("ntfy_server", "https://ntfy.sh") ?: "https://ntfy.sh"
        set(v) = plain.edit().putString("ntfy_server", v.trim().trimEnd('/')).apply()

    /** 마지막으로 받은 ntfy 메시지 id (다시 연결할 때 놓친 것만 받기) */
    var ntfyLastId: String
        get() = plain.getString("ntfy_last_id", "") ?: ""
        set(v) = plain.edit().putString("ntfy_last_id", v).apply()

    /** 진단: 최근 확인 기록 (줄바꿈으로 구분, 최신이 위) */
    var diagLog: String
        get() = plain.getString("diag_log", "") ?: ""
        set(v) = plain.edit().putString("diag_log", v).apply()

    var statusText: String
        get() = plain.getString("status_text", "") ?: ""
        set(v) = plain.edit().putString("status_text", v).apply()

    var trialNoticed: Boolean
        get() = plain.getBoolean("trial_noticed", false)
        set(v) = plain.edit().putBoolean("trial_noticed", v).apply()

    /** 자동 기록이 멈춘 이유를 마지막으로 알린 때 (같은 알림 반복 방지). 예: budget-202612 */
    var stoppedNotice: String
        get() = plain.getString("stopped_notice", "") ?: ""
        set(v) = plain.edit().putString("stopped_notice", v).apply()

    /** 차가 위치·속도까지 서버로 보내 주는 상태인지 (true면 폰이 테슬라에 계속 물어보지 않는다) */
    var telemetryLive: Boolean
        get() = plain.getBoolean("telemetry_live", false)
        set(v) = plain.edit().putBoolean("telemetry_live", v).apply()

    /** 마지막으로 처리한 실시간 값의 서버 시각 (연결이 끊겼다 이어질 때 그 뒤부터 다시 받음) */
    var lastLiveAt: Long
        get() = plain.getLong("last_live_at", 0L)
        set(v) = plain.edit().putLong("last_live_at", v).apply()

    /** 마지막으로 처리한 출발/주차 신호의 서버 시각 */
    var lastServerEventAt: Long
        get() = plain.getLong("last_server_event_at", 0L)
        set(v) = plain.edit().putLong("last_server_event_at", v).apply()

    /** 충전 시작 때 배터리에 남아 있던 kWh (충전량 계산용) */
    var chargeStartEnergy: Float
        get() = plain.getFloat("charge_start_energy", -1f)
        set(v) = plain.edit().putFloat("charge_start_energy", v).apply()

    var apiMonth: String
        get() = plain.getString("api_month", "") ?: ""
        set(v) = plain.edit().putString("api_month", v).apply()

    var apiCount: Int
        get() = plain.getInt("api_count", 0)
        set(v) = plain.edit().putInt("api_count", v).apply()

    var lastError: String
        get() = plain.getString("last_error", "") ?: ""
        set(v) = plain.edit().putString("last_error", v).apply()

    // ---------- 진행 중 주행/충전 (서비스 재시작 복원용) ----------
    var currentDriveId: Long
        get() = plain.getLong("current_drive_id", -1L)
        set(v) = plain.edit().putLong("current_drive_id", v).apply()

    var currentChargeId: Long
        get() = plain.getLong("current_charge_id", -1L)
        set(v) = plain.edit().putLong("current_charge_id", v).apply()

    /** 로그아웃: 토큰만 지운다(키/도메인/클라이언트 정보는 유지). */
    fun clearTokens() {
        secure.edit()
            .remove("access_token")
            .remove("refresh_token")
            .remove("token_expires_at")
            .remove("oauth_state")
            .apply()
        setupDone = false
        serviceEnabled = false
    }
}
