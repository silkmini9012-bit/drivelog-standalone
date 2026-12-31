package com.mini.drivelog.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class Drive(
    val id: Long,
    val startAt: Long,
    val endAt: Long?,
    val startOdometerKm: Double,
    val endOdometerKm: Double?,
    val distanceKm: Double?,
    val startLat: Double?,
    val startLng: Double?,
    val endLat: Double?,
    val endLng: Double?,
    val maxSpeedKmh: Double,
    val startBattery: Int,
    val endBattery: Int?,
    val energyKwhEst: Double?
)

data class Charge(
    val id: Long,
    val startAt: Long,
    val endAt: Long?,
    val energyAddedKwh: Double,
    val startBattery: Int,
    val endBattery: Int?,
    val lat: Double?,
    val lng: Double?
)

data class Position(
    val timestampMs: Long,
    val lat: Double,
    val lng: Double,
    val speedKmh: Double
)

/**
 * 주행/충전 기록 로컬 DB (SQLiteOpenHelper).
 * Room/KSP 의존성을 피하려고 순수 SQLite로 구현했다.
 */
class DriveDb(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "drivelog.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE drives (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                start_at INTEGER NOT NULL,
                end_at INTEGER,
                start_odometer_km REAL NOT NULL,
                end_odometer_km REAL,
                distance_km REAL,
                start_lat REAL,
                start_lng REAL,
                end_lat REAL,
                end_lng REAL,
                max_speed_kmh REAL NOT NULL DEFAULT 0,
                start_battery INTEGER NOT NULL DEFAULT -1,
                end_battery INTEGER,
                energy_kwh_est REAL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE charges (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                start_at INTEGER NOT NULL,
                end_at INTEGER,
                energy_added_kwh REAL NOT NULL DEFAULT 0,
                start_battery INTEGER NOT NULL DEFAULT -1,
                end_battery INTEGER,
                lat REAL,
                lng REAL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE positions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                drive_id INTEGER NOT NULL,
                ts INTEGER NOT NULL,
                lat REAL NOT NULL,
                lng REAL NOT NULL,
                speed_kmh REAL NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_positions_drive ON positions(drive_id, ts)")
        db.execSQL("CREATE INDEX idx_drives_start ON drives(start_at DESC)")
        db.execSQL("CREATE INDEX idx_charges_start ON charges(start_at DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v1이 최초 버전이라 아직 마이그레이션 없음
    }

    // ---------------- 주행 ----------------

    fun startDrive(s: VehicleSnapshot): Long {
        val values = ContentValues().apply {
            put("start_at", System.currentTimeMillis())
            put("start_odometer_km", s.odometerKm)
            s.latitude?.let { put("start_lat", it) }
            s.longitude?.let { put("start_lng", it) }
            put("max_speed_kmh", s.speedKmh)
            put("start_battery", s.batteryLevel)
        }
        return writableDatabase.insert("drives", null, values)
    }

    fun updateDriveProgress(driveId: Long, s: VehicleSnapshot) {
        val db = writableDatabase
        db.execSQL(
            "UPDATE drives SET max_speed_kmh = MAX(max_speed_kmh, ?) WHERE id = ?",
            arrayOf(s.speedKmh, driveId)
        )
    }

    fun finishDrive(driveId: Long, s: VehicleSnapshot, batteryCapacityKwh: Double) {
        val drive = getDrive(driveId) ?: return
        val distance = if (s.odometerKm >= 0 && drive.startOdometerKm >= 0) {
            (s.odometerKm - drive.startOdometerKm).coerceAtLeast(0.0)
        } else null
        val energy = if (drive.startBattery >= 0 && s.batteryLevel >= 0) {
            ((drive.startBattery - s.batteryLevel).coerceAtLeast(0) / 100.0) * batteryCapacityKwh
        } else null
        val values = ContentValues().apply {
            put("end_at", System.currentTimeMillis())
            if (s.odometerKm >= 0) put("end_odometer_km", s.odometerKm)
            distance?.let { put("distance_km", it) }
            s.latitude?.let { put("end_lat", it) }
            s.longitude?.let { put("end_lng", it) }
            if (s.batteryLevel >= 0) put("end_battery", s.batteryLevel)
            energy?.let { put("energy_kwh_est", it) }
        }
        writableDatabase.update("drives", values, "id = ?", arrayOf(driveId.toString()))
    }

    fun getDrive(id: Long): Drive? {
        readableDatabase.query("drives", null, "id = ?", arrayOf(id.toString()), null, null, null)
            .use { c -> return if (c.moveToFirst()) c.toDrive() else null }
    }

    /**
     * 갱신이 끊긴 주행을 '마지막으로 받은 위치'의 시각·장소로 마감한다.
     * (앱이 껐다 켜져 최근 차 정보가 메모리에 없어도 마감할 수 있게)
     */
    fun closeFromLastPosition(driveId: Long, odometerKm: Double, battery: Int, batteryCapacityKwh: Double) {
        val d = getDrive(driveId) ?: return
        if (d.endAt != null) return
        val pts = positionsForDrive(driveId)
        val last = pts.lastOrNull()
        val distance = if (odometerKm >= 0 && d.startOdometerKm >= 0 && odometerKm >= d.startOdometerKm) {
            odometerKm - d.startOdometerKm
        } else {
            val r = FloatArray(1)
            pts.zipWithNext().sumOf { (a, b) ->
                android.location.Location.distanceBetween(a.lat, a.lng, b.lat, b.lng, r); r[0].toDouble()
            } / 1000.0
        }
        val values = ContentValues().apply {
            put("end_at", maxOf(last?.timestampMs ?: d.startAt, d.startAt + 1000L))
            put("distance_km", distance)
            if (odometerKm >= 0) put("end_odometer_km", odometerKm)
            (last?.lat ?: d.startLat)?.let { put("end_lat", it) }
            (last?.lng ?: d.startLng)?.let { put("end_lng", it) }
            if (battery >= 0) {
                put("end_battery", battery)
                if (d.startBattery >= 0) put("energy_kwh_est", (d.startBattery - battery).coerceAtLeast(0) / 100.0 * batteryCapacityKwh)
            }
        }
        writableDatabase.update("drives", values, "id = ? AND end_at IS NULL", arrayOf(driveId.toString()))
    }

    /** 15분 넘게 위치가 안 들어온 '주행 중' 기록을 모두 마감한다. 반환: 마감한 주행 id들 */
    fun closeStaleDrives(now: Long = System.currentTimeMillis()): List<Long> {
        val open = mutableListOf<Drive>()
        readableDatabase.query("drives", null, "end_at IS NULL", null, null, null, "start_at DESC")
            .use { c -> while (c.moveToNext()) open += c.toDrive() }
        val closed = mutableListOf<Long>()
        open.forEachIndexed { i, d ->
            val lastAt = positionsForDrive(d.id).lastOrNull()?.timestampMs ?: d.startAt
            // 더 새 주행이 이미 있으면 이 기록은 버려진 것 → 바로 마감
            if (i == 0 && now - lastAt < STALE_DRIVE_MS) return@forEachIndexed
            val mine = d.id == Prefs.currentDriveId
            // 저장된 주행거리·배터리는 '가장 최근 주행'의 값일 때만 믿을 수 있다
            closeFromLastPosition(d.id, if (mine) Prefs.lastOdometerKm else -1.0, if (mine) Prefs.lastBatteryLevel else -1, Prefs.batteryCapacityKwh)
            if (mine) Prefs.currentDriveId = -1L
            closed += d.id
        }
        return closed
    }

    /** 아직 안 끝난(주행 중) 기록. 없으면 null */
    fun openDrive(): Drive? =
        readableDatabase.query(
            "drives", null, "end_at IS NULL", null, null, null, "start_at DESC", "1"
        ).use { c -> if (c.moveToNext()) c.toDrive() else null }

    fun listDrives(limit: Int = 500): List<Drive> {
        val result = mutableListOf<Drive>()
        readableDatabase.query(
            "drives", null, "end_at IS NOT NULL", null, null, null,
            "start_at DESC", limit.toString()
        ).use { c -> while (c.moveToNext()) result += c.toDrive() }
        return result
    }

    // ---------------- 충전 ----------------

    fun startCharge(s: VehicleSnapshot): Long {
        val values = ContentValues().apply {
            put("start_at", System.currentTimeMillis())
            put("energy_added_kwh", s.chargeEnergyAddedKwh)
            put("start_battery", s.batteryLevel)
            s.latitude?.let { put("lat", it) }
            s.longitude?.let { put("lng", it) }
        }
        return writableDatabase.insert("charges", null, values)
    }

    fun updateChargeProgress(chargeId: Long, s: VehicleSnapshot) {
        val values = ContentValues().apply {
            put("energy_added_kwh", s.chargeEnergyAddedKwh)
            if (s.batteryLevel >= 0) put("end_battery", s.batteryLevel)
        }
        writableDatabase.update("charges", values, "id = ?", arrayOf(chargeId.toString()))
    }

    fun finishCharge(chargeId: Long, s: VehicleSnapshot) {
        val values = ContentValues().apply {
            put("end_at", System.currentTimeMillis())
            put("energy_added_kwh", s.chargeEnergyAddedKwh)
            if (s.batteryLevel >= 0) put("end_battery", s.batteryLevel)
        }
        writableDatabase.update("charges", values, "id = ?", arrayOf(chargeId.toString()))
    }

    fun listCharges(limit: Int = 500): List<Charge> {
        val result = mutableListOf<Charge>()
        readableDatabase.query(
            "charges", null, "end_at IS NOT NULL", null, null, null,
            "start_at DESC", limit.toString()
        ).use { c -> while (c.moveToNext()) result += c.toCharge() }
        return result
    }

    // ---------------- 위치 ----------------

    /**
     * 기존 PC 앱의 주행 기록(JSON 배열: id,start,end,startLoc,endLoc,startOdoKm,endOdoKm,distanceKm,
     * maxSpeedKmh,startBattery,endBattery,energyUsedKwh,points[[ts,lat,lng,speed]])을 합친다.
     * 이 앱에 이미 같은 시간대 주행이 있으면 그 주행은 건너뛴다(중복 방지). 반환: (추가, 건너뜀)
     */
    fun importOldTrips(arr: org.json.JSONArray): Pair<Int, Int> {
        var added = 0; var skipped = 0
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (i in 0 until arr.length()) {
                val t = arr.optJSONObject(i) ?: continue
                val start = t.optLong("start", 0L); val end = t.optLong("end", 0L)
                if (start <= 0L || end <= start) { skipped++; continue }
                val dup = db.rawQuery(
                    "SELECT 1 FROM drives WHERE start_at < ? AND COALESCE(end_at, ?) > ? LIMIT 1",
                    arrayOf(end.toString(), Long.MAX_VALUE.toString(), start.toString())
                ).use { it.moveToFirst() }
                if (dup) { skipped++; continue }
                fun d(k: String): Double? = if (t.isNull(k) || !t.has(k)) null else t.optDouble(k).takeIf { !it.isNaN() }
                val sl = t.optJSONObject("startLoc"); val el = t.optJSONObject("endLoc")
                val v = ContentValues().apply {
                    put("start_at", start); put("end_at", end)
                    put("start_odometer_km", d("startOdoKm") ?: -1.0)
                    d("endOdoKm")?.let { put("end_odometer_km", it) }
                    d("distanceKm")?.let { put("distance_km", it) }
                    sl?.let { put("start_lat", it.optDouble("lat")); put("start_lng", it.optDouble("lng")) }
                    el?.let { put("end_lat", it.optDouble("lat")); put("end_lng", it.optDouble("lng")) }
                    put("max_speed_kmh", d("maxSpeedKmh") ?: 0.0)
                    put("start_battery", d("startBattery")?.let { Math.round(it).toInt() } ?: -1)
                    d("endBattery")?.let { put("end_battery", Math.round(it).toInt()) }
                    d("energyUsedKwh")?.let { put("energy_kwh_est", it) }
                }
                val id = db.insert("drives", null, v)
                val pts = t.optJSONArray("points")
                if (pts != null) for (k in 0 until pts.length()) {
                    val p = pts.optJSONArray(k) ?: continue
                    if (p.length() < 3) continue
                    db.insert("positions", null, ContentValues().apply {
                        put("drive_id", id); put("ts", p.optLong(0)); put("lat", p.optDouble(1)); put("lng", p.optDouble(2))
                        put("speed_kmh", if (p.length() > 3) p.optDouble(3, 0.0) else 0.0)
                    })
                }
                added++
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return added to skipped
    }

    fun hasDrive(start: Long, end: Long): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM drives WHERE start_at = ? AND end_at = ? LIMIT 1", arrayOf(start.toString(), end.toString())).use { it.moveToFirst() }

    /** (같이 보는 폰) 차 주인의 기록이 원본. 이 폰이 따로 적은 같은 시간대의 끝난 주행은 주인 것으로 바꾼다 */
    fun putShared(arr: org.json.JSONArray): Int {
        var n = 0
        for (i in 0 until arr.length()) {
            val t = arr.optJSONObject(i) ?: continue
            val start = t.optLong("start"); val end = t.optLong("end")
            if (start <= 0L || end <= start) continue
            val w = writableDatabase
            w.beginTransaction()
            try {
                val old = "SELECT id FROM drives WHERE end_at IS NOT NULL AND start_at < $end AND end_at > $start"
                w.execSQL("DELETE FROM positions WHERE drive_id IN ($old)")
                w.execSQL("DELETE FROM drives WHERE id IN ($old)")
                n += importOldTrips(org.json.JSONArray().put(t)).first
                w.setTransactionSuccessful()
            } finally { w.endTransaction() }
        }
        return n
    }

    fun putSharedCharges(arr: org.json.JSONArray) {
        val w = writableDatabase
        w.beginTransaction()
        try {
            for (i in 0 until arr.length()) {
                val c = arr.optJSONArray(i) ?: continue
                val start = c.optLong(0); val end = c.optLong(1)
                if (start <= 0L || end < start) continue
                w.execSQL("DELETE FROM charges WHERE end_at IS NOT NULL AND start_at <= $end AND end_at >= $start")
                w.insert("charges", null, ContentValues().apply {
                    put("start_at", start); put("end_at", end); put("energy_added_kwh", c.optDouble(2, 0.0)); put("start_battery", c.optInt(3, -1))
                    if (!c.isNull(4)) put("end_battery", c.optInt(4))
                    if (!c.isNull(5) && !c.isNull(6)) { put("lat", c.optDouble(5)); put("lng", c.optDouble(6)) }
                })
            }
            w.setTransactionSuccessful()
        } finally { w.endTransaction() }
    }

    fun isEmpty(): Boolean = readableDatabase.rawQuery("SELECT 1 FROM drives UNION ALL SELECT 1 FROM charges LIMIT 1", null).use { !it.moveToFirst() }

    /** 같이 보기가 끝나면 받은 기록을 모두 지운다 */
    fun clearAll() { listOf("positions", "drives", "charges").forEach { writableDatabase.execSQL("DELETE FROM $it") } }

    fun addPosition(driveId: Long, s: VehicleSnapshot, atMs: Long = System.currentTimeMillis()) {
        val lat = s.latitude ?: return
        val lng = s.longitude ?: return
        val values = ContentValues().apply {
            put("drive_id", driveId)
            put("ts", atMs)
            put("lat", lat)
            put("lng", lng)
            put("speed_kmh", s.speedKmh)
        }
        writableDatabase.insert("positions", null, values)
    }

    fun positionsForDrive(driveId: Long): List<Position> {
        val result = mutableListOf<Position>()
        readableDatabase.query(
            "positions", arrayOf("ts", "lat", "lng", "speed_kmh"),
            "drive_id = ?", arrayOf(driveId.toString()), null, null, "ts ASC"
        ).use { c ->
            while (c.moveToNext()) {
                result += Position(
                    timestampMs = c.getLong(0),
                    lat = c.getDouble(1),
                    lng = c.getDouble(2),
                    speedKmh = c.getDouble(3)
                )
            }
        }
        return result
    }

    // ---------------- 커서 변환 ----------------

    private fun android.database.Cursor.toDrive(): Drive {
        fun nullableDouble(col: String): Double? {
            val i = getColumnIndexOrThrow(col)
            return if (isNull(i)) null else getDouble(i)
        }
        fun nullableLong(col: String): Long? {
            val i = getColumnIndexOrThrow(col)
            return if (isNull(i)) null else getLong(i)
        }
        fun nullableInt(col: String): Int? {
            val i = getColumnIndexOrThrow(col)
            return if (isNull(i)) null else getInt(i)
        }
        return Drive(
            id = getLong(getColumnIndexOrThrow("id")),
            startAt = getLong(getColumnIndexOrThrow("start_at")),
            endAt = nullableLong("end_at"),
            startOdometerKm = getDouble(getColumnIndexOrThrow("start_odometer_km")),
            endOdometerKm = nullableDouble("end_odometer_km"),
            distanceKm = nullableDouble("distance_km"),
            startLat = nullableDouble("start_lat"),
            startLng = nullableDouble("start_lng"),
            endLat = nullableDouble("end_lat"),
            endLng = nullableDouble("end_lng"),
            maxSpeedKmh = getDouble(getColumnIndexOrThrow("max_speed_kmh")),
            startBattery = getInt(getColumnIndexOrThrow("start_battery")),
            endBattery = nullableInt("end_battery"),
            energyKwhEst = nullableDouble("energy_kwh_est")
        )
    }

    private fun android.database.Cursor.toCharge(): Charge {
        fun nullableDouble(col: String): Double? {
            val i = getColumnIndexOrThrow(col)
            return if (isNull(i)) null else getDouble(i)
        }
        fun nullableLong(col: String): Long? {
            val i = getColumnIndexOrThrow(col)
            return if (isNull(i)) null else getLong(i)
        }
        fun nullableInt(col: String): Int? {
            val i = getColumnIndexOrThrow(col)
            return if (isNull(i)) null else getInt(i)
        }
        return Charge(
            id = getLong(getColumnIndexOrThrow("id")),
            startAt = getLong(getColumnIndexOrThrow("start_at")),
            endAt = nullableLong("end_at"),
            energyAddedKwh = getDouble(getColumnIndexOrThrow("energy_added_kwh")),
            startBattery = getInt(getColumnIndexOrThrow("start_battery")),
            endBattery = nullableInt("end_battery"),
            lat = nullableDouble("lat"),
            lng = nullableDouble("lng")
        )
    }

    companion object {
        private const val STALE_DRIVE_MS = 15 * 60_000L // 연결 끊김을 기다리는 10분보다 길게
        @Volatile
        private var instance: DriveDb? = null

        fun get(context: Context): DriveDb =
            instance ?: synchronized(this) {
                instance ?: DriveDb(context).also { instance = it }
            }
    }
}
