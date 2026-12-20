package app.familymonitor.admin

import android.content.Context

class AdminPrefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("fm_admin_prefs", Context.MODE_PRIVATE)
    private val secure = SecureStore(context.applicationContext)

    var serverUrl: String
        get() = sp.getString("server_url", DEFAULT_SERVER_URL) ?: DEFAULT_SERVER_URL
        set(value) = sp.edit().putString("server_url", value.trim().trimEnd('/')).apply()

    var userName: String
        get() = sp.getString("user_name", "") ?: ""
        set(value) = sp.edit().putString("user_name", value).apply()

    var userEmail: String
        get() = sp.getString("user_email", "") ?: ""
        set(value) = sp.edit().putString("user_email", value).apply()

    var userRole: String
        get() = sp.getString("user_role", "admin") ?: "admin"
        set(value) = sp.edit().putString("user_role", value).apply()

    val accessToken: String get() = secure.getString("access_token")
    val refreshToken: String get() = secure.getString("refresh_token")

    fun saveTokens(access: String, refresh: String) {
        secure.putString("access_token", access)
        secure.putString("refresh_token", refresh)
    }

    fun saveUser(name: String, email: String, role: String) {
        userName = name
        userEmail = email
        userRole = role
    }

    fun hasSession(): Boolean = accessToken.isNotBlank() || refreshToken.isNotBlank()

    fun clearSession() {
        secure.clear()
        userName = ""
        userEmail = ""
        userRole = "admin"
    }

    fun clearAll() {
        clearSession()
        sp.edit().clear().apply()
    }

    companion object {
        const val DEFAULT_SERVER_URL = "http://10.0.2.2:8080"
    }
}
