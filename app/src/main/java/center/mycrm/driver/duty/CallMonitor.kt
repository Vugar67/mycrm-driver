package center.mycrm.driver.duty

import android.content.Context
import center.mycrm.driver.BuildConfig
import center.mycrm.driver.core.CallRules
import center.mycrm.driver.core.CallRules.Transition
import center.mycrm.driver.core.PickupCall
import center.mycrm.driver.core.ReplyOption
import center.mycrm.driver.data.AuthRequiredException
import center.mycrm.driver.data.CallsRepo
import center.mycrm.driver.data.SupabaseClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant

/**
 * v1.13: ONE place that reads the driver's call situation and decides what the phone does — used by the On duty service
 * (every 30 s, app closed or not) and by the open app (every 10 s). A mutex keeps the two from overlapping; the ring itself is
 * guarded by the server's ring_count, so the same ring is never played twice.
 *
 * The record is the truth: here nothing is written except "I rang" (driver_call_ring) — answers go through the screen.
 */
object CallMonitor {

    /** A one-shot request to the UI (the screens consume it by sequence number). */
    data class Event(val seq: Long, val kind: Transition, val callId: Long)

    data class DutySnapshot(
        val onDuty: Boolean = false,
        val serviceRunning: Boolean = false,
        val onDutySinceMs: Long = 0L,
        val lastPollMs: Long? = null,
        val lastError: String? = null,
        /** the migration is not run yet → no On duty switch at all */
        val available: Boolean = true,
        /** the call the phone shows (open, or answered and still relevant); null = nothing */
        val call: PickupCall? = null,
        val options: List<ReplyOption> = CallRules.DEFAULT_OPTIONS,
        val ringing: Boolean = false,
        val event: Event? = null
    )

    private val _state = MutableStateFlow(DutySnapshot())
    val state: StateFlow<DutySnapshot> = _state.asStateFlow()

    private val mutex = Mutex()
    private var seq = 0L
    private var optionsAt = 0L
    @Volatile private var tracked: PickupCall? = null
    private var restored = false

    fun appVersion(): String = "driver v" + BuildConfig.VERSION_NAME

    private fun repo(ctx: Context) = CallsRepo(SupabaseClient.get(ctx), appVersion())

    /** Called by the service when it starts / stops, and by the app at start, so the switch shows the truth. */
    fun setService(ctx: Context, running: Boolean) {
        val p = DutyPrefs(ctx)
        _state.update { it.copy(onDuty = p.onDuty, serviceRunning = running, onDutySinceMs = p.onDutySinceMs) }
    }

    fun setOnDuty(ctx: Context, on: Boolean) {
        val p = DutyPrefs(ctx)
        p.onDuty = on
        if (on) p.onDutySinceMs = System.currentTimeMillis()
        _state.update { it.copy(onDuty = on, onDutySinceMs = p.onDutySinceMs) }
    }

    /** The phone remembers which call it showed, so a restarted process does not ring for it again as "new". */
    private fun restore(ctx: Context) {
        if (restored) return
        restored = true
        val p = DutyPrefs(ctx)
        val id = p.trackedCallId
        if (id > 0L) {
            // a stub until the server is readable again: it never rings by itself (next ring far ahead), fresh data replaces it
            tracked = PickupCall(
                id = id, status = p.trackedStatus ?: "sent", statusNow = p.trackedStatus ?: "sent", orderNums = emptyList(),
                ringCount = p.rangForCount.coerceAtLeast(0), ringsMax = 3, nextRingAt = Instant.now().plusSeconds(24 * 3600), createdAt = null,
                againAt = p.trackedAgainAtMs.takeIf { it > 0L }?.let { Instant.ofEpochMilli(it) }
            )
        }
    }

    private fun remember(ctx: Context, c: PickupCall?) {
        tracked = c
        val p = DutyPrefs(ctx)
        if (c == null) p.clearTracked() else { p.trackedCallId = c.id; p.trackedStatus = c.status; p.trackedAgainAtMs = c.againAt?.toEpochMilli() ?: 0L }
    }

    /** Stops the sound without the "ring ended" callback (the caller re-posts or cancels the notification itself). */
    private fun silence() {
        Ringer.onEnded = null
        Ringer.stop()
        _state.update { it.copy(ringing = false) }
    }

