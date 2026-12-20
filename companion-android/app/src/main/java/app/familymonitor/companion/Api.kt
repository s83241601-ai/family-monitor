package app.familymonitor.companion

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.time.Instant
import java.util.concurrent.TimeUnit

data class ApiResult(
    val httpCode: Int,
    val body: JSONObject?,
    val error: String?,
) {
    val ok: Boolean get() = httpCode in 200..299
}

data class ClaimResult(
    val ok: Boolean,
    val deviceId: String? = null,
    val deviceToken: String? = null,
    val error: String? = null,
)

data class ScreenRequest(val id: String, val status: String)

data class MeResult(
    val ok: Boolean,
    val httpCode: Int,
    val pendingRequest: ScreenRequest? = null,
    val deviceName: String? = null,
    val error: String? = null,
)

class Api(baseUrl: String) {
    private val root = baseUrl.trim().trimEnd('/')
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private fun call(method: String, path: String, body: JSONObject? = null, tokenHeader: Pair<String, String>? = null): ApiResult {
        return try {
            val builder = Request.Builder().url(root + path)
            if (tokenHeader != null) builder.header(tokenHeader.first, tokenHeader.second)
            val requestBody = body?.toString()?.toRequestBody(jsonType)
            when (method) {
                "POST" -> builder.post(requestBody ?: "{}".toRequestBody(jsonType))
                "PATCH" -> builder.patch(requestBody ?: "{}".toRequestBody(jsonType))
                else -> builder.get()
            }
            client.newCall(builder.build()).execute().use { response ->
                val text = response.body?.string().orEmpty()
                val json = runCatching { if (text.isNotBlank()) JSONObject(text) else null }.getOrNull()
                val error = if (response.isSuccessful) null else json?.str("error") ?: "Server returned ${response.code}."
                ApiResult(response.code, json, error)
            }
        } catch (t: Throwable) {
            ApiResult(0, null, t.message ?: "Cannot reach the server.")
        }
    }

    fun claim(code: String, name: String, model: String, appVersion: String, intervalSec: Int, retentionDays: Int): ClaimResult {
        val body = JSONObject()
            .put("code", code)
            .put("name", name)
            .put("model", model)
            .put("appVersion", appVersion)
            .put("intervalSec", intervalSec)
            .put("retentionDays", retentionDays)
        val result = call("POST", "/api/pair/claim", body)
        if (!result.ok) return ClaimResult(false, error = result.error ?: "Pairing failed.")
        val deviceId = result.body?.str("deviceId")
        val token = result.body?.str("deviceToken")
        if (deviceId.isNullOrBlank() || token.isNullOrBlank()) return ClaimResult(false, error = "Server returned an incomplete pairing response.")
        return ClaimResult(true, deviceId, token)
    }

    fun sendLocation(deviceToken: String, snapshot: LocationSnapshot, intervalSec: Int, retentionDays: Int): ApiResult {
        val body = JSONObject()
            .put("ts", Instant.ofEpochMilli(snapshot.timestamp).toString())
            .put("lat", snapshot.lat)
            .put("lon", snapshot.lon)
            .put("source", "background")
            .put("charging", snapshot.charging)
            .put("interval_sec", intervalSec)
            .put("retention_days", retentionDays)
        snapshot.accuracyMeters?.let { if (it.isFinite() && it >= 0) body.put("accuracy_meters", it) }
        snapshot.batteryPct?.let { body.put("battery_pct", it) }
        return call("POST", "/api/device/locations", body, "X-Device-Token" to deviceToken)
    }

    fun getMe(deviceToken: String): MeResult {
        val result = call("GET", "/api/device/me", tokenHeader = "X-Device-Token" to deviceToken)
        if (!result.ok) {
            return MeResult(false, result.httpCode, error = result.error ?: if (result.httpCode == 401) "This phone was unpaired or revoked." else "Server unavailable.")
        }
        val pending = result.body?.optJSONObject("pendingScreenSession")?.let { session ->
            ScreenRequest(session.str("id") ?: "", session.str("status") ?: "pending")
        }
        return MeResult(true, result.httpCode, pending, result.body?.optJSONObject("device")?.str("name"))
    }

    fun acceptScreen(deviceToken: String, sessionId: String): ApiResult =
        call("POST", "/api/device/screen/$sessionId/accept", JSONObject(), "X-Device-Token" to deviceToken)

    fun declineScreen(deviceToken: String, sessionId: String, reason: String): ApiResult =
        call("POST", "/api/device/screen/$sessionId/decline", JSONObject().put("reason", reason), "X-Device-Token" to deviceToken)

    fun endScreen(deviceToken: String, sessionId: String, reason: String): ApiResult =
        call("POST", "/api/device/screen/$sessionId/end", JSONObject().put("reason", reason), "X-Device-Token" to deviceToken)
}

internal fun JSONObject.str(key: String): String? = if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }
