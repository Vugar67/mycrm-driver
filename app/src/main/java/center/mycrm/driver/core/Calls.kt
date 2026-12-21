package center.mycrm.driver.core

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * v1.13: the pickup call — "come to the warehouse, your bags are ready" (table driver_calls, add_driver_calls.sql).
 * Pure Kotlin: no Android, no JSON — the service and the screens both decide through these rules, and the tests cover them.
 *
 * Statuses as the database writes them: sent → seen → accepted / declined / arrived / cancelled.
 * The record is the truth; the phone's sound is only the alarm. The ring schedule lives in the record
 * (ring_count / rings_max / next_ring_at): the app asks "is a ring due?" and tells the server "I rang" (driver_call_ring).
 */
data class PickupCall(
    val id: Long,
    val status: String,
    /** status as the server computes it now ('expired' for an unanswered call older than 10 min) — informational for the UI. */
    val statusNow: String,
    val orderNums: List<String>,
    val ringCount: Int,
    val ringsMax: Int,
    val nextRingAt: Instant?,
    val createdAt: Instant?,
    val againAt: Instant? = null,
    val etaMinutes: Int? = null,
    val etaAt: Instant? = null,
    val replyReason: String? = null,
    /** the driver first said "N min", then "Can't come" — the N is kept here */
    val changedFromMinutes: Int? = null,
    val cancelledReason: String? = null,
    val arrivedBy: String? = null
) {
    val isOpen: Boolean get() = status == "sent" || status == "seen"
    val isAccepted: Boolean get() = status == "accepted"
    val isDeclined: Boolean get() = status == "declined"
    val isClosed: Boolean get() = status == "arrived" || status == "cancelled"
}

/** One answer button (table driver_reply_options, edited by the admin in Directory → Driver replies). */
data class ReplyOption(val id: Long, val kind: String, val label: String, val minutes: Int?, val sortOrder: Int) {
    val isEta: Boolean get() = kind == "eta"
}

object CallRules {

    /** How long the phone rings for one ring (the record says WHEN; this says how long). */
    const val RING_MS: Long = 60_000L
    /** The On duty service asks the server this often. */
    const val DUTY_POLL_MS: Long = 30_000L
    /** The app asks this often while it is open (the same 10 s as the deliveries list). */
    const val FOREGROUND_POLL_MS: Long = 10_000L

    /** The built-in answers, used only until the table is readable (the admin's list replaces them). */
    val DEFAULT_OPTIONS: List<ReplyOption> = listOf(
        ReplyOption(-10, "eta", "10 min", 10, 10), ReplyOption(-20, "eta", "20 min", 20, 20), ReplyOption(-30, "eta", "30 min", 30, 30),
        ReplyOption(-45, "eta", "45 min", 45, 40), ReplyOption(-60, "eta", "60 min", 60, 50), ReplyOption(-90, "eta", "90 min", 90, 60),
        ReplyOption(-101, "cannot", "Busy on deliveries", null, 110), ReplyOption(-102, "cannot", "Too far away", null, 120),
        ReplyOption(-103, "cannot", "Car problem", null, 130), ReplyOption(-104, "cannot", "Other", null, 190)
    )

    /** A ring is due: the call is open, the server's next_ring_at has come and the rings are not used up. */
    fun ringDue(call: PickupCall?, now: Instant = Instant.now()): Boolean {
        if (call == null || !call.isOpen) return false
        if (call.ringCount >= call.ringsMax) return false
        val at = call.nextRingAt ?: return true
        return !at.isAfter(now)
    }

    /** What the phone does when a call it was tracking is cancelled. */
    enum class CancelKind {
        /** the dispatcher pressed ✖ Cancel call → "Pickup cancelled — no need to come" */
        DISPATCHER,
        /** superseded by a new call, or the orders left (reassigned / deleted / cancelled) → close quietly */
        QUIET
    }

    fun cancelKind(cancelledReason: String?): CancelKind =
        if ((cancelledReason ?: "").startsWith("dispatcher")) CancelKind.DISPATCHER else CancelKind.QUIET

    /** What changed between two readings of the driver's call situation. */
    enum class Transition {
        /** nothing to do */
        NONE,
        /** a new open call appeared (or a different one than the tracked) → show it, ring if due */
        NEW_CALL,
        /** the tracked call is still open and a ring is due */
        RING,
        /** the tracked call went accepted → sent again (he was late / the dispatcher pressed Call again) → show + ring */
        REOPENED,
        /** the dispatcher pressed 🔔 Call again or sent more orders (again_at moved) while the call is open → ring anew, whatever was rung before */
        RE_RING,
        /** the dispatcher cancelled it while the driver had said he is coming → short signal + "no need to come" */
        CANCELLED_AFTER_ACCEPT,
        /** the dispatcher cancelled an unanswered call → close quietly */
        CANCELLED_QUIET,
        /** superseded / orders left / arrived → close quietly */
        CLOSED_QUIET,
        /** the driver answered on another device, or the answer landed → stop ringing, show the answer */
        ANSWERED
    }

