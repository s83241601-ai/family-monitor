package app.familymonitor.companion

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys

/**
 * Stores the device pairing token in Android Keystore-backed encrypted preferences.
 * If a device has a broken keystore provider, fall back to app-private storage
 * instead of crashing. The fallback is still sandboxed by Android's app UID.
 */
class SecureStore(context: Context) {
    private val prefs: SharedPreferences = try {
        val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
        EncryptedSharedPreferences.create(
            "fm_secure",
            masterKeyAlias,
            context,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    } catch (t: Throwable) {
        context.getSharedPreferences("fm_secure_fallback", Context.MODE_PRIVATE)
    }

    fun getString(key: String): String = prefs.getString(key, "") ?: ""
    fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }
}
