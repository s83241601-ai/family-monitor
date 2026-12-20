package app.familymonitor.companion

import android.content.Context
import android.os.Build

class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("fm_prefs", Context.MODE_PRIVATE)
    private val secure = SecureStore(context.applicationContext)

    var serverUrl: String
        get() = sp.getString("server_url", "") ?: ""
        set(value) = sp.edit().putString("server_url", value.trim().trimEnd('/')).apply()

    var deviceId: String
        get() = sp.getString("device_id", "") ?: ""
        set(value) = sp.edit().putString("device_id", value).apply()

    var deviceName: String
        get() = sp.getString("device_name", Build.MODEL ?: "Android device") ?: "Android device"
        set(value) = sp.edit().putString("device_name", value).apply()

    var deviceToken: String
        get() = secure.getString("device_token")
        set(value) = secure.putString("device_token", value)

    var onboarded: Boolean
        get() = sp.getBoolean("onboarded", false)
        set(value) = sp.edit().putBoolean("onboarded", value).apply()

    var sharingEnabled: Boolean
        get() = sp.getBoolean("sharing_enabled", false)
        set(value) = sp.edit().putBoolean("sharing_enabled", value).apply()

    var intervalSec: Int
        get() = sp.getInt("interval_sec", 30).coerceIn(15, 3600)
        set(value) = sp.edit().putInt("interval_sec", value.coerceIn(15, 3600)).apply()

    var retentionDays: Int
        get() = sp.getInt("retention_days", 30).coerceIn(1, 365)
        set(value) = sp.edit().putInt("retention_days", value.coerceIn(1, 365)).apply()

    var lastSentAt: Long
        get() = sp.getLong("last_sent_at", 0L)
        set(value) = sp.edit().putLong("last_sent_at", value).apply()

    fun savePairing(serverUrl: String, deviceId: String, deviceToken: String, name: String) {
        this.serverUrl = serverUrl
        this.deviceId = deviceId
        this.deviceToken = deviceToken
        this.deviceName = name
        this.sharingEnabled = true
        this.onboarded = true
    }

    fun clearPairing() {
        deviceId = ""
        deviceToken = ""
        onboarded = false
        sharingEnabled = false
        lastSentAt = 0L
    }

    fun isPaired(): Boolean = deviceId.isNotBlank() && deviceToken.isNotBlank() && serverUrl.isNotBlank()
}
