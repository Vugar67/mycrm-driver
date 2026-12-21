package center.mycrm.driver.duty

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import center.mycrm.driver.core.CallRules
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * v1.13: "On duty" — a foreground service that asks the server every 30 s whether a pickup call is waiting, and rings.
 * Started only by the driver's switch (and again after a reboot if the switch was on); stopped by the switch or the
 * "Off duty" button of its notification. Type specialUse (Android 14+): the phone has no Google services (Huawei), so
 * push is not an option — the honest description for the Play review is in the manifest property.
 */
class DutyService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var loop: Job? = null
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Notifications.createChannels(this)
        val p = DutyPrefs(this)
        startInForeground(p.lastPollMs.takeIf { it > 0 }, null)
        CallMonitor.setService(this, true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            CallMonitor.setOnDuty(this, false)
            CallMonitor.stopRinging(this)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!DutyPrefs(this).onDuty) {        // restarted by the system after the driver switched off → go away
            stopSelf()
            return START_NOT_STICKY
        }
        if (loop?.isActive != true) {
            loop = scope.launch {
                while (isActive) {
                    // the CPU stays awake for the whole shift (review 21.12 № 2): a sleeping CPU stretches the 30-second interval to
                    // minutes in Doze. The lock is re-armed every reading with a 10-minute timeout, so a dead loop never holds it forever.
                    acquireWake()
                    CallMonitor.tick(this@DutyService, "duty")
                    val s = CallMonitor.state.value
                    try { Notifications.manager(this@DutyService).notify(Notifications.ID_DUTY, Notifications.duty(this@DutyService, s.lastPollMs, s.lastError)) } catch (_: Exception) { }
                    delay(CallRules.DUTY_POLL_MS)
                }
            }
        }
        return START_STICKY
    }

    private fun acquireWake(): PowerManager.WakeLock? = try {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val w = wake ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mycrm:duty").also { wake = it; it.setReferenceCounted(false) }
        w.acquire(10 * 60_000L)   // re-armed every 30 s while the loop lives
        w
    } catch (_: Exception) { null }

    private fun startInForeground(lastPollMs: Long?, error: String?) {
        val n = Notifications.duty(this, lastPollMs, error)
        if (Build.VERSION.SDK_INT >= 34) {
            ServiceCompat.startForeground(this, Notifications.ID_DUTY, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(Notifications.ID_DUTY, n)
        }
    }

    override fun onDestroy() {
        loop?.cancel()
        scope.cancel()
        try { if (wake?.isHeld == true) wake?.release() } catch (_: Exception) { }
        CallMonitor.setService(this, false)
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "center.mycrm.driver.duty.START"
        const val ACTION_STOP = "center.mycrm.driver.duty.STOP"

        fun startIntent(ctx: Context): Intent = Intent(ctx, DutyService::class.java).setAction(ACTION_START)
        fun stopIntent(ctx: Context): Intent = Intent(ctx, DutyService::class.java).setAction(ACTION_STOP)

        /** The switch: remembers the choice and starts / stops the service. */
        fun setOnDuty(ctx: Context, on: Boolean) {
            CallMonitor.setOnDuty(ctx, on)
            if (on) {
                ContextCompat.startForegroundService(ctx, startIntent(ctx))
            } else {
                try { ctx.startService(stopIntent(ctx)) } catch (_: Exception) { }
            }
        }
    }
}
