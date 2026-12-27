package com.mini.drivelog.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * DriveLog 신호 서버 (server/ 폴더).
 * - 등록하면 전용 주소(u-xxxxxxxx.<서버주소>)를 받는다. 테슬라 공개키와 로그인 콜백은 그 주소에서 서버가 제공한다.
 * - 차가 서버로 기어를 보내고, 서버는 폰에 "출발(drive)/주차(park)" 신호를 보낸다.
 * - 운영자 본인 차는 위치·속도·배터리(pos)도 서버를 거쳐 폰으로 온다. 서버는 저장하지 않고 넘기기만 한다.
 */
object SignalServer {
    /** 운영 서버 주소. 서버 IP가 바뀌면 이 값만 바꾸면 된다. */
    const val DEFAULT_BASE = "https://34-169-27-75.sslip.io"

    @Volatile var baseUrl: String = DEFAULT_BASE

    /** 서버 주소가 정해졌는지 (아직이면 예전 GitHub 방식으로 설정) */
    val ready: Boolean get() = !baseUrl.contains("PLACEHOLDER")

    class ServerException(val code: Int, message: String, val reason: String? = null) : Exception(message)

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .build()

    /** SSE는 오래 열어 두므로 읽기 시간 제한 없음 (서버가 25초마다 ping) */
    val streamClient: OkHttpClient = client.newBuilder()
        .readTimeout(90, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val JSON = "application/json; charset=utf-8".toMediaType()

    fun isRegistered(): Boolean = Prefs.serverToken.isNotBlank() && Prefs.serverHost.isNotBlank()

    /** 전용 주소 받기. 이미 있으면 그대로 쓴다. */
    suspend fun ensureRegistered(): String {
        if (isRegistered()) return Prefs.serverHost
        val json = call(Request.Builder().url("$baseUrl/api/register").post("{}".toRequestBody(JSON)).build())
        Prefs.serverToken = json.getString("token")
        Prefs.serverHost = json.getString("host")
        return Prefs.serverHost
    }

    /** 테슬라가 공개키를 가져갈 수 있는지 (HTTPS 인증서 발급 완료 여부) */
    suspend fun keyReady(): Boolean =
        runCatching { call(authed("$baseUrl/api/me?check=key").get().build()).optBoolean("keyReady") }.getOrDefault(false)

    /** 서버가 위치 중계를 지원하는 버전인지 */
    suspend fun supportsLive(): Boolean = call(authed("$baseUrl/api/me").get().build()).optInt("v", 1) >= 2

    /**
     * 차에 "기어 + 위치·속도·배터리 보내기" 설정. 본인 차가 아니라고 거절되면 기어만 받는다.
     * 실패 시 ServerException.reason = missing_key 등
     */
    suspend fun configureVehicle(vin: String, accessToken: String): Long {
        suspend fun send(live: Boolean): JSONObject {
            val body = JSONObject().put("vin", vin).put("accessToken", accessToken).put("live", live).toString()
            return call(authed("$baseUrl/api/vehicle").post(body.toRequestBody(JSON)).build())
        }
        val json = try { send(true) } catch (e: ServerException) {
            if (e.reason == "owner_only") send(false) else throw e
        }
        Prefs.telemetryLive = json.optBoolean("live")
        Prefs.telemetryExp = json.optLong("exp")
        return Prefs.telemetryExp
    }

    suspend fun unregister() {
        if (!isRegistered()) return
        runCatching { call(authed("$baseUrl/api/me").delete().build()) }
        Prefs.serverToken = ""
        Prefs.serverHost = ""
        Prefs.telemetryExp = 0L
        Prefs.telemetryLive = false
    }

    fun eventsRequest(): Request =
        authed("$baseUrl/api/events?since=${Prefs.lastLiveAt}").header("Accept", "text/event-stream").get().build()

    private fun authed(url: String): Request.Builder =
        Request.Builder().url(url).header("Authorization", "Bearer ${Prefs.serverToken}")

    private suspend fun call(request: Request): JSONObject = withContext(Dispatchers.IO) {
        try {
            client.newCall(request).execute().use { res ->
                val text = res.body?.string().orEmpty()
                val json = runCatching { JSONObject(text) }.getOrDefault(JSONObject())
                if (!res.isSuccessful) {
                    throw ServerException(
                        res.code,
                        json.optString("error").ifBlank { "서버 응답 ${res.code}" },
                        json.optString("code").ifBlank { null }
                    )
                }
                json
            }
        } catch (e: IOException) {
            throw ServerException(0, "서버에 연결이 안 돼요. 인터넷을 확인해 주세요.")
        }
    }
}
