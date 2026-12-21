package center.mycrm.driver.data

import center.mycrm.driver.core.CallRules
import center.mycrm.driver.core.PickupCall
import center.mycrm.driver.core.ReplyOption
import center.mycrm.driver.core.Rules
import org.json.JSONArray
import org.json.JSONObject

/**
 * v1.13: the pickup call (add_driver_calls.sql) — reads driver_calls_live, writes only through the RPCs.
 * Shared by the On duty service and the screens (one SupabaseClient per process, see SupabaseClient.get).
 *
 * Before the migration is run the view does not exist (404 / "driver_calls_live" in the message): the app behaves as before
 * v1.13 — no On duty switch, no call screen — and asks again every 5 minutes.
 */
class CallsRepo(private val sb: SupabaseClient, private val appVersion: String) {

    @Volatile private var missingAt = 0L

    /** false = the database does not have the calls yet (migration not run) — the UI hides On duty. */
    val available: Boolean get() = missingAt == 0L || System.currentTimeMillis() - missingAt >= 5 * 60_000L

    private val columns = "id,status,status_now,order_nums,ring_count,rings_max,next_ring_at,created_at,again_at," +
        "eta_minutes,eta_at,reply_reason,changed_from_minutes,cancelled_reason,arrived_by"

    private fun missing(e: SupabaseException): Boolean =
        e.status == 404 || (e.message ?: "").contains("driver_calls") || (e.message ?: "").contains("driver_reply_options")

    /** The newest open call of the signed-in driver (RLS shows only his), or null. */
    suspend fun openCall(): PickupCall? {
        if (!available) return null
        return try {
            val arr = sb.select(
                "driver_calls_live",
                mapOf("status" to "in.(sent,seen)", "order" to "created_at.desc", "limit" to "1", "select" to columns)
            )
            missingAt = 0L
            if (arr.length() == 0) null else Parse.call(arr.getJSONObject(0))
        } catch (e: SupabaseException) {
            if (missing(e)) { missingAt = System.currentTimeMillis(); null } else throw e
        }
    }

    /** One call by id (the one the phone is tracking) — null when it is not readable any more. */
    suspend fun call(id: Long): PickupCall? {
        val arr = sb.select("driver_calls_live", mapOf("id" to "eq.$id", "limit" to "1", "select" to columns))
        return if (arr.length() == 0) null else Parse.call(arr.getJSONObject(0))
    }

    /** The admin's answer buttons; the built-in list when the table is not readable. */
    suspend fun options(): List<ReplyOption> = try {
        val arr = sb.select(
            "driver_reply_options",
            mapOf("active" to "eq.true", "select" to "id,kind,label,minutes,sort_order", "order" to "sort_order.asc,id.asc", "limit" to "100")
        )
        val list = (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val kind = o.str("kind") ?: return@mapNotNull null
            val label = o.str("label") ?: return@mapNotNull null
            ReplyOption(o.optLong("id", 0L), kind, label, if (o.isNull("minutes")) null else o.optInt("minutes"), o.optInt("sort_order", 100))
        }
        if (list.isEmpty()) CallRules.DEFAULT_OPTIONS else list
    } catch (e: AuthRequiredException) {
        throw e
    } catch (_: Exception) {
        CallRules.DEFAULT_OPTIONS
    }

    private fun args(id: Long): JSONObject = JSONObject().put("p_call_id", id).put("p_app_version", appVersion)

    suspend fun seen(id: Long): JSONObject? = sb.rpc("driver_call_seen", args(id)) as? JSONObject

    suspend fun ring(id: Long): JSONObject? = sb.rpc("driver_call_ring", args(id)) as? JSONObject

    /** reply = "eta" (minutes) or "cannot" (reason). The server refuses a second answer, except accepted → cannot once. */
    suspend fun answer(id: Long, reply: String, minutes: Int?, reason: String?): JSONObject? {
        val a = args(id).put("p_reply", reply)
        if (minutes != null) a.put("p_minutes", minutes)
        if (reason != null) a.put("p_reason", reason)
        return sb.rpc("driver_call_answer", a) as? JSONObject
    }
}

internal fun Parse.call(o: JSONObject): PickupCall {
    val nums = ArrayList<String>()
    val arr: JSONArray? = o.optJSONArray("order_nums")
    if (arr != null) for (i in 0 until arr.length()) arr.optString(i, null)?.let { if (it.isNotEmpty()) nums.add(it) }
    return PickupCall(
        id = o.optLong("id", 0L),
        status = o.str("status") ?: "sent",
        statusNow = o.str("status_now") ?: (o.str("status") ?: "sent"),
        orderNums = nums,
        ringCount = o.optInt("ring_count", 0),
        ringsMax = o.optInt("rings_max", 3),
        nextRingAt = Rules.parseInstant(o.str("next_ring_at")),
        createdAt = Rules.parseInstant(o.str("created_at")),
        againAt = Rules.parseInstant(o.str("again_at")),
        etaMinutes = if (o.isNull("eta_minutes")) null else o.optInt("eta_minutes"),
        etaAt = Rules.parseInstant(o.str("eta_at")),
        replyReason = o.str("reply_reason"),
        changedFromMinutes = if (o.isNull("changed_from_minutes")) null else o.optInt("changed_from_minutes"),
        cancelledReason = o.str("cancelled_reason"),
        arrivedBy = o.str("arrived_by")
    )
}