    /**
     * @param tracked the call the phone was showing (as last read), null when none
     * @param current the same call as read now (null when it is not readable any more), ignored when tracked is null
     * @param open the newest open call of the driver as read now (sent/seen), null when none
     */
    fun transition(tracked: PickupCall?, current: PickupCall?, open: PickupCall?, now: Instant = Instant.now()): Transition {
        if (tracked == null) return if (open != null) Transition.NEW_CALL else Transition.NONE
        // a different open call than the one we show → switch to it
        if (open != null && open.id != tracked.id) return Transition.NEW_CALL
        val cur = current ?: return Transition.CLOSED_QUIET
        return when {
            cur.isOpen && !tracked.isOpen -> Transition.REOPENED                 // accepted/declined → sent again
            cur.isOpen && cur.againAt != null && cur.againAt != tracked.againAt -> Transition.RE_RING   // Call again / append restarted the rings
            cur.isOpen && ringDue(cur, now) -> Transition.RING
            cur.isOpen -> Transition.NONE
            cur.status == "cancelled" && tracked.isAccepted && cancelKind(cur.cancelledReason) == CancelKind.DISPATCHER -> Transition.CANCELLED_AFTER_ACCEPT
            cur.status == "cancelled" && cancelKind(cur.cancelledReason) == CancelKind.DISPATCHER -> Transition.CANCELLED_QUIET
            cur.status == "cancelled" || cur.status == "arrived" -> Transition.CLOSED_QUIET
            (cur.isAccepted || cur.isDeclined) && tracked.isOpen -> Transition.ANSWERED
            else -> Transition.NONE
        }
    }

    /** The answers split for the screen: minutes first (sorted), then the reasons. Inactive ones never reach the app. */
    fun etaOptions(all: List<ReplyOption>): List<ReplyOption> = all.filter { it.isEta && it.minutes != null }.sortedWith(compareBy({ it.sortOrder }, { it.minutes }))
    fun cannotOptions(all: List<ReplyOption>): List<ReplyOption> = all.filter { !it.isEta }.sortedWith(compareBy({ it.sortOrder }, { it.label }))

    /** "by 14:35" for an accepted call (Dubai clock); "" when there is no ETA. */
    fun etaByText(etaAt: Instant?, zone: ZoneId = Rules.DUBAI): String =
        etaAt?.let { "by " + DateTimeFormatter.ofPattern("HH:mm").format(it.atZone(zone)) } ?: ""

    /** "2 bags" / "1 bag" — the headline of the call screen. */
    fun bagsText(n: Int): String = "$n bag" + (if (n == 1) "" else "s")

    /** The one line under the title: what the driver said. */
    fun answerLine(call: PickupCall): String = when (call.status) {
        "accepted" -> "You said: coming in ${call.etaMinutes ?: "?"} min · " + etaByText(call.etaAt)
        "declined" -> "You said: can't come" + (call.replyReason?.let { " — $it" } ?: "") +
            (call.changedFromMinutes?.let { " (was: $it min)" } ?: "")
        "arrived" -> "Bags picked up ✓"
        "cancelled" -> if (cancelKind(call.cancelledReason) == CancelKind.DISPATCHER) "Pickup cancelled — no need to come" else "This call is closed"
        else -> ""
    }

    /** Gap after a ring starts before the phone may start another one (the ring itself + a margin). */
    const val RING_GAP_MS: Long = RING_MS + 30_000L

    /**
     * The phone-side guard: may a ring start now?
     * - never twice for the same server count (rangForCount = the server's ring_count after our last reported ring);
     * - never within RING_GAP_MS of the last ring start — this, not the count, protects the case "the ring played but the report
     *   to the server failed": next time the server still says "due", the phone rings again and reports again (review 21.12 № 1).
     */
    fun mayRing(rangForCount: Int, serverRingCount: Int, lastRingStartedMs: Long, nowMs: Long): Boolean {
        if (rangForCount >= serverRingCount + 1) return false
        if (lastRingStartedMs > 0 && nowMs - lastRingStartedMs < RING_GAP_MS) return false
        return true
    }

    /** The ring the phone may start now, as a pair (should ring, ring number 1..N) — for the notification text. */
    fun ringNumber(call: PickupCall): Int = (call.ringCount + 1).coerceAtMost(call.ringsMax.coerceAtLeast(1))

    /** Whether a call read from the server is worth tracking at all (open or answered-and-still-relevant). */
    fun worthTracking(call: PickupCall?): Boolean = call != null && !call.isClosed

    /** The age of the wait in minutes, from the last ring restart (again_at) or creation — for "waiting · 3 min". */
    fun waitMinutes(call: PickupCall, now: Instant = Instant.now()): Long {
        val from = call.againAt ?: call.createdAt ?: return 0
        return java.time.Duration.between(from, now).toMinutes().coerceAtLeast(0)
    }
}
