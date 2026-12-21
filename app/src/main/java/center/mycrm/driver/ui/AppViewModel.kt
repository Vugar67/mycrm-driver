package center.mycrm.driver.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import center.mycrm.driver.core.CallRules
import center.mycrm.driver.core.Rules
import center.mycrm.driver.data.AuthRequiredException
import center.mycrm.driver.data.DriverIdentity
import center.mycrm.driver.data.NotADriverException
import center.mycrm.driver.data.Order
import center.mycrm.driver.data.OrderItem
import center.mycrm.driver.data.Repository
import center.mycrm.driver.data.SupabaseClient
import center.mycrm.driver.data.SupabaseException
import center.mycrm.driver.duty.CallMonitor
import center.mycrm.driver.duty.DutyPrefs
import center.mycrm.driver.duty.DutyService
import center.mycrm.driver.update.UpdateInfo
import center.mycrm.driver.update.UpdateManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

sealed class Screen {
    data object Loading : Screen()
    data object Login : Screen()
    data object Home : Screen()
    data class OrderDetail(val orderId: String) : Screen()
    /** v1.10: the map of the driver's deliveries (opened from My deliveries). */
    data object Map : Screen()
    /** v1.13: the pickup call — "come to the warehouse", answered with one tap */
    data object PickupCall : Screen()
    /** v1.13: one-time setup of On duty (notifications, battery, autostart, test ring) */
    data object DutySetup : Screen()
}

enum class Tab { Deliveries, Done, Settings }

data class FailRecord(val orderNum: String, val clientName: String?, val reason: String, val atMs: Long)

enum class PodKind { DELIVERED, FAILED, PAYMENT }   // PAYMENT (v1.7) = the client's payment screen, Link on delivery

/** v1.4: NONE = normal list · SEQUENCE = tap the orders in delivery order · ADJUST = ▲▼ / Add to route. */
enum class RouteMode { NONE, SEQUENCE, ADJUST }

/** v1.6: what the server said about a scanned bag — shown in a dialog (the picked-up case is only a toast). */
data class ScanMessage(val text: String, val ok: Boolean)

/**
 * v1.7 — Link on delivery: the client's payment confirmation, taken BEFORE the photo at the door.
 * Either a stamped file (stage PROCESSING → READY) or a skip reason; uploadedPath is kept between retries.
 */
data class PayPhotoState(
    val orderId: String,
    val stage: PodStage,
    val file: java.io.File? = null,
    val takenAtMs: Long = 0L,
    val skipReason: String? = null,
    val uploadedPath: String? = null,
    val error: String? = null
) {
    val ready: Boolean get() = skipReason != null || (file != null && stage != PodStage.PROCESSING)
}
enum class PodStage { PROCESSING, READY, UPLOADING, ERROR }

/** Photo at the door (v1.1): taken → stamped → confirmed → uploaded → order closed. */
data class PodState(
    val orderId: String,
    val orderNum: String,
    val kind: PodKind,
    val stage: PodStage,
    val failReason: String? = null,
    val file: java.io.File? = null,
    val takenAtMs: Long = 0L,
    val fix: center.mycrm.driver.pod.Fix? = null,
    val lines: List<String> = emptyList(),
    val uploadedPath: String? = null,
    val error: String? = null
)

