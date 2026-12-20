package app.familymonitor.companion

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Resumes location sharing after a reboot only when setup is complete, sharing is
 * still enabled, and Android still grants the required location permissions.
 * MediaProjection can never be resumed this way; Android requires fresh consent.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val prefs = Prefs(context)
        if (!prefs.isPaired() || !prefs.onboarded || !prefs.sharingEnabled) return
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val backgroundOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine || !backgroundOk) return
        try {
            LocationTrackingService.start(context)
        } catch (_: Throwable) {
            // Some manufacturers block foreground-service starts from boot. The
            // notification and home screen explain how to reopen the app.
        }
    }
}
