@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package center.mycrm.driver

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import center.mycrm.driver.duty.Notifications
import center.mycrm.driver.ui.AppViewModel
import center.mycrm.driver.ui.CallBanner
import center.mycrm.driver.ui.DeliveriesTab
import center.mycrm.driver.ui.DutySetupScreen
import center.mycrm.driver.ui.PickupCallScreen
import center.mycrm.driver.ui.DoneTab
import center.mycrm.driver.ui.DriverTheme
import center.mycrm.driver.ui.LoginScreen
import center.mycrm.driver.ui.MapScreen
import center.mycrm.driver.ui.OrderScreen
import center.mycrm.driver.ui.RouteActions
import center.mycrm.driver.ui.ScanActions
import center.mycrm.driver.ui.Screen
import center.mycrm.driver.ui.SettingsTab
import center.mycrm.driver.ui.StatusLine
import center.mycrm.driver.ui.Tab
import center.mycrm.driver.ui.UiEvent
import center.mycrm.driver.ui.UpdateBanner
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {

    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                vm.onForeground()
            }

            override fun onStop(owner: LifecycleOwner) {
                vm.onBackground()
            }
        })

        handleLink(intent)
        // v1.13: launched by the call's full-screen intent with the phone locked → over the lock screen from the first frame
        if (intent?.getBooleanExtra(Notifications.EXTRA_OPEN_CALL, false) == true) overLock(true)
        handleCallIntent(intent)

        setContent {
            DriverTheme {
                App(vm, onOverLock = ::overLock)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLink(intent)
        handleCallIntent(intent)
    }

    /** v1.13: the pickup call notification (or its full-screen intent) → the call screen; the duty notification → the setup screen. */
    private fun handleCallIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(Notifications.EXTRA_OPEN_CALL, false) == true) {
            intent.removeExtra(Notifications.EXTRA_OPEN_CALL)
            vm.onOpenCallIntent()
        } else if (intent?.getBooleanExtra(Notifications.EXTRA_OPEN_SETUP, false) == true) {
            intent.removeExtra(Notifications.EXTRA_OPEN_SETUP)
            vm.openDutySetup()
        }
    }

    /** v1.13: while the call screen is showing, the activity may appear over the lock screen and wake the display. */
    private fun overLock(on: Boolean) {
        if (android.os.Build.VERSION.SDK_INT < 27) return
        try {
            setShowWhenLocked(on)
            setTurnScreenOn(on)
        } catch (_: Exception) { }
    }

    /** https://mycrm.center/driver/o/ORD-123456 or mycrmdriver://o/ORD-123456 → open that order. */
    private fun handleLink(intent: Intent?) {
        val data = intent?.data ?: return
        val segs = data.pathSegments ?: emptyList()
        val num: String? = if (data.scheme == "mycrmdriver") {
            segs.firstOrNull()
        } else {
            val i = segs.indexOf("o")
            if (i >= 0 && i + 1 < segs.size) segs[i + 1] else null
        }
        if (!num.isNullOrBlank() && num.uppercase().startsWith("ORD-")) vm.openOrderByNum(num)
    }
}

