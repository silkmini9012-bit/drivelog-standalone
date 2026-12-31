package com.mini.drivelog.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.annotation.RequiresApi
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.mini.drivelog.MainActivity
import com.mini.drivelog.data.DriveDb
import com.mini.drivelog.data.Prefs
import com.mini.drivelog.data.TeslaApi
import com.mini.drivelog.data.TeslaApiException
import com.mini.drivelog.data.VehicleSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import com.mini.drivelog.data.SignalServer
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 차량 데이터 폴링 포그라운드 서비스.
 *
 * - 차를 절대 깨우지 않는다(wake_up 미호출).
 * - 비용/뱀파이어 드레인을 줄이기 위해 먼저 차량 목록(가벼운 조회)으로
 *   상태만 확인한다. 자고 있으면 vehicle_data를 아예 부르지 않고 10분 쉰다.
 * - 온라인 주차 중 vehicle_data 15분, 주행 중 10초, 충전 중 1분 간격.
 *   주행/충전 중에는 목록 확인을 건너뛰고 바로 데이터를 받는다.
 * - 주행 감지: shift D/R/N 또는 속도>0이면 시작, P가 2분 이상 지속되면 종료.
 * - 충전 감지: charging_state == "Charging"이면 시작, 그 외 상태면 종료.
 */
