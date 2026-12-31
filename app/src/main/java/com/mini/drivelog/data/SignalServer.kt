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

    private val slowClient: OkHttpClient by lazy { client.newBuilder().readTimeout(70, TimeUnit.SECONDS).writeTimeout(70, TimeUnit.SECONDS).build() }

    /** SSE는 오래 열어 두므로 읽기 시간 제한 없음 (서버가 25초마다 ping) */
    val streamClient: OkHttpClient = client.newBuilder()
        .readTimeout(90, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val JSON = "application/json; charset=utf-8".toMediaType()

    fun isRegistered(): Boolean = Prefs.serverToken.isNotBlank() && (Prefs.guest || Prefs.serverHost.isNotBlank())

    // ───────── 지인과 같이 보기 ─────────
    data class Guest(val id: String, val name: String, val online: Boolean, val seenAt: Long, val history: Boolean)
    data class Invite(val base: String, val code: String)

    /** 같이 보기를 할 수 있는 서버 버전인지 */
    suspend fun supportsShare(): Boolean =
        call(Request.Builder().url("$baseUrl/health").get().build()).optInt("v", 1) >= 4

    /** 하루 한 번 저절로 새 버전이 되는 서버(처음 만든 사람 것). 다른 사람 서버는 명령을 다시 붙여넣어야 바뀐다 */
    val updatesItself: Boolean get() = Prefs.serverBase == LEGACY_BASE

    /** 초대 링크 만들기 (24시간, 한 번만) */
    suspend fun invite(name: String, history: Boolean): String =
        call(authed("$baseUrl/api/invite").post(JSONObject().put("name", name).put("history", history).toString().toRequestBody(JSON)).build()).getString("link")

    suspend fun guests(): List<Guest> {
        val a = call(authed("$baseUrl/api/guests").get().build()).getJSONArray("guests")
        return (0 until a.length()).map { a.getJSONObject(it) }.map {
            Guest(it.getString("id"), it.getString("name"), it.optBoolean("online"), it.optLong("seenAt"), it.optBoolean("history"))
        }
    }

    suspend fun removeGuest(id: String) { call(authed("$baseUrl/api/guests?id=$id").delete().build()) }

    /** 받은 초대 글 전체를 붙여넣어도 링크만 찾아낸다. 우리 서버 모양의 주소만 받는다 */
    fun parseInvite(text: String): Invite? {
        val m = Regex("""https://(\d{1,3}-\d{1,3}-\d{1,3}-\d{1,3})\.sslip\.io/join#([a-z0-9]{24})(?![a-z0-9])""").find(text) ?: return null
        return Invite("https://${m.groupValues[1]}.sslip.io", m.groupValues[2])
    }

    /** 초대로 들어가기. 이 폰은 보기 전용이 된다 */
    suspend fun join(i: Invite) {
        val before = Prefs.serverBase
        Prefs.serverBase = i.base
        try {
            val j = call(Request.Builder().url("$baseUrl/api/join").post(JSONObject().put("code", i.code).toString().toRequestBody(JSON)).build())
            Prefs.serverToken = j.getString("token")
        } catch (e: Exception) { Prefs.serverBase = before; throw e }
        Prefs.lastLiveAt = 0L; Prefs.lastServerEventAt = 0L; Prefs.guestSyncedAt = 0L; Prefs.currentDriveId = -1L; Prefs.currentChargeId = -1L
        Prefs.guest = true; Prefs.setupDone = true; Prefs.serviceEnabled = true
    }

    /** (지인 폰) 지난 기록 물어보기. starts가 비어 있으면 목록 */
    suspend fun history(starts: List<Long> = emptyList()): JSONObject =
        call(authed("$baseUrl/api/history" + if (starts.isEmpty()) "" else "?starts=" + starts.joinToString(",")).get().build(), slowClient)

    /** (주인 폰) 지인이 물어본 기록 보내기 */
    suspend fun answer(rid: String, body: String) { call(authed("$baseUrl/api/answer?rid=$rid").post(body.toRequestBody(JSON)).build(), slowClient) }

    /** (지인 폰) 그만 보기 */
    suspend fun leave() { runCatching { call(authed("$baseUrl/api/me").delete().build()) } }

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

    private suspend fun call(request: Request, http: OkHttpClient = client): JSONObject = withContext(Dispatchers.IO) {
        try {
            http.newCall(request).execute().use { res ->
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
