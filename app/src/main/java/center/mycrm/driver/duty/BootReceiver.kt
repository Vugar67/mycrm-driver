package center.mycrm.driver.duty

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import center.mycrm.driver.data.SupabaseClient

/** v1.13: after a reboot the On duty service comes back — only if the driver had switched it on and is still signed in. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val a = intent?.action ?: return
        // BOOT_COMPLETED (+ the HTC/Huawei quick-boot variant) and MY_PACKAGE_REPLACED: the self-update kills the service too
        if (a != Intent.ACTION_BOOT_COMPLETED && a != "android.intent.action.QUICKBOOT_POWERON" && a != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val p = DutyPrefs(context)
        if (!p.onDuty) return
        if (!SupabaseClient.get(context).isSignedIn) return
        try { ContextCompat.startForegroundService(context, DutyService.startIntent(context)) } catch (_: Exception) { }
    }
}