data class UiState(
    val screen: Screen = Screen.Loading,
    val tab: Tab = Tab.Deliveries,
    val identity: DriverIdentity? = null,
    val orders: List<Order> = emptyList(),
    val items: Map<String, List<OrderItem>> = emptyMap(),
    val doneToday: List<Order> = emptyList(),
    val lastUpdateMs: Long? = null,
    val offline: Boolean = false,
    val loading: Boolean = false,
    val busy: Boolean = false,
    val loginError: String? = null,
    val bootError: String? = null,
    val update: UpdateInfo? = null,
    val updateBusy: Boolean = false,
    val updateChecked: Boolean = false,
    /** orderId → deadline (epoch ms) until which Undo is offered. */
    val undoDeadlines: Map<String, Long> = emptyMap(),
    /** Failed deliveries this session (the order leaves the driver's list, so we remember it locally). */
    val recentFails: List<FailRecord> = emptyList(),
    val pod: PodState? = null,
    /** v1.7: the payment confirmation photo (or its skip reason) of the order being closed — Link on delivery only. */
    val payPhoto: PayPhotoState? = null,
    /** WhatsApp templates from driver_messages (empty = built-in text). */
    val messages: List<center.mycrm.driver.core.MessageTemplate> = emptyList(),
    /** v1.3: the order is being re-read before the "Cash from the client" step (fresh amount). */
    val cashChecking: Boolean = false,
    /** v1.4: false until add_driver_route.sql is run (the select falls back without route_seq) → route UI hidden. */
    val routeAvailable: Boolean = true,
    val routeMode: RouteMode = RouteMode.NONE,
    /** Sequence mode: order ids in the order they were tapped. */
    val sequenceIds: List<String> = emptyList(),
    /** A route write is pending or in flight (debounced ▲▼). */
    val routeSaving: Boolean = false,
    /** Shown once after Done when the sequence looks odd (urgent not first, windows broken). */
    val routeWarnings: List<String>? = null,
    /** v1.6: false until add_driver_pickup.sql is run → no Scan button. */
    val pickupAvailable: Boolean = true,
    /** v1.10: false until add_order_geo.sql is run (the select falls back without geo_*) → no Map button. */
    val geoAvailable: Boolean = true,
    /** v1.10: the order screen was opened from the map → ‹ Back returns to the map. */
    val backToMap: Boolean = false,
    val scanBusy: Boolean = false,
    val scanMessage: ScanMessage? = null,
    /** v1.5: trips (staff pick-up / drop-off, tasks) — planned up to today and done today. */
    val trips: List<center.mycrm.driver.data.Trip> = emptyList(),
    /** v1.13: On duty + the pickup call, as CallMonitor sees them (shared with the service). */
    val duty: CallMonitor.DutySnapshot = CallMonitor.DutySnapshot(),
    val callBusy: Boolean = false,
    /** the screen the driver was on before the call screen opened on top of it */
    val callReturnTo: Screen = Screen.Home
) {
    val tripsPlanned: List<center.mycrm.driver.data.Trip> get() = trips.filter { !it.isDone }
    val tripsDone: List<center.mycrm.driver.data.Trip> get() = trips.filter { it.isDone }

    val selectedOrder: Order?
        get() = (screen as? Screen.OrderDetail)?.let { s -> orders.firstOrNull { it.id == s.orderId } ?: doneToday.firstOrNull { it.id == s.orderId } }

    /** v1.3: the amounts the driver entered (estimate for orders closed without one) — what he hands over. */
    val cashCollectedToday: Double get() = doneToday.sumOf { it.cashTaken }

    /** false when some Cash on delivery order of today was closed without an amount (the total is then partly an estimate). */
    val cashTodayExact: Boolean get() = doneToday.filter { it.paymentMode == Rules.PaymentMode.CASH }.all { it.cashReceived != null }

    /** v1.4: orders placed in the route, in route order (orders are already sorted by Rules.applyRoute). */
    val routedOrders: List<Order> get() = orders.filter { it.routeSeq != null }
    val hasRoute: Boolean get() = orders.any { it.routeSeq != null }
    /** The next stop: the first placed order. */
    val nextOrderId: String? get() = orders.firstOrNull()?.takeIf { it.routeSeq != null }?.id
    val urgentNotFirst: String? get() = Rules.urgentNotFirst(routedOrders, { it.priority }, { it.orderNum })
}

sealed class UiEvent {
    data class Toast(val text: String) : UiEvent()
    data class Undoable(val orderId: String, val text: String) : UiEvent()
    data object NeedInstallPermission : UiEvent()
}

