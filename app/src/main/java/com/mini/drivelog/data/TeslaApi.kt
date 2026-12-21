package com.mini.drivelog.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Tesla API 호출 실패. code=0이면 네트워크 오류. */
class TeslaApiException(val code: Int, message: String) : Exception(message) {
    val isVehicleAsleep: Boolean get() = code == 408
    val isUnauthorized: Boolean get() = code == 401
}

data class VehicleInfo(
    val vin: String,
    val displayName: String,
    val state: String
)

/** vehicle_data 응답에서 뽑은 핵심 값. 단위는 km, km/h로 변환 완료. */
data class VehicleSnapshot(
    val timestampMs: Long,
    val shiftState: String?,          // D / R / N / P / null
    val speedKmh: Double,
    val latitude: Double?,
    val longitude: Double?,
    val heading: Double?,
    val batteryLevel: Int,
    val chargingState: String?,       // Charging / Complete / Disconnected / Stopped / NoPower
    val chargeEnergyAddedKwh: Double,
    val odometerKm: Double,
    val vehicleName: String?
)

/**
 * Tesla Fleet API 클라이언트 (OkHttp + org.json).
 * 지역: 북미/아시아태평양(한국 포함) fleet-api.prd.na.vn.cloud.tesla.com
 */
object TeslaApi {
    const val FLEET_BASE = "https://fleet-api.prd.na.vn.cloud.tesla.com"
    const val AUTH_BASE = "https://fleet-auth.prd.vn.cloud.tesla.com"
    // 자동 테스트에서 가짜 테슬라 서버로 바꾸기 위한 주소 (평소에는 위 실제 주소)
    @Volatile var fleetBase: String = FLEET_BASE
    @Volatile var authBase: String = AUTH_BASE
    const val SCOPES = "openid offline_access vehicle_device_data vehicle_location"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    // ------------------------------------------------------------------
    // 토큰
    // ------------------------------------------------------------------

    /** 파트너 토큰(client_credentials). 파트너 등록에만 쓴다. */
    suspend fun partnerToken(clientId: String, clientSecret: String): String {
        val body = FormBody.Builder()
            .add("grant_type", "client_credentials")
            .add("client_id", clientId)
            .add("client_secret", clientSecret)
            // 파트너 등록에는 차량 권한이 필요 없다. openid만 요청해야
            // 앱에 없는 스코프를 요구해서 invalid_scope로 거절당하지 않는다.
            .add("scope", "openid")
            .add("audience", FLEET_BASE)
            .build()
        val json = postForm("$authBase/oauth2/v3/token", body, bearer = null)
        return json.optString("access_token").ifEmpty {
            throw TeslaApiException(0, "파트너 토큰 응답에 access_token이 없습니다: $json")
        }
    }

    /** 파트너 계정 등록. Tesla가 도메인의 공개키를 가져가 검증한다. */
    suspend fun registerPartner(partnerToken: String, domain: String): JSONObject {
        val payload = JSONObject().put("domain", domain).toString()
        val request = Request.Builder()
            .url("$fleetBase/api/1/partner_accounts")
            .header("Authorization", "Bearer $partnerToken")
            .post(payload.toRequestBody("application/json".toMediaType()))
            .build()
        return executeJson(request)
    }

    /** OAuth authorization code → 토큰 교환. 결과를 Prefs에 저장한다. */
    suspend fun exchangeCode(code: String, redirectUri: String) {
        val body = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("client_id", Prefs.clientId)
            .add("client_secret", Prefs.clientSecret)
            .add("code", code)
            .add("redirect_uri", redirectUri)
            .add("audience", FLEET_BASE)
            .build()
        val json = postForm("$authBase/oauth2/v3/token", body, bearer = null)
        saveTokens(json)
    }

    /** refresh token으로 access token 갱신. */
    suspend fun refreshTokens() {
        val refresh = Prefs.refreshToken
        if (refresh.isEmpty()) throw TeslaApiException(401, "refresh token이 없습니다. 다시 로그인하세요.")
        val body = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("client_id", Prefs.clientId)
            .add("client_secret", Prefs.clientSecret)
            .add("refresh_token", refresh)
            .build()
        val json = postForm("$authBase/oauth2/v3/token", body, bearer = null)
        saveTokens(json)
    }

