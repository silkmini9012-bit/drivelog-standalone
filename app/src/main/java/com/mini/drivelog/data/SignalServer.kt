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
 * 내 DriveLog 서버 (server/ 폴더). 사람마다 자기 구글 계정에 하나씩 만든다. 남의 서버와는 이어지지 않는다.
 * - 등록하면 전용 주소(u-xxxxxxxx.<서버주소>)를 받는다. 테슬라 공개키와 로그인 콜백은 그 주소에서 서버가 제공한다.
 * - 차가 서버로 기어를 보내고, 서버는 폰에 "출발(drive)/주차(park)" 신호를 보낸다.
 * - 운영자 본인 차는 위치·속도·배터리(pos)도 서버를 거쳐 폰으로 온다. 서버는 저장하지 않고 넘기기만 한다.
 */
object SignalServer {
    /** 6.0까지 쓰던 주소. 그때 이미 연결된 폰을 그대로 이어 주는 데만 쓴다 (새로 까는 사람은 쓰지 않음) */
    private const val LEGACY_BASE = "https://34-169-27-75.sslip.io"
    const val DEFAULT_BASE = ""

    @Volatile private var testBase: String = ""

    /** 내 서버 주소. 아직 안 만들었으면 빈 값 */
    var baseUrl: String
        get() = testBase.ifBlank { Prefs.serverBase }
        set(v) { testBase = v }

    /** 예전 버전에서 이미 연결된 폰: 쓰던 서버를 '내 서버'로 기억 */
    fun migrate() {
        if (Prefs.serverBase.isBlank() && Prefs.serverToken.isNotBlank()) Prefs.serverBase = LEGACY_BASE
        if (Prefs.serverSince == 0L && Prefs.serverToken.isNotBlank()) Prefs.serverSince = System.currentTimeMillis() - 7L * 86_400_000L
    }

    /** 구글 창에 붙여넣을 명령 */
    fun setupCommand(): String =
        "curl -fsSL https://raw.githubusercontent.com/silkmini9012-bit/drivelog-standalone/main/server/my-server.sh | bash -s -- ${Prefs.setupCode}"

    /** "34.169.27.75", "https://34-169-27-75.sslip.io/connect" 등 → 서버 주소. 아니면 null */
    fun parseBase(text: String): String? {
        val m = Regex("""(\d{1,3})[.\- ]+(\d{1,3})[.\- ]+(\d{1,3})[.\- ]+(\d{1,3})(?!\d)""").find(text) ?: return null
        val n = m.groupValues.drop(1).map { it.toInt() }
        if (n.any { it > 255 } || n[0] == 0) return null
        return "https://${n.joinToString("-")}.sslip.io"
    }

    /** 서버가 켜져 있는지 */
    suspend fun alive(): Boolean =
        runCatching { call(Request.Builder().url("$baseUrl/health").get().build()).optBoolean("ok") }.getOrDefault(false)

    /** GitHub를 쓰던 옛 설정 단계는 더 이상 쓰지 않는다 */
    val ready: Boolean get() = true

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
        val json = call(Request.Builder().url("$baseUrl/api/register").post(JSONObject().put("code", Prefs.setupCode).toString().toRequestBody(JSON)).build())
        Prefs.serverSince = System.currentTimeMillis()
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
        Prefs.serverBase = ""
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