    private fun emit(kind: Transition, callId: Long) {
        seq++
        _state.update { it.copy(event = Event(seq, kind, callId)) }
    }

    /** One reading of the situation. Never throws; errors land in lastError (and AuthRequired signs the service off). */
    suspend fun tick(ctx: Context, source: String) {
        if (!mutex.tryLock()) return   // the other caller is in the middle of a reading
        try {
            restore(ctx)
            val sb = SupabaseClient.get(ctx)
            if (!sb.isSignedIn) { _state.update { it.copy(call = null, lastError = "Not signed in") }; return }
            val r = repo(ctx)
            val now = Instant.now()
            val open = r.openCall()
            val tr = tracked
            val current: PickupCall? = when {
                tr == null -> null
                open != null && open.id == tr.id -> open
                else -> try { r.call(tr.id) } catch (e: AuthRequiredException) { throw e } catch (_: Exception) { tr }   // unreadable now ≠ gone
            }
            val t = CallRules.transition(tr, current, open, now)
            when (t) {
                Transition.NEW_CALL -> {
                    val c = open!!
                    DutyPrefs(ctx).rangForCount = -1
                    remember(ctx, c)
                    Notifications.manager(ctx).notify(Notifications.ID_CALL, Notifications.call(ctx, c, ringing = CallRules.ringDue(c, now)))
                    emit(t, c.id)
                    if (CallRules.ringDue(c, now)) ring(ctx, r, c)
                }
                Transition.REOPENED, Transition.RE_RING -> {   // sent again / Call again / more orders → the rings start over
                    val c = current!!
                    DutyPrefs(ctx).rangForCount = -1
                    remember(ctx, c)
                    Notifications.manager(ctx).notify(Notifications.ID_CALL, Notifications.call(ctx, c, ringing = CallRules.ringDue(c, now)))
                    emit(t, c.id)
                    if (CallRules.ringDue(c, now)) ring(ctx, r, c)
                }
                Transition.RING -> {
                    val c = current!!
                    remember(ctx, c)
                    emit(t, c.id)
                    ring(ctx, r, c)
                }
                Transition.CANCELLED_AFTER_ACCEPT -> {
                    val c = current!!
                    silence()
                    Notifications.cancelCall(ctx)
                    Notifications.manager(ctx).notify(Notifications.ID_CANCEL, Notifications.cancelled(ctx, c))
                    Ringer.shortSignal(ctx)
                    remember(ctx, c)
                    emit(t, c.id)
                }
                Transition.CANCELLED_QUIET, Transition.CLOSED_QUIET -> {
                    silence()
                    Notifications.cancelCall(ctx)
                    remember(ctx, null)
                    emit(t, tr?.id ?: 0L)
                }
                Transition.ANSWERED -> {
                    silence()
                    Notifications.cancelCall(ctx)
                    remember(ctx, current)
                    emit(t, current!!.id)
                }
                Transition.NONE -> {
                    if (current != null) remember(ctx, current)
                    else if (tr != null && tr.isClosed) remember(ctx, null)
                }
            }
            if (System.currentTimeMillis() - optionsAt > 5 * 60_000L) {
                optionsAt = System.currentTimeMillis()
                val opts = r.options()
                _state.update { it.copy(options = opts) }
            }
            val ms = System.currentTimeMillis()
            DutyPrefs(ctx).lastPollMs = ms
            _state.update { it.copy(call = tracked, lastPollMs = ms, lastError = null, available = r.available, ringing = Ringer.isRinging) }
        } catch (e: AuthRequiredException) {
            // the session is gone: a phone that cannot read its calls is not on duty — stop the service and say so
            silence()
            remember(ctx, null)
            Notifications.cancelCall(ctx)
            if (DutyPrefs(ctx).onDuty) {
                DutyService.setOnDuty(ctx, false)
                try { Notifications.manager(ctx).notify(Notifications.ID_CANCEL, Notifications.signedOut(ctx)) } catch (_: Exception) { }
            }
            _state.update { it.copy(call = null, onDuty = false, lastError = "Signed out — open the app and sign in") }
        } catch (e: Exception) {
            _state.update { it.copy(lastError = e.message?.take(80) ?: "No connection", ringing = Ringer.isRinging) }
        } finally {
            mutex.unlock()
        }
    }

