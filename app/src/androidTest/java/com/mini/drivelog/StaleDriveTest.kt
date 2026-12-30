package com.mini.drivelog

import android.content.ContentValues
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mini.drivelog.data.DriveDb
import com.mini.drivelog.data.LocalDashboardApi
import com.mini.drivelog.data.Prefs
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 2026-12-27 실제 사례: 어제 출발한 주행이 18분 뒤 갱신이 끊겨 하루 뒤에도 "주행 중"으로 보였다 */
@RunWith(AndroidJUnit4::class)
class StaleDriveTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun open(db: DriveDb, start: Long, last: Long): Long {
        val id = db.writableDatabase.insert("drives", null, ContentValues().apply {
            put("start_at", start); put("start_odometer_km", 1000.0); put("start_lat", 37.60); put("start_lng", 127.13)
            put("start_battery", 84)
        })
        for ((i, ts) in listOf(start, (start + last) / 2, last).withIndex())
            db.writableDatabase.insert("positions", null, ContentValues().apply {
                put("drive_id", id); put("ts", ts); put("lat", 37.60 + i * 0.01); put("lng", 127.13); put("speed_kmh", 30.0)
            })
        return id
    }

    @Test fun staleDriveIsClosedAtLastPosition() {
        Prefs.init(ctx); val db = DriveDb.get(ctx)
        db.writableDatabase.execSQL("DELETE FROM drives WHERE end_at IS NULL")
        val start = System.currentTimeMillis() - 24 * 3600_000L; val last = start + 18 * 60_000L
        val id = open(db, start, last)
        Prefs.currentDriveId = id; Prefs.lastOdometerKm = 1006.0; Prefs.lastBatteryLevel = 80
        assertEquals("null", LocalDashboardApi.handle(ctx, "current"))
        val d = db.getDrive(id)!!
        assertEquals(last, d.endAt); assertEquals(6.0, d.distanceKm!!, 0.01); assertEquals(80, d.endBattery)
        assertEquals(37.62, d.endLat!!, 1e-6); assertEquals(-1L, Prefs.currentDriveId)
    }

    @Test fun liveDriveStaysOpenAndOlderOrphanCloses() {
        Prefs.init(ctx); val db = DriveDb.get(ctx)
        db.writableDatabase.execSQL("DELETE FROM drives WHERE end_at IS NULL")
        val now = System.currentTimeMillis()
        val old = open(db, now - 3600_000L, now - 1200_000L); val live = open(db, now - 600_000L, now - 9 * 60_000L)
        Prefs.currentDriveId = live
        assertEquals(listOf(old), db.closeStaleDrives())
        assertNull(db.getDrive(live)!!.endAt)
        assertEquals(2.22, db.getDrive(old)!!.distanceKm!!, 0.05)
        Prefs.currentDriveId = -1L; db.writableDatabase.delete("drives", "id=?", arrayOf(live.toString()))
    }

    /** 12/30 영상: 위치·속도가 따로 와서 같은 자리가 두 번씩 기록 → 재생이 멈췄다 건너뛰기를 반복 */
    @Test fun replayMovesEvenlyWithoutRepeatedPoints() {
        Prefs.init(ctx); val db = DriveDb.get(ctx)
        val t0 = System.currentTimeMillis() - 40 * 24 * 3600_000L
        val id = db.writableDatabase.insert("drives", null, ContentValues().apply {
            put("start_at", t0); put("end_at", t0 + 200_000L); put("start_odometer_km", 1.0); put("start_battery", 50)
        })
        fun add(sec: Int, step: Int, v: Double) = db.writableDatabase.insert("positions", null, ContentValues().apply {
            put("drive_id", id); put("ts", t0 + sec * 1000L); put("lat", 37.60 + step * 0.001); put("lng", 127.13); put("speed_kmh", v)
        })
        for (k in 0..5) { add(k * 10, k, 40.0); add(k * 10 + 5, k, 40.0) }      // 10초마다 이동 + 5초 뒤 속도만
        for (sec in listOf(85, 115)) add(sec, 5, 0.0)                           // 신호 대기 (30초마다 다시 알림)
        for (k in 6..8) { add(120 + (k - 6) * 10, k, 40.0); add(125 + (k - 6) * 10, k, 40.0) }
        val pts = org.json.JSONObject(LocalDashboardApi.handle(ctx, "trips/" + LocalDashboardApi.tripId(t0))!!).getJSONArray("points")
        val moves = (1 until pts.length()).map { i ->
            val a = pts.getJSONArray(i - 1); val b = pts.getJSONArray(i)
            Triple((b.getLong(0) - a.getLong(0)) / 1000, Math.round((b.getDouble(1) - a.getDouble(1)) * 1000).toInt(), i)
        }.map { it.first to it.second }
        assertEquals(List(5) { 10L to 1 } + listOf(60L to 0) + List(3) { 10L to 1 } + listOf(5L to 0), moves)
        db.writableDatabase.delete("drives", "id=?", arrayOf(id.toString()))
    }

    /** 30초마다 한 번 기록된 주행: 달리는 중에 가짜 멈춤이 끼면 안 된다 (6.3.1~6.4 버그). */
    @Test fun replayNeverInventsAStopBetweenSparsePoints() {
        val t0 = 1_700_000_000_000L
        fun p(sec: Int, step: Int, v: Double) = com.mini.drivelog.data.Position(t0 + sec * 1000L, 37.60 + step * 0.001, 127.13, v)
        fun gaps(l: List<com.mini.drivelog.data.Position>) = l.zipWithNext { a, b ->
            (b.timestampMs - a.timestampMs) / 1000 to Math.round((b.lat - a.lat) * 1000).toInt() }
        // 달리는 중 30초 간격 → 그대로
        assertEquals(List(5) { 30L to 1 }, gaps(LocalDashboardApi.withoutRepeats((0..5).map { p(it * 30, it, 35.0) })))
        // 같은 자리가 겹쳐 적혔어도 달리는 속도면 멈춤이 아니다
        assertEquals(listOf(30L to 1), gaps(LocalDashboardApi.withoutRepeats(listOf(p(0, 0, 35.0), p(20, 0, 35.0), p(30, 1, 35.0)))))
        // 속도 0이 다시 기록된 진짜 신호 대기 → 그때까지만 멈춤
        assertEquals(listOf(30L to 0, 30L to 1), gaps(LocalDashboardApi.withoutRepeats(listOf(p(0, 0, 0.0), p(30, 0, 0.0), p(60, 1, 30.0)))))
    }
}
