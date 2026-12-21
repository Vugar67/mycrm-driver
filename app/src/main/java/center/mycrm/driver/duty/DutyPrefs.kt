package center.mycrm.driver.duty

import android.content.Context
import android.content.SharedPreferences

/** v1.13: what the On duty service must remember across process restarts (a killed app, a reboot). */
class DutyPrefs(context: Context) {
    private val p: SharedPreferences = context.applicationContext.getSharedPreferences("mycrm_driver_duty", Context.MODE_PRIVATE)

    /** The driver switched On duty on (and has not switched it off) — the only thing that may start the service after a reboot. */
    var onDuty: Boolean
        get() = p.getBoolean("on_duty", false)
        set(v) { p.edit().putBoolean("on_duty", v).apply() }

    var onDutySinceMs: Long
        get() = p.getLong("on_duty_since", 0L)
        set(v) { p.edit().putLong("on_duty_since", v).apply() }

    /** The call the phone was showing (so a restarted process does not treat it as brand new and ring twice). */
    var trackedCallId: Long
        get() = p.getLong("tracked_call_id", 0L)
        set(v) { p.edit().putLong("tracked_call_id", v).apply() }

    var trackedStatus: String?
        get() = p.getString("tracked_status", null)
        set(v) { p.edit().putString("tracked_status", v).apply() }

    /** The ring_count the phone already rang for (the server's count after our driver_call_ring) — never ring the same count twice. */
    var rangForCount: Int
        get() = p.getInt("rang_for_count", -1)
        set(v) { p.edit().putInt("rang_for_count", v).apply() }

    /** When the last ring started on this phone — the time guard that survives a failed "I rang" report (review 21.12 № 1). */
    var lastRingStartedMs: Long
        get() = p.getLong("last_ring_started_ms", 0L)
        set(v) { p.edit().putLong("last_ring_started_ms", v).apply() }

    /** again_at of the tracked call as last seen (epoch ms, 0 = null) — so a restarted process does not take it for a new Call again. */
    var trackedAgainAtMs: Long
        get() = p.getLong("tracked_again_at_ms", 0L)
        set(v) { p.edit().putLong("tracked_again_at_ms", v).apply() }

    var lastPollMs: Long
        get() = p.getLong("last_poll_ms", 0L)
        set(v) { p.edit().putLong("last_poll_ms", v).apply() }

    /** The driver already went through the one-time setup screen (shown once after the first On duty). */
    var setupSeen: Boolean
        get() = p.getBoolean("setup_seen", false)
        set(v) { p.edit().putBoolean("setup_seen", v).apply() }

    fun clearTracked() { p.edit().remove("tracked_call_id").remove("tracked_status").remove("rang_for_count").remove("tracked_again_at_ms").apply() }
}
