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
}
