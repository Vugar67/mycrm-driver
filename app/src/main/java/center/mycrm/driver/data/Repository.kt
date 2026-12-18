package center.mycrm.driver.data

import android.os.Build
import center.mycrm.driver.BuildConfig
import center.mycrm.driver.core.Rules
import org.json.JSONArray
import org.json.JSONObject

/** The driver's working set: En Route orders with their items, and today's delivered orders. */
data class Snapshot(
    val orders: List<Order>,
    val items: Map<String, List<OrderItem>>,
    val doneToday: List<Order>,
    /** false = orders.route_seq is not in the database yet (add_driver_route.sql not run) → the route UI is hidden. */
    val routeAvailable: Boolean = true,
    /** v1.5: planned trips up to today + trips done today (empty when add_trips.sql is not run). */
    val trips: List<Trip> = emptyList(),
    /** v1.6: false = orders.picked_up_at is not in the database yet (add_driver_pickup.sql not run) → no Scan button. */
    val pickupAvailable: Boolean = true,
    /** v1.10: false = orders.geo_* are not in the database yet (add_order_geo.sql not run) → no Map button. */
    val geoAvailable: Boolean = true
)

/** Thrown when the account exists but is not a usable driver account. */
class NotADriverException(message: String) : Exception(message)

class Repository(private val sb: SupabaseClient) {

    val appVersion: String = "driver v" + BuildConfig.VERSION_NAME

    private val orderColumns = listOf(
        "id", "order_num", "client_name", "client_number", "seller_name",
        "emirate", "city", "villa", "apt", "location_url",
        "sched_date", "sched_from", "sched_to", "driver_note", "priority",
        "payment_status", "delivery_status", "subtotal", "delivery_charge", "discount", "total",
        "delivered_at", "updated_by", "driver", "content_type",
        // v1.3 (add_driver_cash.sql must be run before this version is released)
        "cash_due", "cash_received",
        // v1.9: the 5% VAT box of the order (column since core v13.53, July 2026)
        "vat_applied"
    )

    /**
     * Optional column groups — each comes with its own migration. When the database does not have one yet
     * ("column orders.route_seq does not exist", 400), the select is retried without that group and the matching
     * part of the UI stays hidden (v1.4 route; v1.6 pickup scan).
     */
    private val routeColumns = listOf("route_seq")
    private val pickupColumns = listOf("picked_up_at", "picked_up_by")
    private val geoColumns = listOf("geo_lat", "geo_lng", "geo_src")   // v1.10 (add_order_geo.sql)
    @Volatile private var routeMissing = false
    @Volatile private var pickupMissing = false
    @Volatile private var geoMissing = false

    private fun columns(): String =
        (orderColumns + (if (routeMissing) emptyList() else routeColumns) + (if (pickupMissing) emptyList() else pickupColumns)
            + (if (geoMissing) emptyList() else geoColumns)).joinToString(",")

    private suspend fun selectOrders(params: Map<String, String>): JSONArray {
        for (attempt in 0 until 3) {
            try {
                return sb.select("orders", params + ("select" to columns()))
            } catch (e: SupabaseException) {
                val m = e.message ?: ""
                if (e.status == 400 && !routeMissing && routeColumns.any { m.contains(it) }) routeMissing = true
                else if (e.status == 400 && !pickupMissing && pickupColumns.any { m.contains(it) }) pickupMissing = true
                else if (e.status == 400 && !geoMissing && geoColumns.any { m.contains(it) }) geoMissing = true
                else throw e
            }
        }
        return sb.select("orders", params + ("select" to columns()))
    }

