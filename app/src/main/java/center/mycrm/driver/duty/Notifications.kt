package center.mycrm.driver.duty

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import center.mycrm.driver.MainActivity
import center.mycrm.driver.R
import center.mycrm.driver.core.CallRules
import center.mycrm.driver.core.PickupCall

/** v1.13: the three notifications of the pickup call. Channel names carry a version — a channel's importance cannot be changed once created. */
object Notifications {

    const val CH_DUTY = "duty_v1"
    const val CH_PICKUP = "pickup_v1"
    const val CH_CANCEL = "pickup_cancel_v1"

    const val ID_DUTY = 1301
    const val ID_CALL = 1302
    const val ID_CANCEL = 1303

    const val EXTRA_OPEN_CALL = "open_call"
    const val EXTRA_OPEN_SETUP = "open_setup"

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CH_DUTY, "On duty", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shows that the app is waiting for pickup calls"
            setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_PICKUP, "Pickup calls", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "The dispatcher asks you to come and pick up the bags"
            setSound(null, null)              // the ringtone is played by the app itself on the alarm stream
            enableVibration(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        })
        nm.createNotificationChannel(NotificationChannel(CH_CANCEL, "Pickup cancelled", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "The dispatcher cancelled a pickup you had accepted"
            setSound(null, null)
            enableVibration(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        })
    }

    private fun openApp(ctx: Context, extra: String?, requestCode: Int): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (extra != null) putExtra(extra, true)
        }
        return PendingIntent.getActivity(ctx, requestCode, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** The persistent one of the foreground service. */
    fun duty(ctx: Context, lastPollMs: Long?, error: String?): Notification {
        val line = when {
            error != null -> "Last check failed: $error"
            lastPollMs != null && lastPollMs > 0 -> "Waiting for pickup calls · last check " + time(lastPollMs)
            else -> "Waiting for pickup calls"
        }
        val off = PendingIntent.getService(
            ctx, 11, DutyService.stopIntent(ctx), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(ctx, CH_DUTY)
            .setSmallIcon(R.drawable.ic_stat_duty)
            .setContentTitle("MyCRM Driver — on duty")
            .setContentText(line)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openApp(ctx, EXTRA_OPEN_SETUP, 1))
            .addAction(0, "Off duty", off)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
    }

    /** The call itself: heads-up + full-screen (where allowed), tap opens the call screen. Re-posted on every ring. */
    fun call(ctx: Context, c: PickupCall, ringing: Boolean): Notification {
        val title = if (ringing) "📦 Pickup call — come to the warehouse" else "📦 Pickup call — waiting for your answer"
        val text = CallRules.bagsText(c.orderNums.size) + " ready: " + c.orderNums.joinToString(", ") +
            (if (ringing) " · ring ${CallRules.ringNumber(c)} of ${c.ringsMax}" else "")
        val open = openApp(ctx, EXTRA_OPEN_CALL, 2)
        return NotificationCompat.Builder(ctx, CH_PICKUP)
            .setSmallIcon(R.drawable.ic_stat_duty)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text + "\nTap to answer: coming in … min / can't come"))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(ringing)
            .setAutoCancel(!ringing)
            .setOnlyAlertOnce(false)
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .build()
    }

    /** "No need to come" — after the driver had said he is coming. */
    fun cancelled(ctx: Context, c: PickupCall): Notification {
        val text = "The dispatcher cancelled the pickup of " + c.orderNums.joinToString(", ") + ". No need to come."
        return NotificationCompat.Builder(ctx, CH_CANCEL)
            .setSmallIcon(R.drawable.ic_stat_duty)
            .setContentTitle("Pickup cancelled — no need to come")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(openApp(ctx, EXTRA_OPEN_CALL, 3))
            .build()
    }

    /** The session expired while on duty: the service stopped itself — the driver must open the app and sign in. */
    fun signedOut(ctx: Context): Notification {
        val text = "You were signed out, so On duty stopped. Open MyCRM Driver, sign in and switch On duty on again."
        return NotificationCompat.Builder(ctx, CH_CANCEL)
            .setSmallIcon(R.drawable.ic_stat_duty)
            .setContentTitle("MyCRM Driver — not on duty")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openApp(ctx, null, 4))
            .build()
    }

    fun manager(ctx: Context): NotificationManager = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun cancelCall(ctx: Context) { try { manager(ctx).cancel(ID_CALL) } catch (_: Exception) { } }

    /** Android 13+: notifications need the runtime permission; before that they are always allowed. */
    fun allowed(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 || ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** Android 14+: the full-screen call screen needs a special permission (alarm/phone apps get it by default, we may not). */
    fun fullScreenAllowed(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 34 || manager(ctx).canUseFullScreenIntent()

    private fun time(ms: Long): String =
        java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss").format(java.time.Instant.ofEpochMilli(ms).atZone(center.mycrm.driver.core.Rules.DUBAI))
}
