package center.mycrm.driver.core

import center.mycrm.driver.core.CallRules.Transition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class CallRulesTest {

    private val now: Instant = Instant.parse("2026-12-21T10:00:00Z")

    private fun call(
        id: Long = 7, status: String = "sent", ringCount: Int = 0, ringsMax: Int = 3, nextRingAt: Instant? = now.minusSeconds(1),
        etaMinutes: Int? = null, etaAt: Instant? = null, reason: String? = null, cancelledReason: String? = null, changedFrom: Int? = null
    ) = PickupCall(
        id = id, status = status, statusNow = status, orderNums = listOf("ORD-1", "ORD-2"), ringCount = ringCount, ringsMax = ringsMax,
        nextRingAt = nextRingAt, createdAt = now.minusSeconds(120), etaMinutes = etaMinutes, etaAt = etaAt, replyReason = reason,
        cancelledReason = cancelledReason, changedFromMinutes = changedFrom
    )

    // ---- ring schedule lives in the record ----

    @Test fun ringDueWhenOpenAndTimeCame() { assertTrue(CallRules.ringDue(call(), now)) }
    @Test fun noRingBeforeNextRingAt() { assertFalse(CallRules.ringDue(call(nextRingAt = now.plusSeconds(90)), now)) }
    @Test fun noRingWhenRingsUsedUp() { assertFalse(CallRules.ringDue(call(ringCount = 3, ringsMax = 3), now)) }
    @Test fun ringsAgainAfterCallAgainRaisedMax() { assertTrue(CallRules.ringDue(call(ringCount = 3, ringsMax = 6), now)) }
    @Test fun noRingOnceAnswered() {
        assertFalse(CallRules.ringDue(call(status = "accepted"), now))
        assertFalse(CallRules.ringDue(call(status = "declined"), now))
        assertFalse(CallRules.ringDue(call(status = "cancelled"), now))
        assertFalse(CallRules.ringDue(null, now))
    }
    @Test fun seenStillRings() { assertTrue(CallRules.ringDue(call(status = "seen"), now)) }
    @Test fun nullNextRingMeansNow() { assertTrue(CallRules.ringDue(call(nextRingAt = null), now)) }

    // ---- cancel kinds: only the dispatcher's cancel says "no need to come" ----

    @Test fun dispatcherCancelIsLoud() {
        assertEquals(CallRules.CancelKind.DISPATCHER, CallRules.cancelKind("dispatcher"))
        assertEquals(CallRules.CancelKind.DISPATCHER, CallRules.cancelKind("dispatcher: orders returned"))
    }
    @Test fun supersededAndOrdersGoneAreQuiet() {
        for (r in listOf("superseded", "orders reassigned", "orders deleted", "orders cancelled", null, "")) {
            assertEquals(r ?: "null", CallRules.CancelKind.QUIET, CallRules.cancelKind(r))
        }
    }

    // ---- transitions ----

    @Test fun nothingTrackedAndNothingOpen() { assertEquals(Transition.NONE, CallRules.transition(null, null, null, now)) }
    @Test fun newCallAppears() { assertEquals(Transition.NEW_CALL, CallRules.transition(null, null, call(), now)) }
    @Test fun aDifferentOpenCallReplacesTheTracked() {
        assertEquals(Transition.NEW_CALL, CallRules.transition(call(id = 7, status = "declined"), call(id = 7, status = "declined"), call(id = 9), now))
    }
    @Test fun trackedOpenRingDue() { assertEquals(Transition.RING, CallRules.transition(call(), call(ringCount = 1), call(ringCount = 1), now)) }
    @Test fun trackedOpenRingNotDue() {
        assertEquals(Transition.NONE, CallRules.transition(call(), call(nextRingAt = now.plusSeconds(60)), call(nextRingAt = now.plusSeconds(60)), now))
    }
    @Test fun acceptedThenSentAgainReopens() {
        val acc = call(status = "accepted", etaMinutes = 30, etaAt = now.minusSeconds(60))
        assertEquals(Transition.REOPENED, CallRules.transition(acc, call(status = "sent"), call(status = "sent"), now))
    }
    @Test fun declinedThenCallAgainReopens() {
        assertEquals(Transition.REOPENED, CallRules.transition(call(status = "declined", reason = "Car problem"), call(), call(), now))
    }
    @Test fun dispatcherCancelAfterAcceptIsLoud() {
        val acc = call(status = "accepted", etaMinutes = 20, etaAt = now.plusSeconds(600))
        assertEquals(Transition.CANCELLED_AFTER_ACCEPT, CallRules.transition(acc, call(status = "cancelled", cancelledReason = "dispatcher"), null, now))
    }
    @Test fun dispatcherCancelOfUnansweredIsQuiet() {
        assertEquals(Transition.CANCELLED_QUIET, CallRules.transition(call(), call(status = "cancelled", cancelledReason = "dispatcher: test"), null, now))
    }
    @Test fun supersededAfterAcceptIsQuietNotNoNeedToCome() {
        val acc = call(status = "accepted", etaMinutes = 20, etaAt = now.minusSeconds(60))
        assertEquals(Transition.NEW_CALL, CallRules.transition(acc, call(status = "cancelled", cancelledReason = "superseded"), call(id = 8), now))
        assertEquals(Transition.CLOSED_QUIET, CallRules.transition(acc, call(status = "cancelled", cancelledReason = "superseded"), null, now))
    }
    @Test fun arrivedClosesQuietly() {
        val acc = call(status = "accepted", etaMinutes = 20, etaAt = now.plusSeconds(60))
        assertEquals(Transition.CLOSED_QUIET, CallRules.transition(acc, call(status = "arrived"), null, now))
    }
    @Test fun unreadableTrackedCallClosesQuietly() { assertEquals(Transition.CLOSED_QUIET, CallRules.transition(call(), null, null, now)) }
    @Test fun answeredElsewhereStopsRinging() {
        assertEquals(Transition.ANSWERED, CallRules.transition(call(), call(status = "accepted", etaMinutes = 10, etaAt = now.plusSeconds(600)), null, now))
        assertEquals(Transition.ANSWERED, CallRules.transition(call(), call(status = "declined", reason = "Other"), null, now))
    }
    @Test fun callAgainMovesAgainAtAndRingsAnew() {
        val before = call(ringCount = 3, ringsMax = 3, nextRingAt = now.minusSeconds(300)).copy(againAt = null)
        val after = call(ringCount = 3, ringsMax = 6, nextRingAt = now.minusSeconds(1)).copy(againAt = now.minusSeconds(1))
        assertEquals(Transition.RE_RING, CallRules.transition(before, after, after, now))
        // the same again_at read twice → an ordinary ring decision
        assertEquals(Transition.RING, CallRules.transition(after, after, after, now))
        val later = after.copy(againAt = now.plusSeconds(600), nextRingAt = now.plusSeconds(600))
        assertEquals(Transition.RE_RING, CallRules.transition(after, later, later, now))
    }

    // ---- the phone-side ring guard (review 21.12 № 1) ----

    @Test fun mayRingNormalPath() {
        assertTrue(CallRules.mayRing(rangForCount = -1, serverRingCount = 0, lastRingStartedMs = 0L, nowMs = 1_000_000L))
        assertFalse(CallRules.mayRing(rangForCount = 1, serverRingCount = 0, lastRingStartedMs = 0L, nowMs = 1_000_000L))   // already rang for count 1
        assertTrue(CallRules.mayRing(rangForCount = 1, serverRingCount = 1, lastRingStartedMs = 0L, nowMs = 1_000_000L))     // the server counted it → next
    }
    @Test fun failedReportDoesNotSilenceThePhone() {
        // the ring played at t0 but the report failed: rangForCount stays at the server's old count
        val t0 = 1_000_000L
        assertFalse(CallRules.mayRing(rangForCount = 0, serverRingCount = 0, lastRingStartedMs = t0, nowMs = t0 + 30_000L))       // still inside the ring
        assertTrue(CallRules.mayRing(rangForCount = 0, serverRingCount = 0, lastRingStartedMs = t0, nowMs = t0 + CallRules.RING_GAP_MS))   // rings again, reports again
    }

    @Test fun acceptedStaysAcceptedIsNothing() {
        val acc = call(status = "accepted", etaMinutes = 20, etaAt = now.plusSeconds(60))
        assertEquals(Transition.NONE, CallRules.transition(acc, acc, null, now))
    }

    // ---- options and texts ----

    @Test fun optionsSplitAndSorted() {
        val all = listOf(
            ReplyOption(3, "cannot", "Other", null, 190), ReplyOption(1, "eta", "30 min", 30, 30), ReplyOption(2, "eta", "10 min", 10, 10),
            ReplyOption(4, "cannot", "Car problem", null, 130), ReplyOption(5, "eta", "broken", null, 5)
        )
        assertEquals(listOf(10, 30), CallRules.etaOptions(all).map { it.minutes })
        assertEquals(listOf("Car problem", "Other"), CallRules.cannotOptions(all).map { it.label })
    }
    @Test fun defaultOptionsMatchTheMigrationSeed() {
        assertEquals(listOf(10, 20, 30, 45, 60, 90), CallRules.etaOptions(CallRules.DEFAULT_OPTIONS).map { it.minutes })
        assertEquals(listOf("Busy on deliveries", "Too far away", "Car problem", "Other"), CallRules.cannotOptions(CallRules.DEFAULT_OPTIONS).map { it.label })
    }
    @Test fun etaByTextIsDubaiClock() { assertEquals("by 14:35", CallRules.etaByText(Instant.parse("2026-12-21T10:35:00Z"))) }
    @Test fun answerLines() {
        assertEquals("You said: coming in 30 min · by 14:35", CallRules.answerLine(call(status = "accepted", etaMinutes = 30, etaAt = Instant.parse("2026-12-21T10:35:00Z"))))
        assertEquals("You said: can't come — Car problem (was: 30 min)", CallRules.answerLine(call(status = "declined", reason = "Car problem", changedFrom = 30)))
        assertEquals("You said: can't come — Too far away", CallRules.answerLine(call(status = "declined", reason = "Too far away")))
        assertEquals("Pickup cancelled — no need to come", CallRules.answerLine(call(status = "cancelled", cancelledReason = "dispatcher")))
        assertEquals("This call is closed", CallRules.answerLine(call(status = "cancelled", cancelledReason = "superseded")))
        assertEquals("", CallRules.answerLine(call()))
    }
    @Test fun bagsAndRingNumber() {
        assertEquals("1 bag", CallRules.bagsText(1)); assertEquals("3 bags", CallRules.bagsText(3))
        assertEquals(1, CallRules.ringNumber(call())); assertEquals(3, CallRules.ringNumber(call(ringCount = 2))); assertEquals(3, CallRules.ringNumber(call(ringCount = 5)))
    }
    @Test fun waitMinutesFromAgainAtWhenPresent() {
        val c = call().copy(createdAt = now.minusSeconds(3600), againAt = now.minusSeconds(180))
        assertEquals(3L, CallRules.waitMinutes(c, now))
        assertEquals(2L, CallRules.waitMinutes(call(), now))
    }
}