@Composable
fun App(vm: AppViewModel, onOverLock: (Boolean) -> Unit = {}) {
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    // v1.13: the call screen may show over the lock screen; nothing else may
    LaunchedEffect(state.screen == Screen.PickupCall) { onOverLock(state.screen == Screen.PickupCall) }

    // one clock for the Undo countdowns
    // v1.5: also while a trip done in the app can still be undone
    val tripUndoOpen = state.tripsDone.any { it.doneSource == "app" && center.mycrm.driver.core.Rules.tripUndoLeftMs(it.doneAt) > 0 }
    LaunchedEffect(state.undoDeadlines.isNotEmpty() || tripUndoOpen) {
        while (state.undoDeadlines.isNotEmpty() || state.tripsDone.any { it.doneSource == "app" && center.mycrm.driver.core.Rules.tripUndoLeftMs(it.doneAt) > 0 }) {
            nowMs = System.currentTimeMillis()
            delay(1000)
        }
        nowMs = System.currentTimeMillis()
    }

    LaunchedEffect(Unit) {
        vm.events.collect { e ->
            when (e) {
                is UiEvent.Toast -> snackbar.showSnackbar(e.text, withDismissAction = true, duration = SnackbarDuration.Long)
                is UiEvent.Undoable -> {
                    val r = snackbar.showSnackbar(
                        message = e.text,
                        actionLabel = "UNDO",
                        withDismissAction = true,
                        duration = SnackbarDuration.Long
                    )
                    if (r == SnackbarResult.ActionPerformed) vm.undoDelivered(e.orderId)
                }
                UiEvent.NeedInstallPermission -> {
                    val r = snackbar.showSnackbar(
                        message = "Allow MyCRM Driver to install updates, then tap Update again",
                        actionLabel = "SETTINGS",
                        duration = SnackbarDuration.Long
                    )
                    if (r == SnackbarResult.ActionPerformed) {
                        try {
                            vm.getApplication<android.app.Application>().startActivity(vm.updates.installPermissionIntent())
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }
    }

    when (val screen = state.screen) {
        Screen.Loading -> LoadingScreen(state.bootError, onRetry = vm::bootstrap)
        Screen.PickupCall -> {   // v1.13: the pickup call — no app bar, nothing to distract
            androidx.activity.compose.BackHandler { vm.closeCallScreen() }
            Scaffold(snackbarHost = { SnackbarHost(snackbar) }, containerColor = MaterialTheme.colorScheme.background) { padding ->
                Box(Modifier.padding(padding).fillMaxSize()) {
                    PickupCallScreen(
                        call = state.duty.call,
                        options = state.duty.options,
                        busy = state.callBusy,
                        ringing = state.duty.ringing,
                        onEta = { m -> vm.answerCall("eta", m, null) },
                        onCannot = { r -> vm.answerCall("cannot", null, r) },
                        onStopRinging = vm::stopRinging,
                        onClose = vm::closeCallScreen
                    )
                }
            }
        }
        Screen.DutySetup -> {   // v1.13
            androidx.activity.compose.BackHandler { vm.closeDutySetup() }
            Scaffold(
                snackbarHost = { SnackbarHost(snackbar) },
                topBar = {
                    TopAppBar(
                        title = { Text("On duty", fontWeight = FontWeight.Bold) },
                        navigationIcon = { TextButton(onClick = vm::closeDutySetup) { Text("‹ Back") } },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
                    )
                },
                containerColor = MaterialTheme.colorScheme.background
            ) { padding ->
                Column(Modifier.padding(padding).fillMaxSize()) {
                    DutySetupScreen(duty = state.duty, onSetOnDuty = vm::setOnDuty, onTestRing = vm::testRing, onStopRinging = vm::stopRinging, onBack = vm::closeDutySetup)
                }
            }
        }
        Screen.Login -> LoginScreen(
            busy = state.busy,
            error = state.loginError,
            appVersion = vm.appVersion,
            update = state.update,
            updateBusy = state.updateBusy,
            onSignIn = vm::signIn,
            onInstallUpdate = vm::installUpdate
        )
        Screen.Map -> {   // v1.10: the deliveries on a map
            Scaffold(
                snackbarHost = { SnackbarHost(snackbar) },
                topBar = {
                    TopAppBar(
                        title = { Text("Map · ${state.orders.size} stop" + (if (state.orders.size == 1) "" else "s"), fontWeight = FontWeight.Bold) },
                        navigationIcon = { TextButton(onClick = vm::closeMap) { Text("‹ Back") } },
                        actions = { TextButton(onClick = vm::refreshNow) { Text("↻") } },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
                    )
                },
                containerColor = MaterialTheme.colorScheme.background
            ) { padding ->
                Column(Modifier.padding(padding).fillMaxSize()) {
                    state.duty.call?.let { CallBanner(it, state.duty.ringing, onOpen = vm::openCallScreen) }   // v1.13
                    StatusLine(state.offline, state.lastUpdateMs)
                    Box(Modifier.weight(1f)) {
                        MapScreen(state = state, onBack = vm::closeMap, onOpen = { vm.openOrder(it.id, fromMap = true) })
                    }
                }
            }
        }
        Screen.Home, is Screen.OrderDetail -> {
            val order = state.selectedOrder
            val inDetail = screen is Screen.OrderDetail && order != null
            Scaffold(
                snackbarHost = { SnackbarHost(snackbar) },
                topBar = {
                    TopAppBar(
                        title = {
                            if (inDetail) {
                                Text(order!!.orderNum, fontWeight = FontWeight.Bold)
                            } else {
                                Column {
                                    Text(
                                        when (state.tab) {
                                            Tab.Deliveries -> "My deliveries (${state.orders.size})"
                                            Tab.Done -> "Done today (${state.doneToday.size})"
                                            Tab.Settings -> "Settings"
                                        },
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        state.identity?.driverName ?: "",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        },
                        navigationIcon = {
                            if (inDetail) TextButton(onClick = vm::closeOrder) { Text("‹ Back") }
                        },
                        actions = {
                            if (!inDetail && state.tab != Tab.Settings) {
                                TextButton(onClick = vm::refreshNow) { Text("↻") }
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
                    )
                },
                bottomBar = {
                    if (!inDetail) {
                        NavigationBar {
                            NavigationBarItem(
                                selected = state.tab == Tab.Deliveries,
                                onClick = { vm.selectTab(Tab.Deliveries) },
                                icon = { Text("🚚") },
                                label = { Text("Deliveries") }
                            )
                            NavigationBarItem(
                                selected = state.tab == Tab.Done,
                                onClick = { vm.selectTab(Tab.Done) },
                                icon = { Text("✓") },
                                label = { Text("Done today") }
                            )
                            NavigationBarItem(
                                selected = state.tab == Tab.Settings,
                                onClick = { vm.selectTab(Tab.Settings) },
                                icon = { Text("⚙") },
                                label = { Text("Settings") }
                            )
                        }
                    }
                },
                containerColor = MaterialTheme.colorScheme.background
            ) { padding ->
                Column(Modifier.padding(padding).fillMaxSize()) {
                    state.update?.let { if (!inDetail) UpdateBanner(it, state.updateBusy, vm::installUpdate) }
                    state.duty.call?.let { CallBanner(it, state.duty.ringing, onOpen = vm::openCallScreen) }   // v1.13
                    StatusLine(state.offline, state.lastUpdateMs)
                    Box(Modifier.weight(1f)) {
                        if (inDetail) {
                            OrderScreen(
                                order = order!!,
                                items = state.items[order.id] ?: emptyList(),
                                busy = state.busy,
                                isEnRoute = state.orders.any { it.id == order.id },
                                pod = state.pod,
                                payPhoto = state.payPhoto,
                                messages = state.messages,
                                driverName = state.identity?.driverName ?: "",
                                cashChecking = state.cashChecking,
                                pickupAvailable = state.pickupAvailable,
                                onBack = vm::closeOrder,
                                onCheckCash = vm::checkCash,
                                onPrefetchFix = vm::prefetchFix,
                                onPhotoTaken = { kind, file, reason -> vm.onPhotoTaken(order, kind, file, reason) },
                                onPaymentPhotoTaken = { file -> vm.onPaymentPhotoTaken(order, file) },
                                onSkipPayment = { reason -> vm.skipPaymentPhoto(order, reason) },
                                onCancelPayment = vm::cancelPaymentPhoto,
                                onConfirmPod = { cash -> vm.confirmPod(order, cash) },
                                onCancelPod = { all -> vm.cancelPod(all) },
                                onDeliveredNoPhoto = { reason, cash -> vm.markDeliveredNoPhoto(order, reason, cash) },
                                onFailed = { reason -> vm.markFailed(order, reason) }
                            )
                        } else {
                            when (state.tab) {
                                Tab.Deliveries -> DeliveriesTab(
                                    state,
                                    onOpen = { vm.openOrder(it.id) },
                                    onRefresh = vm::refreshNow,
                                    route = RouteActions(
                                        onStartSequence = vm::startSequence,
                                        onTapSequence = vm::tapSequence,
                                        onFinishSequence = vm::finishSequence,
                                        onCancel = vm::cancelRouteMode,
                                        onStartAdjust = vm::startAdjust,
                                        onFinishAdjust = vm::finishAdjust,
                                        onMove = vm::moveInRoute,
                                        onAdd = vm::addToRoute,
                                        onDismissWarnings = vm::dismissRouteWarnings
                                    ),
                                    onTripDone = vm::tripDone,
                                    scan = ScanActions(
                                        available = state.pickupAvailable,
                                        busy = state.scanBusy,
                                        message = state.scanMessage,
                                        onScanned = vm::onScanned,
                                        onDismiss = vm::dismissScanMessage
                                    ),
                                    onOpenMap = if (state.geoAvailable) vm::openMap else null,   // v1.10
                                    duty = if (state.duty.available) state.duty else null,          // v1.13
                                    onSetOnDuty = vm::setOnDuty,
                                    onDutySetup = vm::openDutySetup
                                )
                                Tab.Done -> DoneTab(state, onUndo = vm::undoDelivered, nowMs = nowMs, onTripUndo = vm::tripUndo)
                                Tab.Settings -> SettingsTab(
                                    state = state,
                                    appVersion = vm.appVersion,
                                    onCheckUpdate = vm::checkUpdate,
                                    onInstallUpdate = vm::installUpdate,
                                    onSignOut = vm::signOut,
                                    onSetOnDuty = vm::setOnDuty,
                                    onDutySetup = vm::openDutySetup
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LoadingScreen(error: String?, onRetry: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            if (error == null) {
                CircularProgressIndicator()
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
                    Text(error, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = onRetry) { Text("Retry") }
                }
            }
        }
    }
}
