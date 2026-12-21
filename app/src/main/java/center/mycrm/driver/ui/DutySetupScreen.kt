package center.mycrm.driver.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import center.mycrm.driver.core.Rules
import center.mycrm.driver.duty.CallMonitor
import center.mycrm.driver.duty.Notifications

/**
 * v1.13: "On duty setup" — the one-time checklist so the ring really comes through on a Huawei / Xiaomi that is asleep:
 * notifications allowed, battery optimisation off, the call screen over the lock screen (Android 14+), autostart (vendor),
 * alarm volume up; plus Test ring and the "is the service alive" line.
 */
@Composable
fun DutySetupScreen(duty: CallMonitor.DutySnapshot, onSetOnDuty: (Boolean) -> Unit, onTestRing: () -> Unit, onStopRinging: () -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    // re-read the checks every time the screen comes back from Settings
    var tick by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    var switchOnAfterAsk by remember { androidx.compose.runtime.mutableStateOf(false) }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        tick++
        if (switchOnAfterAsk) { switchOnAfterAsk = false; onSetOnDuty(true) }   // № 6: the service starts after the answer, granted or not
    }

    val notifOk = remember(tick) { Notifications.allowed(ctx) }
    val batteryOk = remember(tick) { (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(ctx.packageName) }
    val fullScreenOk = remember(tick) { Notifications.fullScreenAllowed(ctx) }
    val alarmVolume = remember(tick) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM).coerceAtLeast(1)
        am.getStreamVolume(AudioManager.STREAM_ALARM) * 100 / max
    }
    val vendor = Build.MANUFACTURER.lowercase()
    val autostartIntent = remember { autostartIntent(ctx, vendor) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("On duty — setup", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(
            "While you are on duty the app checks every 30 seconds whether the dispatcher calls you to pick up bags, and rings like an alarm — " +
                "even with the screen off and the app closed. For that the phone must let it run. Go through the list once.",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text(if (duty.onDuty) "On duty" else "Off duty", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(dutyLine(duty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = duty.onDuty, onCheckedChange = { on ->
                if (on && !Notifications.allowed(ctx) && Build.VERSION.SDK_INT >= 33) { switchOnAfterAsk = true; askNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
                else onSetOnDuty(on)
            })
        }

        Spacer(Modifier.height(16.dp)); HorizontalDivider(); Spacer(Modifier.height(8.dp))

        CheckRow(
            ok = notifOk, title = "1. Notifications allowed",
            why = if (notifOk) "The call and the \"on duty\" line in the status bar are notifications."
                  else "REFUSED: the phone will still ring, but the call screen will not open by itself and there is no \"on duty\" line — allow it.",
            action = "Allow", enabled = !notifOk
        ) {
            if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            else openSafely(ctx, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
        }
        CheckRow(
            ok = batteryOk, title = "2. Battery optimisation OFF for MyCRM Driver",
            why = "Otherwise the phone pauses the 30-second check when it sleeps and the call arrives late or not at all.",
            action = "Turn off", enabled = !batteryOk
        ) {
            openSafely(ctx, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + ctx.packageName)))
                || openSafely(ctx, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
        if (Build.VERSION.SDK_INT >= 34) CheckRow(
            ok = fullScreenOk, title = "3. Call screen over the lock screen",
            why = "Android 14+: lets the call open on the screen like an incoming phone call. Without it you still get the sound and a notification.",
            action = "Allow", enabled = !fullScreenOk
        ) { openSafely(ctx, Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:" + ctx.packageName))) }
        if (autostartIntent != null || vendor.contains("huawei") || vendor.contains("honor") || vendor.contains("xiaomi") || vendor.contains("redmi") || vendor.contains("oppo") || vendor.contains("vivo") || vendor.contains("realme")) CheckRow(
            ok = null, title = "4. Autostart / app launch — allow MyCRM Driver",
            why = when {
                vendor.contains("huawei") || vendor.contains("honor") -> "Huawei: Settings → Battery → App launch → MyCRM Driver → Manage manually → all three ON (Auto-launch, Secondary launch, Run in background)."
                vendor.contains("xiaomi") || vendor.contains("redmi") -> "Xiaomi: Settings → Apps → Manage apps → MyCRM Driver → Autostart ON; Battery saver → No restrictions."
                else -> "Allow the app to start by itself and run in the background (the phone's own settings)."
            },
            action = "Open", enabled = autostartIntent != null
        ) { if (autostartIntent != null) openSafely(ctx, autostartIntent) }
        CheckRow(
            ok = alarmVolume >= 50, title = "5. Alarm volume ($alarmVolume%)",
            why = if (alarmVolume == 0) "It is 0 now. The ring raises the ALARM volume to 70 % by itself and puts it back after — but keep it up, the first second may be quiet."
                  else "The ring uses the ALARM volume (like the alarm clock), so it sounds even in silent mode — keep it up.",
            action = "Sound settings", enabled = true
        ) { openSafely(ctx, Intent(Settings.ACTION_SOUND_SETTINGS)) }

        Spacer(Modifier.height(16.dp)); HorizontalDivider(); Spacer(Modifier.height(16.dp))

        SectionTitle("TEST")
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = onTestRing, modifier = Modifier.weight(1f).height(52.dp)) { Text(if (duty.ringing) "Ringing…" else "🔔 Test ring (5 s)") }
            if (duty.ringing) OutlinedButton(onClick = onStopRinging, modifier = Modifier.height(52.dp)) { Text("Stop") }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "Real test: switch On duty on, lock the phone, put it aside and ask the dispatcher to press Send to driver. The phone must ring within a minute.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(24.dp))
        OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("Done", fontSize = 16.sp) }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun CheckRow(ok: Boolean?, title: String, why: String, action: String, enabled: Boolean, onAction: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            when (ok) { true -> "✅"; false -> "⚠️"; null -> "▫️" },
            fontSize = 20.sp, modifier = Modifier.width(32.dp)
        )
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Bold)
            Text(why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(onClick = onAction, enabled = enabled) { Text(if (ok == true) "OK" else action) }
    }
}

private fun dutyLine(d: CallMonitor.DutySnapshot): String {
    val parts = ArrayList<String>()
    if (d.onDuty && d.onDutySinceMs > 0) parts.add("since " + Rules.fmtTimeDubai(java.time.Instant.ofEpochMilli(d.onDutySinceMs).toString()))
    if (d.onDuty) parts.add(if (d.serviceRunning) "service running" else "service not running — switch off and on")
    d.lastPollMs?.let { parts.add("last check " + java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss").format(java.time.Instant.ofEpochMilli(it).atZone(Rules.DUBAI))) }
    d.lastError?.let { parts.add("⚠ $it") }
    return if (parts.isEmpty()) "Switch it on at the start of your shift." else parts.joinToString(" · ")
}

/** Opens an intent if something can handle it; false when nothing can. */
private fun openSafely(ctx: Context, i: Intent): Boolean = try {
    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    ctx.startActivity(i); true
} catch (_: Exception) { false }

/** The vendor's autostart screen, when we know one and it exists on this phone. */
private fun autostartIntent(ctx: Context, vendor: String): Intent? {
    val candidates: List<ComponentName> = when {
        vendor.contains("huawei") || vendor.contains("honor") -> listOf(
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity")
        )
        vendor.contains("xiaomi") || vendor.contains("redmi") || vendor.contains("poco") -> listOf(
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
        )
        vendor.contains("oppo") || vendor.contains("realme") -> listOf(
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity")
        )
        vendor.contains("vivo") -> listOf(
            ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager")
        )
        vendor.contains("samsung") -> listOf(ComponentName("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"))
        else -> emptyList()
    }
    for (c in candidates) {
        val i = Intent().setComponent(c)
        if (ctx.packageManager.resolveActivity(i, 0) != null) return i
    }
    return null
}
