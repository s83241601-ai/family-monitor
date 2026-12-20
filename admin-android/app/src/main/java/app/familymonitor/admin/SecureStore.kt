package app.familymonitor.admin

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys

/** Android Keystore-backed storage for administrator access and refresh tokens. */
class SecureStore(context: Context) {
    private val prefs: SharedPreferences = try {
        val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
        EncryptedSharedPreferences.create(
            "fm_admin_secure",
            masterKeyAlias,
            context,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    } catch (t: Throwable) {
        context.getSharedPreferences("fm_admin_secure_fallback", Context.MODE_PRIVATE)
    }

    fun getString(key: String): String = prefs.getString(key, "") ?: ""
    fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).commit()
    }
    fun clear() {
        prefs.edit().clear().commit()
    }
}