    /**
     * Plays one ring and tells the server (ring_count + 1, next ring in 2 min). Guard = CallRules.mayRing: never twice for one server
     * count, never within RING_GAP_MS of the last start. A failed report leaves the count alone — the phone rings again after the gap
     * and reports again (a spare ring on a bad network beats a mute phone; review 21.12 № 1).
     */
    private suspend fun ring(ctx: Context, r: CallsRepo, c: PickupCall) {
        val p = DutyPrefs(ctx)
        val nowMs = System.currentTimeMillis()
        if (!CallRules.mayRing(p.rangForCount, c.ringCount, p.lastRingStartedMs, nowMs)) return
        if (Ringer.isRinging) return
        p.lastRingStartedMs = nowMs
        val app = ctx.applicationContext
        Ringer.onEnded = { onRingEnded(app) }
        val sound = Ringer.start(app, CallRules.RING_MS)
        _state.update { it.copy(ringing = true, lastError = if (sound) it.lastError else "No sound: the ringtone could not play (vibration only)") }
        try {
            val res = r.ring(c.id)
            val count = res?.optInt("ring_count", c.ringCount + 1) ?: (c.ringCount + 1)
            p.rangForCount = count
            val after = c.copy(ringCount = count, nextRingAt = center.mycrm.driver.core.Rules.parseInstant(res?.optString("next_ring_at", null)) ?: c.nextRingAt)
            remember(ctx, after)
        } catch (_: Exception) {
            // the server did not hear "I rang": keep rangForCount as it was — after RING_GAP_MS the phone may ring and report again
        }
        try { Notifications.manager(ctx).notify(Notifications.ID_CALL, Notifications.call(ctx, tracked ?: c, ringing = true)) } catch (_: Exception) { }
    }

    /** The ring ended (timer / answer / screen opened): the notification stops saying "ringing", the state too (review № 3). */
    private fun onRingEnded(ctx: Context) {
        _state.update { it.copy(ringing = false) }
        val c = tracked ?: return
        if (c.isOpen) {
            try { Notifications.manager(ctx).notify(Notifications.ID_CALL, Notifications.call(ctx, c, ringing = false)) } catch (_: Exception) { }
        }
    }

    // ---- what the screens tell us ----------------------------------------------------------------------

    /** The driver opened the call screen: the noise stops; the server learns "seen". */
    suspend fun opened(ctx: Context) {
        silence()
        onRingEnded(ctx.applicationContext)
        val c = tracked ?: return
        if (c.isOpen) {
            try {
                val res = repo(ctx).seen(c.id)
                if (res?.optString("status") == "seen" && c.status == "sent") remember(ctx, c.copy(status = "seen", statusNow = "seen"))
                _state.update { it.copy(call = tracked) }
            } catch (_: Exception) { }
        }
    }

    /** The answer went through (or failed with the server's message). Returns the refreshed call. */
    suspend fun answer(ctx: Context, reply: String, minutes: Int?, reason: String?): PickupCall? {
        val c = tracked ?: return null
        silence()
        repo(ctx).answer(c.id, reply, minutes, reason)
        Notifications.cancelCall(ctx)
        val fresh = try { repo(ctx).call(c.id) } catch (_: Exception) { null } ?: c.copy(status = if (reply == "eta") "accepted" else "declined")
        remember(ctx, fresh)
        _state.update { it.copy(call = fresh, ringing = false) }
        return fresh
    }

    /** The driver closed the screen of a finished call (cancelled / arrived / declined) — forget it. */
    fun dismiss(ctx: Context) {
        val c = tracked
        if (c != null && (c.isClosed || c.isDeclined)) {
            remember(ctx, null)
            _state.update { it.copy(call = null) }
        }
        try { Notifications.manager(ctx).cancel(Notifications.ID_CANCEL) } catch (_: Exception) { }
    }

    fun stopRinging(ctx: Context? = null) {
        silence()
        if (ctx != null) onRingEnded(ctx.applicationContext)
    }

    /** Settings → Test ring: 5 seconds of the real ringtone on the alarm stream. */
    fun testRing(ctx: Context): Boolean {
        Ringer.onEnded = { _state.update { it.copy(ringing = false) } }
        val ok = Ringer.start(ctx, 5_000L)
        _state.update { it.copy(ringing = ok) }
        return ok
    }

    fun forgetAll(ctx: Context) {
        silence()
        remember(ctx, null)
        Notifications.cancelCall(ctx)
        _state.update { DutySnapshot(available = it.available) }
    }
}