class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val sb = SupabaseClient.get(app)   // v1.13: shared with the On duty service
    private val repo = Repository(sb)
    val updates = UpdateManager(app)

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<UiEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<UiEvent> = _events.asSharedFlow()

    private var pollJob: Job? = null
    private var foreground = false
    private var pendingOrderNum: String? = null

    val appVersion: String get() = repo.appVersion

    init {
        center.mycrm.driver.pod.Pod.cleanup(app)
        bootstrap()
        // v1.13: the call situation comes from CallMonitor (the service or our own poll writes it); a NEW_CALL / RING /
        // REOPENED / CANCELLED_AFTER_ACCEPT event opens the call screen on top of whatever the driver was doing
        CallMonitor.setService(app, CallMonitor.state.value.serviceRunning)
        // the switch is on but the service is not running (the system killed it, or the app was just updated) → bring it back
        if (DutyPrefs(app).onDuty && !CallMonitor.state.value.serviceRunning && sb.isSignedIn) DutyService.setOnDuty(app, true)
        viewModelScope.launch {
            var seenSeq = 0L
            CallMonitor.state.collect { d ->
                _state.update { it.copy(duty = d) }
                val ev = d.event
                if (ev != null && ev.seq > seenSeq) {
                    seenSeq = ev.seq
                    when (ev.kind) {
                        CallRules.Transition.NEW_CALL, CallRules.Transition.REOPENED, CallRules.Transition.RE_RING, CallRules.Transition.RING,
                        CallRules.Transition.CANCELLED_AFTER_ACCEPT -> if (_state.value.identity != null) openCallScreen()
                        CallRules.Transition.CANCELLED_QUIET, CallRules.Transition.CLOSED_QUIET ->
                            if (_state.value.screen == Screen.PickupCall) closeCallScreen()
                        else -> {}
                    }
                }
            }
        }
    }

    // ---- Session -----------------------------------------------------------------------------

    fun bootstrap() {
        viewModelScope.launch {
            _state.update { it.copy(screen = Screen.Loading, bootError = null) }
            if (!sb.isSignedIn) {
                _state.update { it.copy(screen = Screen.Login) }
                checkUpdate()
                return@launch
            }
            try {
                val id = repo.loadIdentity()
                _state.update { it.copy(identity = id, screen = Screen.Home, loading = true) }
                refresh()
                if (foreground) startPolling()
                showPendingCall()
            } catch (e: AuthRequiredException) {
                sb.signOut()
                _state.update { it.copy(screen = Screen.Login, loginError = "Session expired — please sign in again") }
            } catch (e: NotADriverException) {
                sb.signOut()
                _state.update { it.copy(screen = Screen.Login, loginError = e.message) }
            } catch (e: Exception) {
                _state.update { it.copy(screen = Screen.Loading, bootError = "No connection. Check the internet and retry.") }
            }
            checkUpdate()
        }
    }

    fun signIn(email: String, password: String) {
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, loginError = null) }
            try {
                sb.signIn(email, password)
                val id = repo.loadIdentity()
                repo.logLogin(id)
                _state.update { it.copy(identity = id, screen = Screen.Home, loading = true, busy = false) }
                refresh()
                if (foreground) startPolling()
                showPendingCall()
            } catch (e: NotADriverException) {
                sb.signOut()
                _state.update { it.copy(busy = false, loginError = e.message) }
            } catch (e: SupabaseException) {
                _state.update { it.copy(busy = false, loginError = e.message) }
            } catch (e: Exception) {
                _state.update { it.copy(busy = false, loginError = "No connection. Check the internet and try again.") }
            }
        }
    }

    fun signOut() {
        messagesAt = 0L
        pendingRoute = null
        routeJob?.cancel()
        stopPolling()
        // v1.13: a signed-out phone cannot be on duty
        DutyService.setOnDuty(getApplication<Application>(), false)
        CallMonitor.forgetAll(getApplication<Application>())
        sb.signOut()
        val keepUpdate = _state.value.update
        _state.value = UiState(screen = Screen.Login, update = keepUpdate, updateChecked = true)
    }

    // ---- Polling -----------------------------------------------------------------------------

    fun onForeground() {
        foreground = true
        startPolling()
    }

    fun onBackground() {
        foreground = false
        stopPolling()
    }

    private fun startPolling() {
        if (pollJob?.isActive == true) return
        if (_state.value.identity == null) return
        pollJob = viewModelScope.launch {
            while (isActive) {
                refresh()
                delay(POLL_MS)
            }
        }
    }

    private fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    fun refreshNow() {
        viewModelScope.launch { refresh() }
    }

    private var messagesAt = 0L

    /** Templates change rarely: reload at most every 5 minutes (and at sign-in). */
    private suspend fun refreshMessages(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - messagesAt < 5 * 60_000L) return
        messagesAt = now
        val list = repo.loadMessages() ?: return
        _state.update { it.copy(messages = list) }
    }

    private suspend fun refresh() {
        val id = _state.value.identity ?: return
        try { refreshMessages() } catch (_: Exception) { }
        // v1.13: the pickup call — while the app is open we look every 10 s ourselves, on duty or not (the service does 30 s in the background)
        try { CallMonitor.tick(getApplication<Application>(), "app") } catch (_: Exception) { }
        try {
            val snap = repo.loadSnapshot(id.driverName)
            _state.update {
                it.copy(
                    // a route write still pending → keep the driver's latest order on top of the fresh data
                    orders = pendingRoute?.let { ids -> withLocalRoute(snap.orders, ids) } ?: snap.orders,
                    items = snap.items,
                    doneToday = snap.doneToday,
                    routeAvailable = snap.routeAvailable,
                    pickupAvailable = snap.pickupAvailable,
                    geoAvailable = snap.geoAvailable,
                    trips = snap.trips,
                    lastUpdateMs = System.currentTimeMillis(),
                    offline = false,
                    loading = false
                )
            }
            resolvePendingOrder()
        } catch (e: AuthRequiredException) {
            stopPolling()
            sb.signOut()
            _state.update { UiState(screen = Screen.Login, loginError = "Session expired — please sign in again", update = it.update, updateChecked = true) }
        } catch (e: Exception) {
            _state.update { it.copy(offline = true, loading = false) }
        }
    }

    // ---- Navigation --------------------------------------------------------------------------

    fun selectTab(tab: Tab) {
        _state.update { it.copy(tab = tab) }
    }

    fun openOrder(orderId: String, fromMap: Boolean = false) {
        _state.update { it.copy(screen = Screen.OrderDetail(orderId), backToMap = fromMap) }
    }

    fun closeOrder() {
        _state.update {
            if (it.screen is Screen.OrderDetail) it.copy(screen = if (it.backToMap) Screen.Map else Screen.Home, backToMap = false) else it
        }
    }

    // v1.10: the map of the deliveries
    fun openMap() {
        _state.update { if (it.screen == Screen.Home) it.copy(screen = Screen.Map) else it }
    }

    fun closeMap() {
        _state.update { if (it.screen == Screen.Map) it.copy(screen = Screen.Home, tab = Tab.Deliveries) else it }
    }

    /** From an App Link https://mycrm.center/driver/o/ORD-123456. */
    fun openOrderByNum(orderNum: String) {
        pendingOrderNum = orderNum.trim().uppercase()
        resolvePendingOrder()
    }

    private fun resolvePendingOrder() {
        val num = pendingOrderNum ?: return
        val st = _state.value
        if (st.identity == null) return
        val o = st.orders.firstOrNull { it.orderNum.equals(num, ignoreCase = true) }
        if (o != null) {
            pendingOrderNum = null
            _state.update { it.copy(screen = Screen.OrderDetail(o.id), tab = Tab.Deliveries) }
        } else if (st.lastUpdateMs != null) {
            pendingOrderNum = null
            toast("$num is not in your list")
        }
    }

    // ---- Actions (all through DB functions) --------------------------------------------------

    // ---- Photo at the door ------------------------------------------------------------------

    private var fixJob: kotlinx.coroutines.Deferred<center.mycrm.driver.pod.Fix?>? = null
    private var fixJobAt = 0L

    /** Start a GPS fix as the camera opens, so it is ready when the photo comes back. */
    fun prefetchFix() {
        val now = System.currentTimeMillis()
        if (fixJob?.isActive == true || (fixJob != null && now - fixJobAt < 60_000)) return
        fixJobAt = now
        fixJob = viewModelScope.async { center.mycrm.driver.pod.Pod.currentFix(getApplication<Application>(), 10_000L) }
    }

    private suspend fun awaitFix(maxWaitMs: Long): center.mycrm.driver.pod.Fix? {
        val job = fixJob ?: return null
        return withTimeoutOrNull(maxWaitMs) { runCatching { job.await() }.getOrNull() }
    }

    fun onPhotoTaken(order: Order, kind: PodKind, captured: java.io.File, failReason: String?) {
        val driver = _state.value.identity?.driverName ?: ""
        val takenAt = System.currentTimeMillis()
        _state.update { it.copy(pod = PodState(order.id, order.orderNum, kind, PodStage.PROCESSING, failReason = failReason, takenAtMs = takenAt)) }
        viewModelScope.launch {
            try {
                val fix = awaitFix(10_000L)
                val lines = center.mycrm.driver.pod.Pod.stampLines(order.orderNum, driver, takenAt, fix)
                val out = center.mycrm.driver.pod.Pod.newProcessedFile(getApplication<Application>())
                val file = center.mycrm.driver.pod.Pod.process(captured, out, lines)
                _state.update { st ->
                    val cur = st.pod
                    if (cur == null || cur.orderId != order.id) st
                    else st.copy(pod = cur.copy(stage = PodStage.READY, file = file, fix = fix, lines = lines, error = null, uploadedPath = null))
                }
            } catch (e: Exception) {
                _state.update { st -> st.copy(pod = st.pod?.copy(stage = PodStage.ERROR, error = e.message ?: "Could not prepare the photo")) }
            }
        }
    }

    /** Cancel of the door photo. all = true also drops the payment photo (the driver starts the close again). */
    fun cancelPod(all: Boolean = true) {
        val p = _state.value.pod
        if (p != null && p.stage == PodStage.UPLOADING) return
        p?.file?.delete()
        if (all) _state.value.payPhoto?.file?.delete()
        _state.update { it.copy(pod = null, payPhoto = if (all) null else it.payPhoto) }
    }

    // ---- v1.7: the client's payment confirmation (Link on delivery) ---------------------------

    fun onPaymentPhotoTaken(order: Order, captured: java.io.File) {
        val driver = _state.value.identity?.driverName ?: ""
        val takenAt = System.currentTimeMillis()
        _state.value.payPhoto?.file?.delete()
        _state.update { it.copy(payPhoto = PayPhotoState(order.id, PodStage.PROCESSING, takenAtMs = takenAt)) }
        viewModelScope.launch {
            try {
                val fix = awaitFix(10_000L)
                val lines = center.mycrm.driver.pod.Pod.paymentStampLines(order.orderNum, driver, takenAt, fix)
                val out = center.mycrm.driver.pod.Pod.newProcessedFile(getApplication<Application>())
                val file = center.mycrm.driver.pod.Pod.process(captured, out, lines)
                _state.update { st ->
                    val cur = st.payPhoto
                    if (cur == null || cur.orderId != order.id) st else st.copy(payPhoto = cur.copy(stage = PodStage.READY, file = file, error = null, uploadedPath = null))
                }
            } catch (e: Exception) {
                _state.update { st -> st.copy(payPhoto = st.payPhoto?.copy(stage = PodStage.ERROR, error = e.message ?: "Could not prepare the photo")) }
            }
        }
    }

    /** No photo of the payment screen — only with a reason (logged, the admin sees it). */
    fun skipPaymentPhoto(order: Order, reason: String) {
        _state.value.payPhoto?.file?.delete()
        _state.update { it.copy(payPhoto = PayPhotoState(order.id, PodStage.READY, skipReason = reason)) }
    }

    fun cancelPaymentPhoto() {
        _state.value.payPhoto?.file?.delete()
        _state.update { it.copy(payPhoto = null) }
    }

    /** Link on delivery: the payment confirmation (photo or reason) must be there before the order can be closed. */
    private fun paymentMissing(order: Order): Boolean {
        if (!order.needsPaymentPhoto) return false   // v1.11
        val p = _state.value.payPhoto
        if (p == null || p.orderId != order.id || !p.ready) {
            toast("Take the photo of the client's payment confirmation first")
            return true
        }
        return false
    }

    /** Uploads the payment photo (3 tries) and returns its storage path; null when it was skipped. */
    private suspend fun uploadPaymentPhoto(order: Order): String? {
        val p = _state.value.payPhoto ?: return null
        if (p.orderId != order.id || p.file == null) return null
        p.uploadedPath?.let { return it }
        var last: Exception? = null
        for (attempt in 0 until 3) {
            try {
                val path = repo.uploadPhoto(order.id, p.file, p.takenAtMs, prefix = "pay-")
                _state.update { it.copy(payPhoto = it.payPhoto?.copy(uploadedPath = path)) }
                return path
            } catch (e: SupabaseException) {
                throw e
            } catch (e: AuthRequiredException) {
                throw e
            } catch (e: Exception) {
                last = e
                kotlinx.coroutines.delay(if (attempt == 0) 2_000L else 5_000L)
            }
        }
        throw last ?: IllegalStateException("upload failed")
    }

    private fun paymentArgs(order: Order): Pair<String?, String?> {
        if (!order.needsPaymentPhoto) return null to null   // v1.11
        val p = _state.value.payPhoto ?: return null to null
        return p.uploadedPath to (if (p.uploadedPath == null) p.skipReason else null)
    }

    private fun clearPaymentPhoto() {
        _state.value.payPhoto?.file?.delete()
        _state.update { it.copy(payPhoto = null) }
    }

    /** Re-read the orders before the cash step, so the driver sees the amount as it is now (the dispatcher may have changed it). */
    fun checkCash() {
        if (_state.value.cashChecking) return
        viewModelScope.launch {
            _state.update { it.copy(cashChecking = true) }
            try { refresh() } finally { _state.update { it.copy(cashChecking = false) } }
        }
    }

    private fun cashMissing(order: Order, cash: Double?): Boolean {
        if (order.paymentMode == Rules.PaymentMode.CASH && cash == null) {
            toast("Enter the cash you took first")
            return true
        }
        return false
    }

    /** Upload (3 tries, keeps the file between tries) → close the order with the photo (+ the cash taken, v1.3). */
    fun confirmPod(order: Order, cash: Double?) {
        val p = _state.value.pod ?: return
        if (p.orderId != order.id || p.file == null || p.stage == PodStage.UPLOADING || p.stage == PodStage.PROCESSING) return
        if (_state.value.busy) return
        if (p.kind == PodKind.DELIVERED && cashMissing(order, cash)) return
        if (p.kind == PodKind.DELIVERED && paymentMissing(order)) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, pod = it.pod?.copy(stage = PodStage.UPLOADING, error = null)) }
            try {
                if (p.kind == PodKind.DELIVERED) uploadPaymentPhoto(order)   // v1.7: the payment screen goes first (kept between tries)
                var path = p.uploadedPath
                if (path == null) {
                    var last: Exception? = null
                    for (attempt in 0 until 3) {
                        try {
                            path = repo.uploadPhoto(order.id, p.file, p.takenAtMs)
                            break
                        } catch (e: SupabaseException) {
                            throw e   // refused by the server (policy / size) — retrying will not help
                        } catch (e: AuthRequiredException) {
                            throw e
                        } catch (e: Exception) {
                            last = e
                            kotlinx.coroutines.delay(if (attempt == 0) 2_000L else 5_000L)
                        }
                    }
                    if (path == null) throw last ?: IllegalStateException("upload failed")
                    _state.update { it.copy(pod = it.pod?.copy(uploadedPath = path)) }
                }
                if (p.kind == PodKind.DELIVERED) {
                    val (payPath, paySkip) = paymentArgs(order)
                    repo.markDelivered(order.id, path, null, p.fix, if (order.paymentMode == Rules.PaymentMode.CASH) cash else null, payPath, paySkip)
                    clearPaymentPhoto()
                    afterDelivered(order, cash)
                } else {
                    val reason = p.failReason ?: "Other"
                    repo.markFailed(order.id, reason, path, p.fix)
                    afterFailed(order, reason)
                }
                p.file.delete()
                _state.update { it.copy(pod = null) }
            } catch (e: AuthRequiredException) {
                signOut()
                _state.update { it.copy(loginError = "Session expired — please sign in again") }
            } catch (e: SupabaseException) {
                // the server refused (order no longer yours / not En Route / photo refused) — nothing to retry
                _state.update { it.copy(pod = null) }
                p.file.delete()
                clearPaymentPhoto()
                toast(e.message ?: "Server refused the change")
                refresh()
            } catch (e: Exception) {
                _state.update { it.copy(pod = it.pod?.copy(stage = PodStage.ERROR, error = "No connection — the photos were NOT sent. Tap Try again (no need to retake).")) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    /** Delivered without a photo — only with a reason (logged, the dispatcher sees it). */
    fun markDeliveredNoPhoto(order: Order, reason: String, cash: Double?) {
        if (cashMissing(order, cash)) return
        if (paymentMissing(order)) return
        action {
            uploadPaymentPhoto(order)   // v1.7
            val (payPath, paySkip) = paymentArgs(order)
            repo.markDelivered(order.id, null, reason, awaitFix(3_000L), if (order.paymentMode == Rules.PaymentMode.CASH) cash else null, payPath, paySkip)
            clearPaymentPhoto()
            afterDelivered(order, cash)
        }
    }

    /** Could not deliver without a photo (the photo is optional here). */
    fun markFailed(order: Order, reason: String) = action {
        repo.markFailed(order.id, reason, null, null)
        afterFailed(order, reason)
    }

    private suspend fun afterDelivered(order: Order, cash: Double? = null) {
        val deadline = System.currentTimeMillis() + Rules.UNDO_WINDOW_MS
        _state.update {
            it.copy(
                screen = Screen.Home,
                undoDeadlines = it.undoDeadlines + (order.id to deadline),
                // optimistic: drop it from the list right away, the next refresh confirms
                orders = it.orders.filterNot { o -> o.id == order.id }
            )
        }
        val cashText = if (order.paymentMode == Rules.PaymentMode.CASH && cash != null) " · cash " + Rules.fmtAed(cash) else ""
        _events.tryEmit(UiEvent.Undoable(order.id, "${order.orderNum} delivered$cashText"))
        refresh()
    }

    private suspend fun afterFailed(order: Order, reason: String) {
        _state.update {
            it.copy(
                screen = Screen.Home,
                orders = it.orders.filterNot { o -> o.id == order.id },
                recentFails = listOf(FailRecord(order.orderNum, order.clientName, reason, System.currentTimeMillis())) + it.recentFails
            )
        }
        toast("${order.orderNum} returned to the dispatcher: $reason")
        refresh()
    }

    fun undoDelivered(orderId: String) = action {
        repo.undoDelivered(orderId)
        _state.update { it.copy(undoDeadlines = it.undoDeadlines - orderId, screen = Screen.Home, tab = Tab.Deliveries) }
        toast("Back to En Route")
        refresh()
    }

    // ---- Trips (v1.5) ------------------------------------------------------------------------------

    fun tripDone(trip: center.mycrm.driver.data.Trip) = action {
        repo.tripDone(trip.id)
        // optimistic: show it as done right away (Undo counts from now), the refresh brings the server's done_at
        _state.update { st -> st.copy(trips = st.trips.map { if (it.id == trip.id) it.copy(status = "done", doneAt = java.time.Instant.now().toString(), doneSource = "app") else it }) }
        toast("✓ ${trip.kindInfo.label.lowercase().replaceFirstChar { it.uppercase() }} done — Undo is on the Done tab for 5 minutes")
        refresh()
    }

    fun tripUndo(trip: center.mycrm.driver.data.Trip) = action {
        repo.tripUndo(trip.id)
        toast("Trip is back in My deliveries")
        _state.update { it.copy(tab = Tab.Deliveries) }
        refresh()
    }

    private fun action(block: suspend () -> Unit) {
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            try {
                block()
            } catch (e: AuthRequiredException) {
                signOut()
                _state.update { it.copy(loginError = "Session expired — please sign in again") }
            } catch (e: SupabaseException) {
                toast(e.message ?: "Server refused the change")
                refresh()
            } catch (e: Exception) {
                toast("No connection — the change was NOT saved. Try again.")
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    private fun toast(text: String) {
        _events.tryEmit(UiEvent.Toast(text))
    }

    // ---- The driver's own delivery sequence (v1.4) ------------------------------------------------

    /** The route as the driver last set it on this phone, until the server confirms it (null = nothing pending). */
    private var pendingRoute: List<String>? = null
    private var routeJob: Job? = null
    /** Writes go out one after another, so an older ▲▼ can never overtake a newer one on the server. */
    private val routeLock = kotlinx.coroutines.sync.Mutex()

    /** The list with [ids] as the route: 1..N for the ids, no number for the rest, the usual order underneath. */
    private fun withLocalRoute(list: List<Order>, ids: List<String>): List<Order> {
        val pos = ids.withIndex().associate { it.value to it.index + 1 }
        val base = Rules.sortForRoute(list.map { o -> o.copy(routeSeq = pos[o.id]) },
            priority = { it.priority }, schedDate = { it.schedDate }, schedFrom = { it.schedFrom }, orderNum = { it.orderNum })
        return Rules.applyRoute(base) { it.routeSeq }
    }

    private fun currentRouteIds(): List<String> = _state.value.routedOrders.map { it.id }

    fun startSequence() {
        if (!_state.value.routeAvailable) return
        _state.update { it.copy(routeMode = RouteMode.SEQUENCE, sequenceIds = emptyList(), routeWarnings = null) }
    }

    fun tapSequence(orderId: String) {
        _state.update { if (it.routeMode == RouteMode.SEQUENCE) it.copy(sequenceIds = Rules.toggleInSequence(it.sequenceIds, orderId)) else it }
    }

    /** Done in Sequence mode: the tapped orders become 1..N, the rest go to the end without a number. */
    fun finishSequence() {
        val st = _state.value
        if (st.routeMode != RouteMode.SEQUENCE) return
        val known = st.orders.map { it.id }.toSet()
        val ids = st.sequenceIds.filter { it in known }   // an order reassigned meanwhile is simply left out
        _state.update { it.copy(routeMode = RouteMode.NONE, sequenceIds = emptyList()) }
        writeRoute(ids, immediate = true, warn = true)
    }

    fun cancelRouteMode() {
        _state.update { it.copy(routeMode = RouteMode.NONE, sequenceIds = emptyList()) }
    }

    fun startAdjust() {
        if (!_state.value.routeAvailable) return
        _state.update { it.copy(routeMode = RouteMode.ADJUST, routeWarnings = null) }
    }

    /** Done in ▲▼ mode: send what is still pending right away and check the sequence once. */
    fun finishAdjust() {
        if (_state.value.routeMode != RouteMode.ADJUST) return
        _state.update { it.copy(routeMode = RouteMode.NONE) }
        val ids = pendingRoute
        if (ids != null) {
            writeRoute(ids, immediate = true, warn = true)
        } else {
            // nothing changed since the last save — no write, just the check
            val w = Rules.routeWarnings(_state.value.routedOrders, { it.priority }, { it.orderNum }, { it.schedDate }, { it.schedFrom }, { it.schedTo })
            _state.update { it.copy(routeWarnings = w.takeIf { l -> l.isNotEmpty() }) }
        }
    }

    fun moveInRoute(orderId: String, delta: Int) {
        val cur = pendingRoute ?: currentRouteIds()
        val ids = Rules.moveInRoute(cur, orderId, delta)
        if (ids != cur) writeRoute(ids, immediate = false, warn = false)
    }

    fun addToRoute(orderId: String) {
        val cur = pendingRoute ?: currentRouteIds()
        val ids = Rules.addToRoute(cur, orderId)
        if (ids != cur) writeRoute(ids, immediate = false, warn = false)
    }

    fun dismissRouteWarnings() {
        _state.update { it.copy(routeWarnings = null) }
    }

    /**
     * Shows the new order at once, then saves it: immediately (Done) or 1.5 s after the last ▲▼ tap.
     * The server's answer is final: a refused or failed write → the list goes back to what the server has.
     */
    private fun writeRoute(ids: List<String>, immediate: Boolean, warn: Boolean) {
        pendingRoute = ids
        _state.update { it.copy(orders = withLocalRoute(it.orders, ids), routeSaving = true) }
        routeJob?.cancel()
        routeJob = viewModelScope.launch {
            if (!immediate) delay(ROUTE_DEBOUNCE_MS)
            try {
                routeLock.withLock { repo.setRoute(ids) }
                if (pendingRoute == ids) pendingRoute = null
                if (warn) {
                    val routed = _state.value.routedOrders
                    val w = Rules.routeWarnings(routed, { it.priority }, { it.orderNum }, { it.schedDate }, { it.schedFrom }, { it.schedTo })
                    _state.update { it.copy(routeWarnings = w.takeIf { l -> l.isNotEmpty() }) }
                }
            } catch (e: AuthRequiredException) {
                pendingRoute = null
                signOut()
                _state.update { it.copy(loginError = "Session expired — please sign in again") }
                return@launch
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e   // a newer ▲▼ tap replaced this write — nothing to report
            } catch (e: SupabaseException) {
                pendingRoute = null
                toast(e.message ?: "Server refused the route")
            } catch (e: Exception) {
                pendingRoute = null
                toast("No connection — the route was NOT saved. Try again.")
            } finally {
                if (pendingRoute == null) _state.update { it.copy(routeSaving = false) }
            }
            refresh()
        }
    }

    // ---- Bag label scan (v1.6) ---------------------------------------------------------------

    /**
     * The scanner read [code]. The server decides: his En Route order → picked up (toast, list refreshed);
     * already picked up → the order opens (Delivered is there); anything else → a dialog, nothing written.
     */
    fun onScanned(code: String?) {
        val raw = code?.trim().orEmpty()
        if (raw.isEmpty()) return
        if (_state.value.scanBusy) return
        val digits = Rules.scanDigits(raw)
        if (digits == null) {
            _state.update { it.copy(scanMessage = ScanMessage(Rules.scanMessage("not_found", null, null, null, null, false) + " — this is not a MyCRM bag label", false)) }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(scanBusy = true) }
            try {
                val r = repo.scanOrder(digits)
                val result = r?.optString("result").orEmpty()
                val num = r?.optString("order_num")?.takeIf { it.isNotBlank() } ?: "ORD-$digits"
                val driver = r?.optString("driver")?.takeIf { it.isNotBlank() }
                val status = r?.optString("status")?.takeIf { it.isNotBlank() }
                val whenIso = r?.optString(if (result == "delivered") "delivered_at" else "picked_up_at")?.takeIf { it.isNotBlank() }
                val mine = r?.optBoolean("mine", true) ?: true
                val text = Rules.scanMessage(result, num, driver, status, whenIso?.let { Rules.fmtTimeDubai(it) }, mine)
                when (result) {
                    "picked_up" -> {
                        toast(text)
                        refresh()
                    }
                    "already_picked" -> {
                        val id = r?.optString("order_id")?.takeIf { it.isNotBlank() }
                        toast(text)
                        refresh()
                        if (id != null && _state.value.orders.any { it.id == id }) openOrder(id)
                    }
                    else -> _state.update { it.copy(scanMessage = ScanMessage(text, false)) }
                }
            } catch (e: AuthRequiredException) {
                signOut()
                _state.update { it.copy(loginError = "Session expired — please sign in again") }
            } catch (e: SupabaseException) {
                _state.update { it.copy(scanMessage = ScanMessage(e.message ?: "Server refused the scan", false)) }
            } catch (e: Exception) {
                _state.update { it.copy(scanMessage = ScanMessage("No connection — the scan was NOT saved. Try again.", false)) }
            } finally {
                _state.update { it.copy(scanBusy = false) }
            }
        }
    }

    fun dismissScanMessage() {
        _state.update { it.copy(scanMessage = null) }
    }

    // ---- Self-update -------------------------------------------------------------------------

    fun checkUpdate() {
        viewModelScope.launch {
            val u = updates.check()
            _state.update { it.copy(update = u, updateChecked = true) }
        }
    }

    fun installUpdate() {
        val info = _state.value.update ?: return
        if (_state.value.updateBusy) return
        if (!updates.canInstall()) {
            _events.tryEmit(UiEvent.NeedInstallPermission)
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(updateBusy = true) }
            try {
                val id = updates.startDownload(info)
                val err = updates.awaitAndInstall(id)
                if (err != null) toast(err)
            } catch (e: Exception) {
                toast("Update failed: ${e.message}")
            } finally {
                _state.update { it.copy(updateBusy = false) }
            }
        }
    }

    // ---- v1.13: On duty + the pickup call -----------------------------------------------------------

    /** The switch. The screen asks for the notification permission first (Android 13+); here we only start / stop. */
    fun setOnDuty(on: Boolean) {
        DutyService.setOnDuty(getApplication<Application>(), on)
        if (on && !DutyPrefs(getApplication<Application>()).setupSeen) {
            DutyPrefs(getApplication<Application>()).setupSeen = true
            openDutySetup()
        }
    }

    /** v1.13: the app was opened (or signed in) while a call is waiting / was cancelled after "coming" → show it at once. */
    private fun showPendingCall() {
        if (pendingOpenCall) { pendingOpenCall = false; openCallScreen(); return }
        val c = _state.value.duty.call ?: return
        if (c.isOpen || (c.status == "cancelled" && CallRules.cancelKind(c.cancelledReason) == CallRules.CancelKind.DISPATCHER)) openCallScreen()
    }

    /** MainActivity got the notification's intent (open_call) — before or after bootstrap. */
    fun onOpenCallIntent() {
        if (_state.value.identity != null) openCallScreen() else pendingOpenCall = true
    }
    private var pendingOpenCall = false

    fun openDutySetup() { _state.update { if (it.identity != null && it.screen != Screen.PickupCall) it.copy(screen = Screen.DutySetup) else it } }
    fun closeDutySetup() { _state.update { if (it.screen == Screen.DutySetup) it.copy(screen = Screen.Home, tab = Tab.Settings) else it } }

    fun testRing() {
        if (!CallMonitor.testRing(getApplication<Application>())) toast("Could not play the ringtone")
    }

    fun stopRinging() = CallMonitor.stopRinging(getApplication<Application>())

    /** Opens the call screen (from the notification, from an event, or from the banner) and tells the server "seen". */
    fun openCallScreen() {
        val cur = _state.value
        if (cur.identity == null) return
        if (cur.screen != Screen.PickupCall) {
            _state.update { it.copy(screen = Screen.PickupCall, callReturnTo = if (it.screen == Screen.Map || it.screen is Screen.OrderDetail) it.screen else Screen.Home) }
        }
        viewModelScope.launch { CallMonitor.opened(getApplication<Application>()) }
    }

    fun closeCallScreen() {
        CallMonitor.stopRinging(getApplication<Application>())
        CallMonitor.dismiss(getApplication<Application>())
        _state.update { if (it.screen == Screen.PickupCall) it.copy(screen = it.callReturnTo, callReturnTo = Screen.Home) else it }
    }

    /** "Coming in N min" / "Can't come: reason" — one tap; the server refuses a second answer except accepted → can't come once. */
    fun answerCall(reply: String, minutes: Int?, reason: String?) {
        if (_state.value.callBusy) return
        viewModelScope.launch {
            _state.update { it.copy(callBusy = true) }
            try {
                val c = CallMonitor.answer(getApplication<Application>(), reply, minutes, reason)
                if (c != null) toast(if (reply == "eta") "Sent: coming in $minutes min" else "Sent: can't come")
            } catch (e: AuthRequiredException) {
                signOut()
                _state.update { it.copy(loginError = "Session expired — please sign in again") }
            } catch (e: SupabaseException) {
                toast(e.message ?: "Server refused the answer")
                try { CallMonitor.tick(getApplication<Application>(), "answer-retry") } catch (_: Exception) { }
            } catch (e: Exception) {
                toast("No connection — the answer was NOT sent. Try again.")
            } finally {
                _state.update { it.copy(callBusy = false) }
            }
        }
    }

    companion object {
        const val POLL_MS = 10_000L
        const val ROUTE_DEBOUNCE_MS = 1_500L
    }
}