    private fun saveTokens(json: JSONObject) {
        val access = json.optString("access_token")
        if (access.isEmpty()) throw TeslaApiException(0, "토큰 응답이 비어 있습니다: $json")
        Prefs.accessToken = access
        val refresh = json.optString("refresh_token")
        if (refresh.isNotEmpty()) Prefs.refreshToken = refresh
        val expiresInSec = json.optLong("expires_in", 8 * 60 * 60L)
        Prefs.tokenExpiresAt = System.currentTimeMillis() + expiresInSec * 1000L
    }

    /** 만료 5분 전이면 미리 갱신한 access token을 반환한다. */
    suspend fun validAccessToken(): String {
        val now = System.currentTimeMillis()
        if (Prefs.accessToken.isEmpty() || now > Prefs.tokenExpiresAt - 5 * 60 * 1000L) {
            refreshTokens()
        }
        return Prefs.accessToken
    }

    // ------------------------------------------------------------------
    // 차량
    // ------------------------------------------------------------------

    suspend fun listVehicles(): List<VehicleInfo> {
        val json = getJson("$fleetBase/api/1/vehicles")
        val arr = json.optJSONArray("response") ?: return emptyList()
        val result = mutableListOf<VehicleInfo>()
        for (i in 0 until arr.length()) {
            val v = arr.optJSONObject(i) ?: continue
            val vin = v.optString("vin").trim()
            // VIN이 빈 차량은 조회할 수 없으므로 목록에서 제외한다
            if (vin.isEmpty()) continue
            result += VehicleInfo(
                vin = vin,
                displayName = v.optString("display_name").ifEmpty { vin },
                state = v.optString("state")
            )
        }
        return result
    }

    /**
     * 차량 데이터 조회. 차를 깨우지 않는다(wake_up 호출 없음).
     * 차가 자고 있으면 408 TeslaApiException이 던져진다.
     */
    suspend fun vehicleData(vin: String): VehicleSnapshot {
        // 세미콜론은 반드시 %3B로 보낸다. 그대로 보내면 테슬라가 첫 항목(drive_state)만 돌려줘서
        // 위치·배터리·주행거리(odometer)가 통째로 빠졌다 (4.0 실제 기록: 거리 0, 배터리 -, 위치 없음)
        val url = "$fleetBase/api/1/vehicles/$vin/vehicle_data" +
            "?endpoints=drive_state%3Bcharge_state%3Bvehicle_state%3Blocation_data"
        val json = getJson(url)
        val r = json.optJSONObject("response")
            ?: throw TeslaApiException(0, "vehicle_data 응답이 비어 있습니다.")
        // 진단용: 어떤 묶음이 왔는지만 기록 (값은 저장 안 함)
        Prefs.lastDataSections = listOf("drive_state", "charge_state", "vehicle_state")
            .joinToString(" ") { k -> if (r.has(k)) "$k✓" else "$k✗" } +
            " 위치" + (if (r.optJSONObject("drive_state")?.isNull("latitude") == false) "✓" else "✗")
        val drive = r.optJSONObject("drive_state") ?: JSONObject()
        val charge = r.optJSONObject("charge_state") ?: JSONObject()
        val vehicle = r.optJSONObject("vehicle_state") ?: JSONObject()

        val speedMph = if (drive.isNull("speed")) 0.0 else drive.optDouble("speed", 0.0)
        val odometerMiles = vehicle.optDouble("odometer", -1.0)
        return VehicleSnapshot(
            timestampMs = drive.optLong("timestamp", System.currentTimeMillis()),
            shiftState = if (drive.isNull("shift_state")) null else drive.optString("shift_state").ifEmpty { null },
            speedKmh = speedMph * 1.609344,
            latitude = if (drive.isNull("latitude")) null else drive.optDouble("latitude"),
            longitude = if (drive.isNull("longitude")) null else drive.optDouble("longitude"),
            heading = if (drive.isNull("heading")) null else drive.optDouble("heading"),
            batteryLevel = charge.optInt("battery_level", -1),
            chargingState = if (charge.isNull("charging_state")) null
                else charge.optString("charging_state").ifEmpty { null },
            chargeEnergyAddedKwh = charge.optDouble("charge_energy_added", 0.0),
            odometerKm = if (odometerMiles < 0) -1.0 else odometerMiles * 1.609344,
            vehicleName = vehicle.optString("vehicle_name").ifEmpty { null }
        )
    }

