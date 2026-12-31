package com.mini.drivelog.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

/**
 * PC 앱(대시보드)이 서버에 묻던 api/trips, api/trips/<id>, api/current, api/settings를
 * 폰 안의 기록(DriveDb)으로 똑같은 모양으로 대답한다. 그래서 PC 앱 화면을 그대로 쓴다.
 */
object LocalDashboardApi {

    // PC 앱과 같은 주행 번호 형식: KST yyyyMMdd-HHmmss
    private val idFormat = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("Asia/Seoul")
    }

    fun tripId(ms: Long): String = synchronized(idFormat) { idFormat.format(ms) }

    /** path는 "trips", "trips/20261216-102328", "current", "settings" */
    fun handle(context: Context, path: String): String? {
        val db = DriveDb.get(context)
        runCatching { db.closeStaleDrives() } // 갱신이 끊긴 주행이 "주행 중"으로 남지 않게
        return when {
            path == "trips" -> trips(db).toString()
            path == "current" -> current(db)?.toString() ?: "null"
            path == "settings" -> settings().toString()
            path.startsWith("trips/") -> trip(db, path.removePrefix("trips/"))?.toString()
            else -> null
        }
    }

    private fun r1(v: Double) = (v * 10).roundToInt() / 10.0
    private fun r2(v: Double) = (v * 100).roundToInt() / 100.0

    private fun loc(lat: Double?, lng: Double?): Any =
        if (lat != null && lng != null) JSONObject().put("lat", lat).put("lng", lng) else JSONObject.NULL

    private fun summary(d: Drive): JSONObject {
        val end = d.endAt ?: d.startAt
        val dist = d.distanceKm?.takeIf { it >= 0 } ?: 0.0
        val durMin = maxOf(1, ((end - d.startAt) / 60000.0).roundToInt())
        val used = if (d.endBattery != null && d.endBattery >= 0 && d.startBattery >= 0)
            r1((d.startBattery - d.endBattery).toDouble()) else null
        val energy = d.energyKwhEst?.takeIf { it > -5 && it < 150 }?.let { r2(it) }
        return JSONObject()
            .put("id", tripId(d.startAt))
            .put("start", d.startAt)
            .put("end", end)
            .put("startLoc", loc(d.startLat, d.startLng))
            .put("endLoc", loc(d.endLat, d.endLng))
            .put("distanceKm", r1(dist))
            .put("durationMin", durMin)
            .put("avgSpeedKmh", (dist / durMin * 60).roundToInt())
            .put("maxSpeedKmh", d.maxSpeedKmh.roundToInt())
            .put("startBattery", if (d.startBattery >= 0) d.startBattery else JSONObject.NULL)
            .put("endBattery", d.endBattery?.takeIf { it >= 0 } ?: JSONObject.NULL)
            .put("batteryUsed", used ?: JSONObject.NULL)
            .put("energyUsedKwh", energy ?: JSONObject.NULL)
            .put("whPerKm", if (energy != null && dist >= 0.5) (energy * 1000 / dist).roundToInt() else JSONObject.NULL)
    }

    /**
     * 같은 자리가 겹쳐 기록된 점을 없앤다.
     * 차는 위치와 속도를 따로 보내서, 속도만 왔을 때 직전 위치가 한 번 더 기록된다. 그대로 재생하면
     * '5초 멈춤 → 5초에 두 배로 건너뜀'이 반복돼 뚝뚝 끊겨 보인다 (12/30 사용자 영상).
     * 같은 자리에서 속도 0이 다시 기록됐으면 진짜 정차이므로 그 시각까지 서 있던 것으로 남긴다.
     * 기록에 없는 정차는 절대 만들어 넣지 않는다.
     */
    internal fun withoutRepeats(all: List<Position>): List<Position> {
        val out = ArrayList<Position>(all.size)
        var i = 0
        while (i < all.size) {
            val a = all[i]
            var j = i
            while (j + 1 < all.size && all[j + 1].lat == a.lat && all[j + 1].lng == a.lng) j++
            out += a
            val next = all.getOrNull(j + 1)
            if (next == null) {
                if (j > i) out += all[j] // 마지막 자리: 끝난 시각과 지금 속도를 살린다
            } else {
                // 멈춤은 "같은 자리에서 속도 0"이 실제로 다시 기록된 때까지만. 기록 간격이 길다는 이유로
                // 멈췄다고 지어내면 30초마다 기록된 주행이 20초 정지 + 10초 급이동으로 보인다.
                val stopped = (j downTo i + 1).firstOrNull { all[it].speedKmh < 1.0 }
                if (stopped != null) {
                    val until = minOf(all[stopped].timestampMs, next.timestampMs - 10_000L)
                    if (until > a.timestampMs) out += a.copy(timestampMs = until, speedKmh = 0.0)
                }
            }
            i = j + 1
        }
        return out
    }

    private fun points(db: DriveDb, driveId: Long): JSONArray {
        val arr = JSONArray()
        for (p in withoutRepeats(db.positionsForDrive(driveId))) {
            arr.put(JSONArray().put(p.timestampMs).put(p.lat).put(p.lng).put(p.speedKmh.roundToInt()))
        }
        return arr
    }

    private fun trips(db: DriveDb): JSONArray {
        val arr = JSONArray()
        db.listDrives(100_000).filter { it.endAt != null }.sortedByDescending { it.startAt }
            .forEach { arr.put(summary(it)) }
        return arr
    }

    private fun trip(db: DriveDb, id: String): JSONObject? {
        val d = db.listDrives(100_000).firstOrNull { it.endAt != null && tripId(it.startAt) == id } ?: return null
        return summary(d).put("points", points(db, d.id))
    }

    private fun current(db: DriveDb): JSONObject? {
        val d = db.openDrive() ?: return null
        val pts = points(db, d.id)
        val last = if (pts.length() > 0) pts.getJSONArray(pts.length() - 1) else null
        val live = JSONObject()
            .put("battery", Prefs.lastBatteryLevel.takeIf { it >= 0 } ?: JSONObject.NULL)
            .put("speedKmh", last?.optDouble(3) ?: JSONObject.NULL)
            .put("odometerKm", Prefs.lastOdometerKm.takeIf { it >= 0 } ?: JSONObject.NULL)
            .put("location", if (last != null) JSONObject().put("lat", last.getDouble(1)).put("lng", last.getDouble(2)) else JSONObject.NULL)
            .put("updatedAt", Prefs.lastSyncAt)
        return JSONObject()
            .put("id", tripId(d.startAt))
            .put("start", d.startAt)
            .put("startLoc", loc(d.startLat, d.startLng))
            .put("startOdoKm", if (d.startOdometerKm >= 0) d.startOdometerKm else JSONObject.NULL)
            .put("startBattery", if (d.startBattery >= 0) d.startBattery else JSONObject.NULL)
            .put("maxSpeedKmh", d.maxSpeedKmh)
            .put("points", pts)
            .put("live", live)
    }

    /** 같이 보는 지인의 폰이 물어본 기록 (from 이후 것만). starts가 없으면 목록, 있으면 그 주행들의 전체 경로 */
    fun shareAnswer(context: Context, from: Long, starts: List<Long>?): JSONObject {
        val db = DriveDb.get(context)
        val drives = db.listDrives(100_000).filter { it.startAt >= from }
        fun n(v: Any?): Any = v ?: JSONObject.NULL
        if (starts == null) {
            return JSONObject()
                .put("car", Prefs.vehicleName).put("vin", Prefs.vin.takeLast(6)).put("capacity", Prefs.batteryCapacityKwh)
                .put("drives", JSONArray().also { a -> drives.forEach { a.put(JSONArray().put(it.startAt).put(it.endAt)) } })
                .put("charges", JSONArray().also { a ->
                    db.listCharges(100_000).filter { it.startAt >= from }.forEach {
                        a.put(JSONArray().put(it.startAt).put(it.endAt).put(it.energyAddedKwh).put(it.startBattery).put(n(it.endBattery)).put(n(it.lat)).put(n(it.lng)))
                    }
                })
        }
        val want = starts.toSet()
        return JSONObject().put("trips", JSONArray().also { a ->
            drives.filter { it.startAt in want }.take(10).forEach { d ->
                a.put(JSONObject()
                    .put("start", d.startAt).put("end", d.endAt)
                    .put("startLoc", loc(d.startLat, d.startLng)).put("endLoc", loc(d.endLat, d.endLng))
                    .put("startOdoKm", d.startOdometerKm).put("endOdoKm", n(d.endOdometerKm)).put("distanceKm", n(d.distanceKm))
                    .put("maxSpeedKmh", d.maxSpeedKmh).put("startBattery", d.startBattery).put("endBattery", n(d.endBattery)).put("energyUsedKwh", n(d.energyKwhEst))
                    .put("points", JSONArray().also { p -> db.positionsForDrive(d.id).forEach { p.put(JSONArray().put(it.timestampMs).put(it.lat).put(it.lng).put(it.speedKmh)) } }))
            }
        })
    }

    private fun settings(): JSONObject {
        val vin = Prefs.vin
        return JSONObject()
            .put("carName", Prefs.vehicleName.ifBlank { "내 테슬라" })
            .put("guest", Prefs.guest)
            .put("vin", if (vin.length >= 6) "…" + vin.takeLast(6) else vin)
            // PC 앱과 같은 카카오 지도 키. 카카오 개발자 사이트에 이 앱 주소가 등록돼 있지 않으면
            // 대시보드가 알아서 다른 지도(OpenStreetMap)로 바꿔 그린다.
            .put("kakaoJsKey", "af39b1377c32ebe7749f47df5a58e8dd")
    }
}