class PollService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loopJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private var parkedSinceMs: Long = 0L
    private var outageSinceMs: Long = 0L
    private var lastSnapshot: VehicleSnapshot? = null
    // 마지막으로 본 상태가 주행/충전이면 목록 확인 없이 바로 데이터를 받는다
    @Volatile private var wasActive: Boolean = false
    /** 출발 신호를 받은 뒤 이 시각까지는 차가 '주차/응답 없음'이라고 해도 10초마다 계속 확인한다 */
    @Volatile private var signalDriveUntil: Long = 0L
    /** 서버가 '주차'(1분 넘게 P)라고 알려준 시각 → 2분 더 기다리지 않고 바로 주행 마감 */
    @Volatile private var parkSignalAt: Long = 0L
    private fun signalSaysDriving(): Boolean = System.currentTimeMillis() < signalDriveUntil
    // 서버 신호가 오면 기다리던 폴링을 바로 깨운다
    private val wakeups = Channel<Unit>(Channel.CONFLATED)
    private var signalJob: Job? = null
    private var configJob: Job? = null
    private var eventJob: Job? = null
    // 서버에서 온 신호를 온 순서대로 하나씩 처리
    private val events = Channel<Pair<String, String>>(Channel.UNLIMITED)
    private val snapshotLock = Any()
    /** 이 폰에서 마지막으로 실시간 값을 받은 때 */
    @Volatile private var liveHeardAt: Long = 0L
    private var ntfyJob: Job? = null
    private var guestJob: Job? = null
    /** 같이 보는 폰: 신호가 오면 주인 폰과 기록을 맞춘다 */
    private val syncs = Channel<Unit>(Channel.CONFLATED)
    fun syncNow() { if (Prefs.guest) syncs.trySend(Unit) }
    private var eventSource: EventSource? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        createChannel()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DriveLog::poll").apply {
            setReferenceCounted(false)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = buildNotification("차량 상태 확인 중…")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notification)
        }
        instance = this
        if (intent?.action == ACTION_WAKE) wakeups.trySend(Unit)
        if (loopJob?.isActive != true) {
            loopJob = scope.launch { pollLoop() }
        }
        if (eventJob?.isActive != true) {
            eventJob = scope.launch { eventLoop() }
        }
        if (configJob?.isActive != true) {
            configJob = scope.launch { configLoop() }
        }
        if (signalJob?.isActive != true) {
            signalJob = scope.launch { signalLoop() }
        }
        if (guestJob?.isActive != true && Prefs.guest) {
            guestJob = scope.launch { guestLoop() }
        }
        if (ntfyJob?.isActive != true) {
            ntfyJob = scope.launch { ntfyLoop() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        eventSource?.cancel()
        loopJob?.cancel()
        scope.cancel()
        if (wakeLock?.isHeld == true) wakeLock?.release()
        super.onDestroy()
    }

    private suspend fun pollLoop() {
        val db = DriveDb.get(this)
        while (scope.isActive) {
            // 이번 달 무료 한도 가까이 쓰면 테슬라 조회를 멈춘다 (다음 달 1일에 저절로 다시) → 요금 0원
            runCatching { db.closeStaleDrives() }
            // 차가 위치를 직접 보내 주는 동안에는 테슬라에 물어보지 않는다 (요금 거의 0원)
            if (liveOn()) {
                val open = Prefs.currentDriveId >= 0 || signalSaysDriving()
                val silent = open && System.currentTimeMillis() - liveHeardAt > LIVE_SILENT_MS
                if (!silent || Prefs.guest || com.mini.drivelog.data.ApiBudget.stopped()) {
                    val wait = if (open) 60_000L else SIGNAL_IDLE_INTERVAL_MS
                    if (open) wakeLock?.acquire(wait + 30_000L) else if (wakeLock?.isHeld == true) wakeLock?.release()
                    PollAlarmReceiver.schedule(this@PollService, wait)
                    withTimeoutOrNull(wait) { wakeups.receive() }
                    continue
                }
                // 출발했는데 1분 넘게 실시간 값이 안 오면 아래에서 직접 물어본다 (30초 간격)
            }
            if (com.mini.drivelog.data.ApiBudget.stopped()) {
                wasActive = false
                finishOpenDriveIfAny(db)
                if (!signalOn()) noticeOnce("budget-" + Prefs.apiMonth, "⏸ 이번 달 자동 기록을 쉬어요",
                    "테슬라 무료 사용량을 거의 다 써서 요금이 안 나오게 멈췄어요. 다음 달 1일에 저절로 다시 시작해요.")
                updateStatus("이번 달 테슬라 무료 사용량을 거의 다 써서 쉬는 중 (다음 달 1일에 다시)")
                PollAlarmReceiver.schedule(this@PollService, 60 * 60_000L)
                withTimeoutOrNull(60 * 60_000L) { wakeups.receive() }
                continue
            }
            var nextDelayMs = IDLE_INTERVAL_MS
            try {
                val vin = Prefs.vin
                if (vin.isEmpty()) {
                    updateStatus("아직 준비가 안 끝났어요")
                    nextDelayMs = ASLEEP_INTERVAL_MS
                } else if (wasActive) {
                    // 주행/충전 중: 목록 확인 없이 바로 데이터 조회
                    val snapshot = TeslaApi.vehicleData(vin)
                    nextDelayMs = onSnapshot(db, snapshot)
                } else {
                    // 먼저 가벼운 차량 목록으로 상태만 확인한다.
                    // 자고 있으면 vehicle_data를 부르지 않아 비용과
                    // 차량 배터리 소모(뱀파이어 드레인)를 줄인다.
                    val vehicle = TeslaApi.listVehicles()
                        .firstOrNull { it.vin == vin }
                    when {
                        vehicle == null -> {
                            Prefs.lastError = "차를 못 찾았어요. 앱을 열어주세요."
                            updateStatus("차를 못 찾았어요 · 앱을 열어주세요")
                            nextDelayMs = ERROR_INTERVAL_MS
                        }
                        vehicle.state == "online" -> {
                            val snapshot = TeslaApi.vehicleData(vin)
                            nextDelayMs = onSnapshot(db, snapshot)
                        }
                        vehicle.state == "waking" -> {
                            // 깨어나는 중: 조금 뒤 다시 확인
                            updateStatus("차가 깨어나고 있어요 · ${timeNow()} 확인")
                            nextDelayMs = WAKING_INTERVAL_MS
                        }
                        Prefs.currentDriveId >= 0 && holdDriveThroughOutage(db) != null -> {
                            nextDelayMs = ACTIVE_INTERVAL_MS
                        }
                        else -> {
                            // asleep / offline / unknown: 깨우지 않고 길게 쉰다
                            finishOpenDriveIfAny(db)
                            finishOpenChargeIfAny(db)
                            Prefs.lastVehicleState = "asleep"
                            Prefs.lastSyncAt = System.currentTimeMillis()
                            updateStatus("차가 자고 있어요 😴 · ${timeNow()} 확인")
                            nextDelayMs = asleepInterval()
                        }
                    }
                }
                Prefs.lastError = if (nextDelayMs == ERROR_INTERVAL_MS) {
                    Prefs.lastError
                } else {
                    ""
                }
            } catch (e: TeslaApiException) {
                wasActive = false
                val hold = if (!e.isUnauthorized) holdDriveThroughOutage(db) else null
                if (hold != null) {
                    nextDelayMs = hold
                } else if (e.isVehicleAsleep) {
                    // 차가 자는 중: 깨우지 않고 길게 쉰다. 진행 중 주행이 있으면 마지막 값으로 마감.
                    finishOpenDriveIfAny(db)
                    finishOpenChargeIfAny(db)
                    Prefs.lastVehicleState = "asleep"
                    Prefs.lastSyncAt = System.currentTimeMillis()
                    updateStatus("차가 자고 있어요 😴 · ${timeNow()} 확인")
                    nextDelayMs = asleepInterval()
                } else if (e.isUnauthorized) {
                    Prefs.lastError = "로그인이 풀렸어요 😢\n설정에서 처음 설정을 다시 해주세요."
                    noticeOnce("login-" + java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.KOREA).format(java.util.Date()),
                        "⚠️ 테슬라 로그인이 풀렸어요", "지금은 주행이 기록되지 않아요. 눌러서 앱을 열고 다시 로그인해 주세요.")
                    updateStatus("로그인이 풀렸어요 · 앱을 열어주세요")
                    nextDelayMs = ASLEEP_INTERVAL_MS
                } else {
                    Prefs.lastError = "연결이 잠깐 안 됐어요. 저절로 다시 해요."
                    updateStatus("연결이 잠깐 안 됐어요 · 저절로 다시 해요")
                    nextDelayMs = if (signalSaysDriving()) ACTIVE_INTERVAL_MS else ERROR_INTERVAL_MS
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                wasActive = false
                val hold = holdDriveThroughOutage(db)
                if (hold != null) {
                    nextDelayMs = hold
                } else {
                    Prefs.lastError = "연결이 잠깐 안 됐어요. 저절로 다시 해요."
                    updateStatus("연결이 잠깐 안 됐어요 · 저절로 다시 해요")
                    nextDelayMs = if (signalSaysDriving()) ACTIVE_INTERVAL_MS else ERROR_INTERVAL_MS
                }
            } finally {
                // 주행/충전 중에는 폰이 잠들지 않게 붙잡아 10초 간격을 지킨다 (다음 확인 + 여유 30초)
                if (wasActive || Prefs.currentDriveId >= 0) {
                    wakeLock?.acquire(nextDelayMs + 30_000L)
                } else if (wakeLock?.isHeld == true) {
                    wakeLock?.release()
                }
            }
            if (liveOn()) nextDelayMs = if (Prefs.currentDriveId >= 0 || signalSaysDriving()) 30_000L else SIGNAL_IDLE_INTERVAL_MS
            diag(nextDelayMs)
            // 화면이 꺼져 폰이 잠들면 보통 타이머는 멈춘다 → 알람으로 정해진 시각에 폰을 깨운다
            PollAlarmReceiver.schedule(this, nextDelayMs)
            withTimeoutOrNull(nextDelayMs) { wakeups.receive() }
            wakeLock?.acquire(60_000L)
        }
    }

    /**
     * 서버의 출발/주차 신호 받기 (SSE). 끊기면 잠시 뒤 다시 연결.
     * 출발 신호 → 바로 "출발" 알림 + 즉시 데이터 조회(그다음부터 10초 간격)
     * 주차 신호 → 바로 데이터 조회해서 주행 마감
     */
    private suspend fun signalLoop() {
        var backoff = 5_000L
        while (scope.isActive) {
            if (!signalOn()) {
                delay(60_000L)
                continue
            }
            val closed = Channel<Unit>(Channel.CONFLATED)
            val listener = object : EventSourceListener() {
                override fun onOpen(eventSource: EventSource, response: Response) {
                    backoff = 5_000L
                }
                override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                    events.trySend((type ?: "") to data)
                }
                override fun onClosed(eventSource: EventSource) { closed.trySend(Unit) }
                override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                    if (Prefs.guest && response?.code == 401 && runCatching { response.body?.string() }.getOrNull()?.contains("guest_ended") == true) {
                        events.trySend("ended" to "")
                    }
                    closed.trySend(Unit)
                }
            }
            eventSource = EventSources.createFactory(SignalServer.streamClient)
                .newEventSource(SignalServer.eventsRequest(), listener)
            closed.receive()
            eventSource?.cancel()
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(5 * 60_000L)
        }
    }

    /** 서버에서 온 신호 처리: hello(접속 직후 현재 상태) · drive(출발) · pos(실시간 값) · park(주차) */
    private suspend fun eventLoop() {
        val db = DriveDb.get(this)
        for ((type, data) in events) {
            try {
                val j = runCatching { org.json.JSONObject(data) }.getOrDefault(org.json.JSONObject())
                when (type) {
                    "hello" -> { onHello(db, j.optJSONObject("last")); syncNow() }
                    "drive" -> {
                        Prefs.lastServerEventAt = j.optLong("at")
                        liveHeardAt = System.currentTimeMillis() // 곧 첫 위치가 온다. 1분 넘게 안 오면 직접 조회
                        onDriveSignal()
                    }
                    "pos" -> onLive(db, j)
                    "park" -> {
                        Prefs.lastServerEventAt = j.optLong("at")
                        onParkSignal(db, j.optJSONObject("snap"))
                        if (Prefs.guest) scope.launch { delay(15_000L); syncNow() } // 주인 폰이 주행을 마감할 시간
                    }
                    "ask" -> if (!Prefs.guest) scope.launch { answerGuest(j) }
                    "joined" -> alert("👥 ${j.optString("name")}님이 같이 보기 시작했어요", "이제 이 차의 위치와 주행 기록을 볼 수 있어요. 설정 → 공유하기에서 뺄 수 있어요.")
                    "ended" -> endGuest()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("DriveLog", "signal $type", e)
            }
        }
    }

    /** 같이 보는 지인의 폰이 물어본 기록을 보낸다. 서버는 저장하지 않고 넘기기만 한다 */
    private suspend fun answerGuest(j: org.json.JSONObject) {
        val rid = j.optString("rid").ifBlank { return }
        val starts = j.optJSONArray("starts")?.let { a -> (0 until a.length()).map { a.optLong(it) } }
        if (Prefs.currentDriveId < 0) wakeLock?.acquire(60_000L)
        runCatching {
            SignalServer.answer(rid, com.mini.drivelog.data.LocalDashboardApi.shareAnswer(this, j.optLong("from"), starts).toString())
        }.onFailure { android.util.Log.w("DriveLog", "share answer", it) }
    }

    /** 주인 폰과 기록 맞추기: 처음, 접속할 때, 주차할 때, 앱을 열 때, 그리고 6시간마다. 안 되면 10분 뒤 다시 */
    private suspend fun guestLoop() {
        while (scope.isActive && Prefs.guest) {
            val ok = com.mini.drivelog.data.GuestSync.run(this)
            withTimeoutOrNull(if (ok) 6 * 3600_000L else 10 * 60_000L) { syncs.receive() }
            delay(3_000L)
        }
    }

    private fun endGuest() {
        if (!Prefs.guest) return
        alert("같이 보기가 끝났어요", "차 주인이 같이 보기를 껐어요. 이 폰에 받아 둔 기록은 지웠어요.")
        com.mini.drivelog.data.GuestSync.end(this)
        stopSelf()
    }

    private fun onDriveSignal() {
        wasActive = true
        signalDriveUntil = System.currentTimeMillis() + 10 * 60_000L
        Prefs.lastSignalAt = System.currentTimeMillis()
        alert("🚗 출발했어요", "${Prefs.vehicleName.ifBlank { "내 테슬라" }} " +
            if (!liveOn() && com.mini.drivelog.data.ApiBudget.stopped()) "출발 (지금은 기록을 쉬는 중)" else "주행을 기록하고 있어요")
        wakeups.trySend(Unit)
    }

    private fun onParkSignal(db: DriveDb, snap: org.json.JSONObject?) {
        Prefs.lastSignalAt = System.currentTimeMillis()
        signalDriveUntil = 0L
        // 기록 중인 주행이 있으면 위치·거리까지 담은 주차 알림이 따로 뜬다
        if (Prefs.currentDriveId < 0) {
            alert("🅿️ ${Prefs.vehicleName.ifBlank { "내 테슬라" }} 주차", "${timeNow()} 주차했어요")
        } else {
            parkSignalAt = System.currentTimeMillis()
            // 차가 보낸 마지막 값으로 바로 마감 (테슬라에 물어보지 않음)
            if (liveOn() && snap != null) onSnapshot(db, liveSnapshot(snap, driving = false))
        }
        wakeups.trySend(Unit)
    }

    /** 접속 직후: 연결이 끊겨 있던 사이 놓친 출발/주차가 있으면 따라잡는다 */
    private fun onHello(db: DriveDb, last: org.json.JSONObject?) {
        val at = last?.optLong("at") ?: return
        val before = Prefs.lastServerEventAt
        if (at <= before) return
        Prefs.lastServerEventAt = at
        if (before == 0L || !liveOn()) return
        when (last.optString("type")) {
            "drive" -> if (Prefs.currentDriveId < 0) { liveHeardAt = System.currentTimeMillis(); onDriveSignal() }
            "park" -> if (Prefs.currentDriveId >= 0) { signalDriveUntil = 0L; synchronized(snapshotLock) { finishOpenDriveIfAny(db) } }
        }
    }

    private fun onLive(db: DriveDb, j: org.json.JSONObject) {
        val at = j.optLong("at")
        if (at <= Prefs.lastLiveAt) return
        Prefs.lastLiveAt = at
        liveHeardAt = System.currentTimeMillis()
        val s = liveSnapshot(j, j.optBoolean("driving"))
        if (s.shiftState == "D" && s.latitude == null) return
        onSnapshot(db, s, at)
        if (Prefs.currentDriveId >= 0) wakeLock?.acquire(90_000L)
    }

    /** 서버가 넘겨준 값 → 기존 기록 코드가 쓰는 모양. 이번에 안 온 값은 마지막으로 알던 값으로 채운다 */
    private fun liveSnapshot(j: org.json.JSONObject, driving: Boolean): VehicleSnapshot {
        fun d(k: String): Double? = if (j.has(k) && !j.isNull(k)) j.optDouble(k).takeIf { !it.isNaN() } else null
        val charging = j.optString("charge").ifBlank { null }
        val energy = d("energy")
        if (charging == "Charging") {
            if ((Prefs.currentChargeId < 0 || Prefs.chargeStartEnergy < 0f) && energy != null) Prefs.chargeStartEnergy = energy.toFloat()
        }
        val added = if (energy != null && Prefs.chargeStartEnergy >= 0f) (energy - Prefs.chargeStartEnergy).coerceAtLeast(0.0) else 0.0
        return VehicleSnapshot(
            timestampMs = j.optLong("at"),
            shiftState = if (driving) "D" else "P",
            speedKmh = if (driving) d("speed") ?: 0.0 else 0.0,
            latitude = d("lat"), longitude = d("lng"), heading = null,
            batteryLevel = d("battery")?.let { Math.round(it).toInt() } ?: Prefs.lastBatteryLevel,
            chargingState = charging,
            chargeEnergyAddedKwh = added,
            odometerKm = d("odo") ?: Prefs.lastOdometerKm,
            vehicleName = null
        )
    }

    /** 차를 "위치 직접 보내기" 방식으로 저절로 바꾼다 (사용자가 누를 것 없음). 만료 30일 전에는 새로 건다 */
    private suspend fun configLoop() {
        while (scope.isActive) {
            // 구글 무료 체험(90일)이 끝나면 서버가 멈추므로 2주 전에 알려준다
            if (Prefs.guest) return // 차 설정은 주인 폰만
            val age = System.currentTimeMillis() - Prefs.serverSince
            if (signalOn() && Prefs.serverSince > 0L && age > 76L * 86_400_000L && age < 200L * 86_400_000L && !Prefs.trialNoticed) {
                Prefs.trialNoticed = true
                alert("☁️ 구글 서버 무료 체험이 곧 끝나요", "90일이 지나면 서버가 멈춰서 기록이 안 돼요. 계속 쓰려면 구글 클라우드에서 유료 계정으로 업그레이드하세요. 무료 등급 크기라 보통 0원이지만, 먼저 요금 보고서에서 0원인지 확인하세요.", "https://console.cloud.google.com/billing")
            }
            val renew = Prefs.telemetryExp * 1000L - System.currentTimeMillis() < 30L * 86_400_000L
            var wait = 6 * 3600_000L
            if (signalOn() && Prefs.vin.isNotBlank() && (!Prefs.telemetryLive || renew)) {
                try {
                    if (SignalServer.supportsLive()) {
                        SignalServer.configureVehicle(Prefs.vin, TeslaApi.validAccessToken())
                        Prefs.diagLog = "${timeNow()} 차가 위치 직접 보내기: ${if (Prefs.telemetryLive) "켜짐" else "기어만"}\n" + Prefs.diagLog
                        if (Prefs.telemetryLive) wakeups.trySend(Unit)
                    } else wait = 10 * 60_000L // 서버가 아직 예전 버전
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Prefs.diagLog = "${timeNow()} ⚠ 위치 직접 보내기 설정 실패: ${e.message}\n" + Prefs.diagLog
                    wait = 3600_000L
                }
            }
            delay(wait)
        }
    }

    /**
     * PC(테슬라 알림 프로그램)가 ntfy로 보내는 출발/주차 알림을 이 앱이 직접 받는다.
     * → ntfy 앱 없이 이 앱 알림으로 뜨고, 출발이면 바로 기록 시작(10초 간격 조회).
     */
    private suspend fun ntfyLoop() {
        var backoff = 5_000L
        while (scope.isActive) {
            val topic = Prefs.ntfyTopic
            if (topic.isBlank()) {
                delay(30_000L)
                continue
            }
            try {
                val since = Prefs.ntfyLastId.ifBlank { "" }
                val url = "${Prefs.ntfyServer}/$topic/json" + if (since.isNotBlank()) "?since=$since" else ""
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    SignalServer.streamClient.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { res ->
                        if (!res.isSuccessful) throw java.io.IOException("ntfy ${res.code}")
                        backoff = 5_000L
                        val src = res.body!!.source()
                        while (scope.isActive && Prefs.ntfyTopic == topic) {
                            val line = src.readUtf8Line() ?: break
                            val j = runCatching { org.json.JSONObject(line) }.getOrNull() ?: continue
                            if (j.optString("event") != "message") continue
                            Prefs.ntfyLastId = j.optString("id")
                            onPcAlert(j.optString("title"), j.optString("message"), j.optString("click").ifBlank { null })
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // 끊기면 잠시 뒤 다시 연결
            }
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(2 * 60_000L)
        }
    }

    private fun onPcAlert(title: String, message: String, click: String?) {
        if (title.contains("출발")) {
            Prefs.lastSignalAt = System.currentTimeMillis()
            wasActive = true
            signalDriveUntil = System.currentTimeMillis() + 10 * 60_000L
            wakeups.trySend(Unit)
        } else if (title.contains("주차")) {
            signalDriveUntil = 0L
            Prefs.lastSignalAt = System.currentTimeMillis()
            wakeups.trySend(Unit)
        }
        alert(title.ifBlank { "DriveLog" }, message, click)
    }

    private fun alert(title: String, text: String, click: String? = null) {
        val manager = getSystemService(NotificationManager::class.java)
        // 알림을 누르면: 지도 링크가 있으면 카카오맵 앱으로, 없으면 이 앱으로
        val target = click?.let { android.net.Uri.parse(it) }
            ?.let { com.mini.drivelog.ui.kakaoMapAppUri(it) ?: it }
            ?.let { Intent(Intent.ACTION_VIEW, it) }
            ?.takeIf { it.resolveActivity(packageManager) != null }
            ?: Intent(this, MainActivity::class.java)
        val openIntent = PendingIntent.getActivity(
            this, (System.currentTimeMillis() % 100000).toInt(), target,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        manager.notify(
            (System.currentTimeMillis() % 100000).toInt() + ALERT_ID,
            NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(openIntent)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()
        )
    }

    /** 스냅샷 처리 후 다음 폴링 간격(ms)을 반환한다. */
    private fun onSnapshot(db: DriveDb, s: VehicleSnapshot, atMs: Long = System.currentTimeMillis()): Long =
        synchronized(snapshotLock) { applySnapshot(db, s, atMs) }

    private fun applySnapshot(db: DriveDb, s: VehicleSnapshot, atMs: Long): Long {
        lastSnapshot = s
        outageSinceMs = 0L
        Prefs.lastSyncAt = System.currentTimeMillis()
        if (s.batteryLevel >= 0) Prefs.lastBatteryLevel = s.batteryLevel
        if (s.odometerKm >= 0) Prefs.lastOdometerKm = s.odometerKm
        s.vehicleName?.let { if (it.isNotEmpty()) Prefs.vehicleName = it }

        val driving = s.shiftState in listOf("D", "R", "N") || s.speedKmh > 0.5
        val charging = s.chargingState == "Charging"
        wasActive = driving || charging

        // ---- 주행 상태 머신 ----
        if (driving) {
            parkedSinceMs = 0L
            signalDriveUntil = 0L // 실제 주행 확인됨 → 이후는 평소 규칙(주행 중 10초)
            if (Prefs.currentDriveId < 0) {
                Prefs.currentDriveId = db.startDrive(s)
                alertOnce("🚗 ${Prefs.vehicleName.ifBlank { "내 테슬라" }} 출발", "주행을 기록하고 있어요")
            }
            db.updateDriveProgress(Prefs.currentDriveId, s)
            db.addPosition(Prefs.currentDriveId, s, atMs)
        } else if (Prefs.currentDriveId >= 0) {
            // 주차 상태: 2분 이상 지속되면 주행 종료 (신호 대기/짧은 정차와 구분)
            if (parkedSinceMs == 0L) parkedSinceMs = System.currentTimeMillis()
            val parkSignaled = System.currentTimeMillis() - parkSignalAt < 10 * 60_000L
            if (parkSignaled || System.currentTimeMillis() - parkedSinceMs >= PARK_CONFIRM_MS) {
                val id = Prefs.currentDriveId
                db.finishDrive(id, s, Prefs.batteryCapacityKwh)
                Prefs.currentDriveId = -1L
                parkSignalAt = 0L
                parkAlert(db, id, s)
                parkedSinceMs = 0L
            }
        }

        // ---- 충전 상태 머신 ----
        if (charging) {
            if (Prefs.currentChargeId < 0) {
                Prefs.currentChargeId = db.startCharge(s)
            } else {
                db.updateChargeProgress(Prefs.currentChargeId, s)
            }
        } else if (Prefs.currentChargeId >= 0) {
            db.finishCharge(Prefs.currentChargeId, s)
            Prefs.currentChargeId = -1L
        }

        val stateLabel: String
        val interval: Long
        when {
            driving -> {
                Prefs.lastVehicleState = "driving"
                stateLabel = "주행 중 · ${s.speedKmh.toInt()} km/h · 배터리 ${s.batteryLevel}%"
                interval = if (com.mini.drivelog.data.ApiBudget.saving()) 30_000L else ACTIVE_INTERVAL_MS
            }
            charging -> {
                Prefs.lastVehicleState = "charging"
                stateLabel = "충전 중 · 배터리 ${s.batteryLevel}% · +${"%.1f".format(s.chargeEnergyAddedKwh)} kWh"
                interval = CHARGING_INTERVAL_MS // 충전은 위치가 안 바뀌니 1분마다면 충분 (요금 절약)
            }
            else -> {
                Prefs.lastVehicleState = "parked"
                stateLabel = "주차 중 · 배터리 ${s.batteryLevel}% · ${timeNow()} 동기화"
                // 주행이 아직 안 끝났으면(주차 확정 대기) 30초 뒤 다시 확인해서 바로 마감
                interval = if (Prefs.currentDriveId >= 0 || signalSaysDriving()) ACTIVE_INTERVAL_MS else idleInterval()
            }
        }
        updateStatus(stateLabel)
        return interval
    }

    /**
     * 주행 중에 테슬라가 잠깐 "응답 없음(408)/offline"을 주는 경우가 있다 (터널, 신호 약한 곳).
     * 예전에는 이걸 "차가 잠듦"으로 보고 주행을 끝내고 10분을 쉬어서,
     * 그 사이 달린 길이 빠지고 지도에 직선(순간이동)으로 그려졌다.
     * 이제 주행 중이면 30초마다 다시 묻고, 10분 넘게 계속 안 될 때만 주행을 끝낸다.
     */
    private fun holdDriveThroughOutage(db: DriveDb): Long? {
        if (Prefs.currentDriveId < 0) return null
        if (outageSinceMs == 0L) outageSinceMs = System.currentTimeMillis()
        if (System.currentTimeMillis() - outageSinceMs < OUTAGE_GIVE_UP_MS) {
            wasActive = true
            updateStatus("주행 중 · 차와 연결이 잠깐 끊겼어요 · 다시 확인 중")
            return ACTIVE_INTERVAL_MS
        }
        finishOpenDriveIfAny(db)
        outageSinceMs = 0L
        return null
    }

    /** 진단 기록: 언제 확인했고 뭐라고 나왔는지 (최근 40개). 설정 화면에서 보임 */
    private fun diag(nextDelayMs: Long) {
        val line = "${timeNow()} ${Prefs.lastVehicleState.ifBlank { "?" }}" +
            (if (Prefs.lastError.isNotBlank()) " ⚠" else "") + " → ${nextDelayMs / 1000}초 뒤"
        Prefs.diagLog = (listOf(line) + Prefs.diagLog.split('\n').filter { it.isNotBlank() }).take(40).joinToString("\n")
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    override fun onTimeout(startId: Int, fgsType: Int) {
        // 시스템이 시간 제한으로 서비스를 끝내려 할 때: 기록을 남기고 곧 다시 시작
        Prefs.diagLog = "${timeNow()} ⚠ 시스템이 서비스를 멈춤(시간 제한)\n" + Prefs.diagLog
        PollAlarmReceiver.schedule(this, 60_000L)
        stopSelf()
    }

    private fun liveOn(): Boolean = signalOn() && (Prefs.guest || Prefs.telemetryLive)
    private fun signalOn(): Boolean = SignalServer.isRegistered() && (Prefs.guest || Prefs.telemetryExp > 0L)
    private fun idleInterval(): Long =
        if (signalSaysDriving()) ACTIVE_INTERVAL_MS else if (signalOn() || com.mini.drivelog.data.ApiBudget.saving()) SIGNAL_IDLE_INTERVAL_MS else IDLE_INTERVAL_MS
    private fun asleepInterval(): Long =
        if (signalSaysDriving()) ACTIVE_INTERVAL_MS else if (signalOn() || com.mini.drivelog.data.ApiBudget.saving()) SIGNAL_IDLE_INTERVAL_MS else ASLEEP_INTERVAL_MS

    /**
     * 기존 PC 앱과 같은 주차 알림: 시각 · 위치(주소) · 이번 주행 거리/시간/배터리 · 전비.
     * 누르면 카카오맵 앱에서 주차 위치를 연다.
     */
    private fun parkAlert(db: DriveDb, driveId: Long, s: VehicleSnapshot) {
        val name = Prefs.vehicleName.ifBlank { "내 테슬라" }
        val lines = mutableListOf("${timeNow()} 주차했어요")
        val lat = s.latitude; val lng = s.longitude
        if (lat != null && lng != null) {
            val where = runCatching {
                @Suppress("DEPRECATION")
                android.location.Geocoder(this, java.util.Locale.KOREA).getFromLocation(lat, lng, 1)
                    ?.firstOrNull()?.getAddressLine(0)?.removePrefix("대한민국 ")
            }.getOrNull()
            if (!where.isNullOrBlank()) lines += "위치: $where"
        } else lines += "(위치 정보를 아직 못 받았어요)"
        db.getDrive(driveId)?.let { d ->
            val min = (((d.endAt ?: System.currentTimeMillis()) - d.startAt) / 60_000L).toInt()
            val dur = if (min >= 60) "${min / 60}시간 ${min % 60}분" else "${min}분"
            val used = d.endBattery?.let { e -> (d.startBattery - e).takeIf { d.startBattery >= 0 && it >= 0 } }
            val km = d.distanceKm
            lines += "이번 주행: ${km?.let { "%.1fkm · ".format(it) } ?: ""}$dur${used?.let { " · 배터리 $it%" } ?: ""}"
            val e = d.energyKwhEst
            if (e != null && km != null && km >= 0.5) lines += "전비: ${(e * 1000 / km).toInt()}Wh/km (${"%.1f".format(e)}kWh 사용)"
        }
        Prefs.lastSignalAt = System.currentTimeMillis()
        val click = if (lat != null && lng != null) "https://map.kakao.com/link/map/${android.net.Uri.encode("주차 위치")},$lat,$lng" else null
        alert("🅿️ $name 주차", lines.joinToString("\n"), click)
    }

    /** 기록이 멈춘 이유는 조용한 상태 표시가 아니라 진짜 알림으로, 같은 이유는 한 번만 */
    private fun noticeOnce(key: String, title: String, text: String) {
        if (Prefs.stoppedNotice == key) return
        Prefs.stoppedNotice = key
        alert(title, text)
    }

    /** 방금(10분 안) PC·서버에서 같은 알림이 왔으면 또 띄우지 않는다 */
    private fun alertOnce(title: String, text: String) {
        if (System.currentTimeMillis() - Prefs.lastSignalAt < 10 * 60_000L) return
        Prefs.lastSignalAt = System.currentTimeMillis()
        alert(title, text)
    }

    private fun finishOpenDriveIfAny(db: DriveDb) {
        val driveId = Prefs.currentDriveId
        if (driveId >= 0) {
            db.closeFromLastPosition(driveId, Prefs.lastOdometerKm, Prefs.lastBatteryLevel, Prefs.batteryCapacityKwh)
            alertOnce("🅿️ ${Prefs.vehicleName.ifBlank { "내 테슬라" }} 주차", "주행 기록을 저장했어요")
        }
        if (driveId >= 0) Prefs.currentDriveId = -1L
        parkedSinceMs = 0L
    }

    private fun finishOpenChargeIfAny(db: DriveDb) {
        val chargeId = Prefs.currentChargeId
        val s = lastSnapshot
        if (chargeId >= 0 && s != null) {
            db.finishCharge(chargeId, s)
        }
        if (chargeId >= 0) Prefs.currentChargeId = -1L
    }

    // ---------------- 알림 ----------------

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        // 안드로이드 규칙상 백그라운드 앱은 알림 1개를 꼭 띄워야 한다 → 가장 조용한 단계(접힌 채, 소리·아이콘 없음)
        manager.deleteNotificationChannel("drivelog_poll")
        val channel = NotificationChannel(
            CHANNEL_ID,
            "기록 대기 (조용히)",
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            description = "안드로이드가 요구하는 상시 알림이에요. 숨겨도 기록은 계속돼요."
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
        manager.createNotificationChannel(
            NotificationChannel(ALERT_CHANNEL_ID, "출발 · 주차 알림", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "차가 출발하거나 주차하면 바로 알려줘요."
            }
        )
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("DriveLog")
            .setContentText("출발·주차할 때 알려드려요")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setSilent(true)
            .build()
    }

    /** 상태 글은 알림에 띄우지 않고 앱 안(설정 화면)에서만 보여준다 */
    private fun updateStatus(text: String) {
        Prefs.statusText = text
    }

    private fun timeNow(): String =
        SimpleDateFormat("HH:mm", Locale.KOREA).format(Date())

    companion object {
        private const val CHANNEL_ID = "drivelog_bg"
        private const val NOTIF_ID = 1001
        const val ACTION_WAKE = "com.mini.drivelog.WAKE"
        @Volatile var instance: PollService? = null
        private const val ALERT_CHANNEL_ID = "drivelog_alert"
        private const val ALERT_ID = 1002

        private const val CHARGING_INTERVAL_MS = 60_000L
        private const val ACTIVE_INTERVAL_MS = 10_000L      // 주행·충전 중: 10초마다 위치 (지도 선이 도로를 따라가게)
        private const val IDLE_INTERVAL_MS = 15 * 60_000L    // 온라인 주차 중
        private const val WAKING_INTERVAL_MS = 2 * 60_000L   // 깨어나는 중
        private const val ASLEEP_INTERVAL_MS = 10 * 60_000L  // 수면/오프라인 (목록 확인만)
        private const val ERROR_INTERVAL_MS = 5 * 60_000L
        private const val LIVE_SILENT_MS = 90_000L
        private const val SIGNAL_IDLE_INTERVAL_MS = 60 * 60_000L // 서버 신호 켜짐: 주차 중엔 1시간에 한 번만
        private const val PARK_CONFIRM_MS = 2 * 60_000L      // 주차 확정 시간
        private const val OUTAGE_GIVE_UP_MS = 10 * 60_000L   // 주행 중 연결 끊김을 기다려 주는 시간

        fun start(context: Context) {
            Prefs.init(context)
            Prefs.serviceEnabled = true
            ContextCompat.startForegroundService(
                context, Intent(context, PollService::class.java)
            )
        }

        fun stop(context: Context) {
            Prefs.init(context)
            Prefs.serviceEnabled = false
            context.stopService(Intent(context, PollService::class.java))
        }
    }
}