    /**
     * Resolves who is signed in: profile must have role 'driver' and be active, and a drivers row
     * must point at this user (drivers.profile_id) and be active.
     */
    suspend fun loadIdentity(): DriverIdentity {
        val uid = sb.userId ?: throw AuthRequiredException()
        val profiles = sb.select(
            "profiles",
            mapOf("id" to "eq.$uid", "select" to "id,email,name,role,active,deleted_at", "limit" to "1")
        )
        if (profiles.length() == 0) throw NotADriverException("No profile found for this account. Ask the admin.")
        val p = profiles.getJSONObject(0)
        val role = p.str("role")?.lowercase() ?: ""
        val active = !p.has("active") || p.isNull("active") || p.optBoolean("active", true)
        val deleted = p.str("deleted_at") != null
        if (role != "driver") throw NotADriverException("This account is not a driver account (role: ${role.ifEmpty { "none" }}). Ask the admin.")
        if (!active || deleted) throw NotADriverException("This account is deactivated. Ask the admin.")

        val drivers = sb.select(
            "drivers",
            mapOf("profile_id" to "eq.$uid", "select" to "*", "limit" to "1")
        )
        if (drivers.length() == 0) throw NotADriverException("Your account is not linked to a driver yet. Ask the admin (Directory → Drivers).")
        val d = drivers.getJSONObject(0)
        val dActive = !d.has("active") || d.isNull("active") || d.optBoolean("active", true)
        if (!dActive) throw NotADriverException("Driver record is inactive. Ask the admin.")
        val name = d.str("name") ?: throw NotADriverException("Driver record has no name.")

        return DriverIdentity(
            userId = uid,
            email = sb.userEmail ?: p.str("email") ?: "",
            profileName = p.str("name"),
            driverName = name,
            driverPhone = d.str("phone")
        )
    }

    suspend fun loadSnapshot(driverName: String): Snapshot {
        val raw = selectOrders(
            mapOf(
                "driver" to "eq.$driverName",
                "delivery_status" to "eq.En Route",
                "deleted" to "not.is.true",
                "order" to "created_at.asc",
                "limit" to "200"
            )
        )
        val loaded = Parse.orders(raw)
        val items: Map<String, List<OrderItem>> = if (loaded.isEmpty()) emptyMap() else {
            val ids = loaded.map { it.id }.filter { it.isNotEmpty() }
            val all = ArrayList<OrderItem>()
            // in.(...) lists are kept short to stay well below URL limits
            for (chunk in ids.chunked(40)) {
                val arr = sb.select(
                    "order_items",
                    mapOf(
                        "order_id" to "in.(" + chunk.joinToString(",") + ")",
                        "select" to "order_id,product_name,quantity,unit,price",
                        "order" to "product_name.asc"
                    )
                )
                all.addAll(Parse.items(arr))
            }
            all.groupBy { it.orderId }
        }

        // cash = Σ(price × qty) + delivery − discount, like the core's WhatsApp message to the driver
        val money = loadMoney(loaded.map { it.id })   // v1.11: split payments — only the cash part
        val withAmounts = loaded.map { o ->
            val lines = items[o.id]
            val o1 = if (lines.isNullOrEmpty()) o else o.copy(itemsSubtotal = Rules.itemsSubtotal(lines.map { it.price to it.quantity }))
            withMoney(o1, money)
        }
        // the usual order (priority → date → window → number), then the driver's own sequence on top of it (v1.4)
        val orders = Rules.applyRoute(
            Rules.sortForRoute(
                withAmounts,
                priority = { it.priority },
                schedDate = { it.schedDate },
                schedFrom = { it.schedFrom },
                orderNum = { it.orderNum }
            )
        ) { it.routeSeq }

        val doneRaw = selectOrders(
            mapOf(
                "driver" to "eq.$driverName",
                "delivery_status" to "eq.Delivered",
                "delivered_at" to "gte." + Rules.todayStartDubaiIso(),
                "deleted" to "not.is.true",
                "order" to "delivered_at.desc",
                "limit" to "200"
            )
        )
        val done = Parse.orders(doneRaw)
        val doneMoney = loadMoney(done.map { it.id })
        return Snapshot(orders, items, done.map { withMoney(it, doneMoney) }, routeAvailable = !routeMissing, trips = loadTrips(), pickupAvailable = !pickupMissing, geoAvailable = !geoMissing)
    }