    /** 도메인에 공개키가 제대로 올라갔는지 확인용 단순 GET. */
    suspend fun fetchText(url: String): String = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).get().build()
        try {
            client.newCall(request).execute().use { resp ->
                val text = resp.body?.string() ?: ""
                if (!resp.isSuccessful) {
                    throw TeslaApiException(resp.code, "HTTP ${resp.code}: ${text.take(200)}")
                }
                text
            }
        } catch (e: IOException) {
            throw TeslaApiException(0, "연결이 안 됐어요. 인터넷을 확인해 주세요.")
        }
    }

    // ------------------------------------------------------------------
    // 내부 헬퍼
    // ------------------------------------------------------------------

    private suspend fun getJson(url: String): JSONObject {
        val token = validAccessToken()
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        return try {
            executeJson(request)
        } catch (e: TeslaApiException) {
            if (e.isUnauthorized) {
                // 토큰이 서버 쪽에서 무효화된 경우 한 번만 갱신 후 재시도
                refreshTokens()
                val retry = Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer ${Prefs.accessToken}")
                    .get()
                    .build()
                executeJson(retry)
            } else throw e
        }
    }

    private suspend fun postForm(url: String, body: FormBody, bearer: String?): JSONObject {
        val builder = Request.Builder().url(url).post(body)
        if (bearer != null) builder.header("Authorization", "Bearer $bearer")
        return executeJson(builder.build())
    }

    private suspend fun executeJson(request: Request): JSONObject = withContext(Dispatchers.IO) {
        try {
            client.newCall(request).execute().use { resp ->
                val text = resp.body?.string() ?: ""
                // 테슬라는 500 미만 응답을 모두 요금으로 센다 → 이번 달 몇 번 썼는지 기록
                if (request.url.toString().startsWith(fleetBase) && resp.code < 500) ApiBudget.count()
                if (!resp.isSuccessful) {
                    throw TeslaApiException(resp.code, friendlyError(resp.code, text))
                }
                if (text.isBlank()) {
                    JSONObject()
                } else {
                    try {
                        JSONObject(text)
                    } catch (e: org.json.JSONException) {
                        // HTML 오류 페이지 등 JSON이 아닌 응답이 와도 죽지 않는다
                        throw TeslaApiException(0, "연결이 안 됐어요. 다시 눌러주세요.")
                    }
                }
            }
        } catch (e: IOException) {
            throw TeslaApiException(0, "연결이 안 됐어요. 인터넷을 확인해 주세요.")
        }
    }

    private fun friendlyError(code: Int, body: String): String {
        val detail = runCatching {
            val j = JSONObject(body)
            j.optString("error_description")
                .ifEmpty { j.optString("error") }
                .ifEmpty { j.optString("message") }
        }.getOrNull().orEmpty()
        val base = when (code) {
            400 -> "뭔가 잘못됐어요. 다시 눌러주세요."
            401 -> "로그인이 풀렸어요. 다시 로그인해 주세요."
            403 -> "허용이 안 됐어요. 다시 눌러주세요."
            404 -> "못 찾았어요. 다시 눌러주세요."
            408 -> "차량이 수면/오프라인 상태입니다(408)."
            429 -> "요청 한도 초과(429). 잠시 후 다시 시도하세요."
            else -> "연결이 안 됐어요. 다시 눌러주세요."
        }
        return if (detail.isNotEmpty()) "$base\n$detail" else base
    }
}
