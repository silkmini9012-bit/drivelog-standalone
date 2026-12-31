package com.mini.drivelog.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 같이 보는 폰: 차 주인 폰의 기록과 똑같이 맞춘다. 없는 주행만 최신 것부터 10개씩 받는다 */
object GuestSync {
    private val lock = Mutex()
    /** 화면에 보여줄 진행 상황 */
    val status = MutableStateFlow("")
    /** 같이 보기가 끝날 때마다 1씩 늘어남 → 화면이 처음으로 돌아감 */
    val ended = MutableStateFlow(0)

    suspend fun run(context: Context): Boolean = lock.withLock {
        if (!Prefs.guest) return@withLock false
        val db = DriveDb.get(context)
        try {
            if (Prefs.guestSyncedAt == 0L) status.value = "차 주인 폰에서 지난 기록을 받고 있어요…"
            val list = SignalServer.history()
            if (!Prefs.guest) return@withLock false
            Prefs.vehicleName = list.optString("car"); Prefs.vin = list.optString("vin")
            list.optDouble("capacity").takeIf { it > 10 && it < 300 }?.let { Prefs.batteryCapacityKwh = it }
            list.optJSONArray("charges")?.let { db.putSharedCharges(it) }
            val a = list.getJSONArray("drives")
            val need = (0 until a.length()).map { a.getJSONArray(it) }.map { it.getLong(0) to it.getLong(1) }.filter { (s, e) -> !db.hasDrive(s, e) }.map { it.first }
            var done = 0
            need.chunked(10).forEach { part ->
                if (need.size > 3) status.value = "지난 기록 받는 중 $done / ${need.size}"
                val trips = SignalServer.history(part).getJSONArray("trips")
                if (!Prefs.guest) return@withLock false // 받는 사이 끝났으면 저장하지 않음
                db.putShared(trips)
                done += part.size
            }
            Prefs.guestSyncedAt = System.currentTimeMillis()
            status.value = "기록을 모두 받았어요"
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            status.value = if (e is SignalServer.ServerException) e.message.orEmpty() else "기록을 받다가 멈췄어요. 저절로 다시 받아요."
            false
        }
    }

    /** 같이 보기 끝: 이 폰에 받아 둔 남의 차 기록을 지우고 처음 상태로 */
    fun end(context: Context) {
        if (!Prefs.guest) return
        Prefs.clearGuest()
        DriveDb.get(context).clearAll()
        status.value = ""
        ended.value++
    }
}