    /** v1.11: what driver_order_money says about one order (add_split_payment.sql). */
    data class Money(val split: Boolean, val cash: Double?, val link: Boolean)

    /** v1.11 (18.12.2026): split payments — per order only the cash part and whether a link photo is needed; the link amount is
     *  never sent. Before add_split_payment.sql the function is missing (404 / its name in the error) → no split orders (everything
     *  as in v1.10). ANY other failure (timeout, 5xx, no network) is thrown: the snapshot is not refreshed and the screen keeps the
     *  previous, correct amounts — never a split order shown as plain COD with the full amount (review Fable 18.12, № 3). */
    private suspend fun loadMoney(ids: List<String>): Map<String, Money> {
        val clean = ids.filter { it.isNotEmpty() }
        if (clean.isEmpty()) return emptyMap()
        val out = HashMap<String, Money>()
        try {
            for (chunk in clean.chunked(100)) {
                val arr = sb.rpc("driver_order_money", JSONObject().put("p_order_ids", JSONArray(chunk))) as? JSONArray
                    ?: throw IllegalStateException("driver_order_money: unexpected answer")
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("order_id", "")
                    if (id.isEmpty()) continue
                    val cash = if (o.isNull("cash_due")) null else o.optDouble("cash_due").takeIf { !it.isNaN() }
                    out[id] = Money(o.optBoolean("split", false), cash, o.optBoolean("link_photo", false))
                }
            }
        } catch (e: SupabaseException) {
            // only "the function is not there yet" means "no split orders"; anything else must not show the full amount
            if (e.status == 404 || e.message?.contains("driver_order_money") == true) return emptyMap() else throw e
        }
        return out
    }

    private fun withMoney(o: Order, money: Map<String, Money>): Order {
        val m = money[o.id] ?: return o
        return if (m.split) o.copy(split = true, splitCash = m.cash, splitLink = m.link) else o
    }

    /** v1.5: without add_trips.sql the function is missing → no trips (asked again every 5 minutes). */
    @Volatile private var tripsMissingAt = 0L

    private suspend fun loadTrips(): List<Trip> {
        if (tripsMissingAt != 0L && System.currentTimeMillis() - tripsMissingAt < 5 * 60_000L) return emptyList()
        return try {
            val r = sb.rpc("driver_my_trips", JSONObject())
            tripsMissingAt = 0L
            val list = if (r is JSONArray) Parse.trips(r) else emptyList()
            Rules.sortTrips(list, { it.date }, { it.time }, { it.id })
        } catch (e: SupabaseException) {
            if (e.status == 404 || e.message?.contains("driver_my_trips") == true) { tripsMissingAt = System.currentTimeMillis(); emptyList() } else throw e
        }
    }

    suspend fun tripDone(tripId: Long): JSONObject? =
        sb.rpc("driver_trip_done", JSONObject().put("p_id", tripId).put("p_app_version", appVersion)) as? JSONObject

    suspend fun tripUndo(tripId: Long): JSONObject? =
        sb.rpc("driver_trip_undo", JSONObject().put("p_id", tripId).put("p_app_version", appVersion)) as? JSONObject

    // ---- Writes: only through the DB functions (see migration add_driver_app.sql) ----------------

    /**
     * Active WhatsApp templates written by the admin (table driver_messages, v13.88).
     * null = the table is not there yet (migration not run) or the call failed → the app keeps its built-in text.
     */
    suspend fun loadMessages(): List<center.mycrm.driver.core.MessageTemplate>? = try {
        val arr = sb.select(
            "driver_messages",
            mapOf("active" to "eq.true", "select" to "id,title,body,seller_name,sort_order", "order" to "sort_order.asc,title.asc", "limit" to "200")
        )
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val title = o.str("title") ?: return@mapNotNull null
            val body = o.str("body") ?: return@mapNotNull null
            center.mycrm.driver.core.MessageTemplate(
                id = o.optLong("id", 0L), title = title, body = body,
                sellerName = o.str("seller_name"), sortOrder = o.optInt("sort_order", 100)
            )
        }
    } catch (e: AuthRequiredException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /** Uploads the stamped photo into delivery-photos/<order>/<name>.jpg and returns the object name (prefix "pay-" for the payment screen). */
    suspend fun uploadPhoto(orderId: String, file: java.io.File, takenAtMs: Long, prefix: String = ""): String {
        val name = center.mycrm.driver.pod.Pod.objectName(orderId, takenAtMs, prefix)
        sb.uploadObject("delivery-photos", name, file)
        return name
    }

    private fun JSONObject.putFix(fix: center.mycrm.driver.pod.Fix?): JSONObject {
        if (fix != null) {
            put("p_lat", fix.lat); put("p_lng", fix.lng)
            fix.accuracyM?.let { put("p_accuracy", it.toDouble()) }
        }
        return this
    }

    /**
     * cash = what the driver took (Cash on delivery only; the database refuses less than due).
     * payPath / paySkip = the client's payment confirmation photo, or why there is none (Link on delivery only, v1.7).
     */
    suspend fun markDelivered(orderId: String, photoPath: String?, skipReason: String?, fix: center.mycrm.driver.pod.Fix?, cash: Double?,
                              payPath: String? = null, paySkip: String? = null): JSONObject? {
        val args = JSONObject().put("p_order_id", orderId).put("p_app_version", appVersion)
        if (photoPath != null) args.put("p_photo_path", photoPath)
        if (skipReason != null) args.put("p_skip_reason", skipReason)
        if (cash != null) args.put("p_cash_received", Rules.round2(cash))
        if (payPath != null) args.put("p_payment_photo_path", payPath)
        if (paySkip != null) args.put("p_payment_skip", paySkip)
        return sb.rpc("driver_mark_delivered", args.putFix(fix)) as? JSONObject
    }

    suspend fun markFailed(orderId: String, reason: String, photoPath: String?, fix: center.mycrm.driver.pod.Fix?): JSONObject? {
        val args = JSONObject().put("p_order_id", orderId).put("p_reason", reason).put("p_app_version", appVersion)
        if (photoPath != null) args.put("p_photo_path", photoPath)
        return sb.rpc("driver_mark_failed", args.putFix(fix)) as? JSONObject
    }

    /** The whole route in one call: the ids get 1..N in this order, the driver's other En Route orders lose their number. */
    suspend fun setRoute(orderIds: List<String>): JSONObject? {
        val arr = org.json.JSONArray()
        orderIds.forEach { arr.put(it) }
        return sb.rpc("driver_set_route", JSONObject().put("p_order_ids", arr).put("p_app_version", appVersion)) as? JSONObject
    }

    /** v1.6: the bag label's QR (order number digits) → the server decides: picked up / already / not yours / … */
    suspend fun scanOrder(code: String): JSONObject? =
        sb.rpc("driver_scan_order", JSONObject().put("p_code", code).put("p_app_version", appVersion)) as? JSONObject

    suspend fun undoDelivered(orderId: String): JSONObject? =
        sb.rpc("driver_undo_delivered", JSONObject().put("p_order_id", orderId).put("p_app_version", appVersion)) as? JSONObject

    /** LOGIN row in logs, like the core does — lets the admin see who runs which app version. Failures are ignored. */
    suspend fun logLogin(identity: DriverIdentity) {
        try {
            val details = JSONObject()
                .put("action", "driver_app_login")
                .put("app_version", appVersion)
                .put("driver", identity.driverName)
                .put("device", (Build.MANUFACTURER + " " + Build.MODEL).trim())
                .put("android", Build.VERSION.RELEASE ?: "")
            val row = JSONObject()
                .put("user_id", identity.userId)
                .put("user_email", identity.email)
                .put("role", "driver")
                .put("action", "LOGIN")
                .put("entity_type", "session")
                .put("details", details)
            sb.insert("logs", row)
        } catch (_: Exception) {
            // logging must never break the app
        }
    }
}
