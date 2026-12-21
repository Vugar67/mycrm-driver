@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package center.mycrm.driver.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import center.mycrm.driver.core.Rules
import center.mycrm.driver.data.Order
import center.mycrm.driver.data.Trip

// ---- Deliveries -------------------------------------------------------------------------------

/** Callbacks of the driver's own delivery sequence (v1.4). */
class RouteActions(
    val onStartSequence: () -> Unit,
    val onTapSequence: (String) -> Unit,
    val onFinishSequence: () -> Unit,
    val onCancel: () -> Unit,
    val onStartAdjust: () -> Unit,
    val onFinishAdjust: () -> Unit,
    val onMove: (String, Int) -> Unit,
    val onAdd: (String) -> Unit,
    val onDismissWarnings: () -> Unit
)

/** v1.6: the bag label scanner (QR = order number digits). */
class ScanActions(
    val available: Boolean,
    val busy: Boolean,
    val message: ScanMessage?,
    val onScanned: (String?) -> Unit,
    val onDismiss: () -> Unit
)

/** Opens the ZXing scanner (portrait allowed, QR only, beep); the library asks for the CAMERA permission itself. */
@Composable
fun rememberBagScanner(onResult: (String?) -> Unit): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ScanContract()) { result -> onResult(result.contents) }
    return {
        launcher.launch(
            ScanOptions()
                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt("Point the camera at the QR on the bag")
                .setBeepEnabled(true)
                .setOrientationLocked(false)
        )
    }
}

@Composable
private fun ScanButton(scan: ScanActions, launch: () -> Unit, modifier: Modifier = Modifier) {
    Button(
        onClick = launch,
        enabled = !scan.busy,
        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
        contentPadding = PaddingValues(horizontal = 14.dp),
        modifier = modifier
    ) { Text(if (scan.busy) "…" else "📷 Scan", fontWeight = FontWeight.Bold) }
}

@Composable
fun DeliveriesTab(
    state: UiState,
    onOpen: (Order) -> Unit,
    onRefresh: () -> Unit,
    route: RouteActions,
    onTripDone: (Trip) -> Unit = {},
    scan: ScanActions = ScanActions(false, false, null, {}, {}),
    onOpenMap: (() -> Unit)? = null,   // v1.10: null = the map is not available (add_order_geo.sql not run)
    duty: center.mycrm.driver.duty.CallMonitor.DutySnapshot? = null,   // v1.13: null = calls not in the database yet → no switch
    onSetOnDuty: (Boolean) -> Unit = {},
    onDutySetup: () -> Unit = {}
) {
    val trips = state.tripsPlanned
    val launchScan = rememberBagScanner(scan.onScanned)
    val scanMsg = scan.message
    if (scanMsg != null) {
        AlertDialog(
            onDismissRequest = scan.onDismiss,
            title = { Text(if (scanMsg.ok) "Scanned" else "Not this bag") },
            text = { Text(scanMsg.text, style = MaterialTheme.typography.bodyLarge) },
            confirmButton = { Button(onClick = { scan.onDismiss(); launchScan() }) { Text("📷 Scan next") } },
            dismissButton = { TextButton(onClick = scan.onDismiss) { Text("OK") } }
        )
    }
    if (state.loading && state.orders.isEmpty() && state.trips.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    if (state.orders.isEmpty() && trips.isEmpty()) {
        Column(Modifier.fillMaxSize()) {
        if (duty != null) DutyRow(duty, onSetOnDuty, onDutySetup)
        Column(
            Modifier.fillMaxSize().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text("No deliveries right now", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text(
                "When the dispatcher sends you an order it appears here within 10 seconds.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = onRefresh) { Text("Refresh") }
                if (scan.available) ScanButton(scan, launchScan)
            }
        }
        }
        return
    }
    val totalCash = state.orders.sumOf { it.cashToCollect }
    val context = LocalContext.current
    val mode = state.routeMode
    val routeOn = state.routeAvailable && state.orders.size >= 2
    // position 1..N among the placed orders (the server number may have gaps after deliveries)
    val position: Map<String, Int> = state.routedOrders.withIndex().associate { it.value.id to it.index + 1 }
    val nextId = state.nextOrderId
    val urgent = state.urgentNotFirst
    val pickupText: (Order) -> String? = { o ->
        if (!scan.available) null else if (o.pickedUpAt != null) "📦 picked up " + Rules.fmtTimeDubai(o.pickedUpAt) else "bag not scanned yet"
    }

    Column(Modifier.fillMaxSize()) {
        if (duty != null && mode == RouteMode.NONE) DutyRow(duty, onSetOnDuty, onDutySetup)   // v1.13
        // the bar stays while a mode is on, even if the list shrinks to one order — Done / Cancel must stay reachable
        if (mode != RouteMode.NONE) {
            when (mode) {
                RouteMode.SEQUENCE -> RouteBar(
                    text = if (state.sequenceIds.isEmpty()) "Tap the orders in the order you will deliver them"
                           else "${state.sequenceIds.size} of ${state.orders.size} numbered — tap again to remove",
                    primary = "Done" to route.onFinishSequence,
                    primaryEnabled = state.sequenceIds.isNotEmpty(),
                    secondary = "Cancel" to route.onCancel
                )
                RouteMode.ADJUST -> RouteBar(
                    text = if (state.routeSaving) "Saving…" else "▲ ▼ move one place · Add puts a new order last",
                    primary = "Done" to route.onFinishAdjust,
                    primaryEnabled = true,
                    secondary = null
                )
                RouteMode.NONE -> {}
            }
        }
        LazyColumn(
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            // v1.5: trips first (staff pick-up / drop-off, tasks) — not part of the numbered route; hidden while sequencing
            if (trips.isNotEmpty() && mode == RouteMode.NONE) {
                item { SectionTitle(if (trips.size == 1) "TRIP" else "TRIPS · ${trips.size}") }
                items(trips, key = { "t" + it.id }) { t -> TripCard(t, busy = state.busy, onDone = { onTripDone(t) }) }
                if (state.orders.isEmpty()) item {
                    Text("No orders to deliver right now.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(4.dp))
                }
            }
            if (state.orders.isNotEmpty()) item {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "${state.orders.size} to deliver · cash on route " + Rules.fmtAed(totalCash),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp).weight(1f)
                    )
                    if (onOpenMap != null && mode == RouteMode.NONE) {   // v1.10: all the stops on a map
                        OutlinedButton(onClick = onOpenMap, contentPadding = PaddingValues(horizontal = 12.dp)) { Text("🗺 Map") }
                        if (routeOn) Spacer(Modifier.width(6.dp))
                    }
                    if (routeOn && mode == RouteMode.NONE) {
                        OutlinedButton(onClick = route.onStartSequence, enabled = !state.routeSaving, contentPadding = PaddingValues(horizontal = 12.dp)) {
                            Text(if (state.hasRoute) "↻ Sequence" else "① Sequence")
                        }
                        if (state.hasRoute) {
                            Spacer(Modifier.width(6.dp))
                            OutlinedButton(onClick = route.onStartAdjust, enabled = !state.routeSaving, contentPadding = PaddingValues(horizontal = 12.dp)) { Text("▲▼") }
                        }
                    }
                }
            }
            // v1.6: scan the bag label at the warehouse — "picked up" per order; bags still to collect are marked
            if (scan.available && mode == RouteMode.NONE && state.orders.isNotEmpty()) item {
                val left = state.orders.count { it.pickedUpAt == null }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        if (left == 0) "📦 All bags picked up" else "📦 $left bag" + (if (left == 1) "" else "s") + " not scanned yet",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (left == 0) Palette.Green else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 4.dp).weight(1f)
                    )
                    ScanButton(scan, launchScan)
                }
            }
            if (urgent != null && mode != RouteMode.SEQUENCE) {
                item {
                    Text(
                        "⚠ URGENT $urgent is not first in your route",
                        color = Palette.Red, fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }
            }
            items(state.orders, key = { it.id }) { o ->
                val itemCount = state.items[o.id]?.size ?: 0
                when (mode) {
                    RouteMode.SEQUENCE -> {
                        val n = state.sequenceIds.indexOf(o.id).takeIf { it >= 0 }?.plus(1)
                        OrderCard(
                            o, itemCount = itemCount, pickup = pickupText(o), onClick = { route.onTapSequence(o.id) },
                            leading = { SeqBadge(n, big = true) },
                            highlight = n != null
                        )
                    }
                    RouteMode.ADJUST -> {
                        val n = position[o.id]
                        OrderCard(
                            o, itemCount = itemCount, pickup = pickupText(o), onClick = { onOpen(o) },
                            leading = { if (n != null) SeqBadge(n) else NewChip() },
                            trailing = {
                                if (n != null) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        ArrowButton("▲", enabled = n > 1) { route.onMove(o.id, -1) }
                                        Spacer(Modifier.height(6.dp))
                                        ArrowButton("▼", enabled = n < position.size) { route.onMove(o.id, 1) }
                                    }
                                } else {
                                    Button(onClick = { route.onAdd(o.id) }, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("+ Add") }
                                }
                            }
                        )
                    }
                    RouteMode.NONE -> {
                        val n = position[o.id]
                        val isNext = o.id == nextId
                        val leadingSlot: (@Composable () -> Unit)? = when {
                            n != null -> { { SeqBadge(n) } }
                            state.hasRoute -> { { NewChip() } }
                            else -> null
                        }
                        val footerSlot: (@Composable () -> Unit)? = if (!isNext) null else {
                            {
                                val nav = o.navigateLink
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                    Chip("NEXT", Palette.Green, Color.White)
                                    Spacer(Modifier.weight(1f))
                                    Button(
                                        onClick = { nav?.let { openLink(context, it) } },
                                        enabled = nav != null,
                                        colors = ButtonDefaults.buttonColors(containerColor = Palette.Green, contentColor = Color.White),
                                        contentPadding = PaddingValues(horizontal = 14.dp)
                                    ) { Text("🧭  Navigate") }
                                }
                            }
                        }
                        OrderCard(
                            o, itemCount = itemCount, pickup = pickupText(o), onClick = { onOpen(o) },
                            leading = leadingSlot,
                            highlight = isNext,
                            footer = footerSlot
                        )
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    val warnings = state.routeWarnings
    if (warnings != null) {
        AlertDialog(
            onDismissRequest = route.onDismissWarnings,
            title = { Text("Check the route") },
            text = {
                Column {
                    Text("The route is saved. A few things to look at:", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    warnings.forEach { w -> Text("• $w", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(vertical = 3.dp)) }
                }
            },
            confirmButton = { TextButton(onClick = route.onDismissWarnings) { Text("OK") } }
        )
    }
}

/** v1.5: a trip — kind, time, the stops with their people and a Navigate per stop, the note, one Done. */
@Composable
fun TripCard(trip: Trip, busy: Boolean, onDone: () -> Unit) {
    val context = LocalContext.current
    var confirm by remember { mutableStateOf(false) }
    val kind = trip.kindInfo
    val color = when (kind) {
        Rules.TripKind.PICKUP -> Color(0xFF3B82F6)
        Rules.TripKind.DROPOFF -> Color(0xFF8B5CF6)
        else -> Palette.Orange
    }
    val dayNote = Rules.tripDayNote(trip.date)
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        border = BorderStroke(2.dp, color),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Chip(kind.label, color, Color.White)
                Spacer(Modifier.width(8.dp))
                Text(trip.time?.take(5) ?: "", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                if (dayNote != null) Text(dayNote, color = Palette.Red, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                else Text(Rules.stopsText(trip.stops.size), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(8.dp))
            trip.stops.forEachIndexed { i, st ->
                val link = Rules.tripStopLink(st.mapUrl)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("${i + 1}. ${st.place}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        if (st.people.isNotBlank()) Text(st.people, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
                    }
                    if (link != null) {
                        OutlinedButton(onClick = { openLink(context, link) }, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("🧭 Navigate") }
                    }
                }
            }
            if (trip.note.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text("📝 ${trip.note}", style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = { confirm = true }, enabled = !busy,
                colors = ButtonDefaults.buttonColors(containerColor = Palette.Green, contentColor = Color.White),
                modifier = Modifier.fillMaxWidth().height(48.dp)
            ) { Text("✓ Done", fontWeight = FontWeight.Bold) }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("${kind.label.lowercase().replaceFirstChar { it.uppercase() }} done?") },
            text = { Text(trip.stops.joinToString("\n") { "• " + it.place + (if (it.people.isNotBlank()) " — " + it.people else "") }) },
            confirmButton = { TextButton(onClick = { confirm = false; onDone() }) { Text("Yes, done") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun RouteBar(text: String, primary: Pair<String, () -> Unit>, primaryEnabled: Boolean, secondary: Pair<String, () -> Unit>?) {
    Surface(color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.weight(1f)
            )
            if (secondary != null) {
                TextButton(onClick = secondary.second) { Text(secondary.first) }
                Spacer(Modifier.width(4.dp))
            }
            Button(
                onClick = primary.second, enabled = primaryEnabled,
                colors = ButtonDefaults.buttonColors(containerColor = Palette.Green, contentColor = Color.White)
            ) { Text(primary.first, fontWeight = FontWeight.Bold) }
        }
    }
}

/** The stop number: a green circle; in Sequence mode an empty ring until the card is tapped. */
@Composable
private fun SeqBadge(n: Int?, big: Boolean = false) {
    val size = if (big) 40.dp else 32.dp
    if (n == null) {
        Box(Modifier.size(size).border(2.dp, MaterialTheme.colorScheme.outline, CircleShape))
    } else {
        Box(Modifier.size(size).background(Palette.Green, CircleShape), contentAlignment = Alignment.Center) {
            Text(n.toString(), color = Color.White, fontWeight = FontWeight.Black, fontSize = if (big) 18.sp else 15.sp)
        }
    }
}

@Composable
private fun NewChip() {
    Chip("NEW", Palette.Yellow, Color.Black)
}

@Composable
private fun ArrowButton(glyph: String, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled, contentPadding = PaddingValues(0.dp), modifier = Modifier.size(48.dp)) {
        Text(glyph, fontSize = 18.sp)
    }
}

@Composable
fun OrderCard(
    order: Order,
    itemCount: Int,
    onClick: () -> Unit,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    highlight: Boolean = false,
    footer: (@Composable () -> Unit)? = null,
    /** v1.6: "📦 picked up 10:21" / "not scanned yet"; null = the pickup feature is off. */
    pickup: String? = null
) {
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        border = if (highlight) BorderStroke(2.dp, Palette.Green) else null,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PriorityDot(order.priority)
                Spacer(Modifier.width(8.dp))
                Text(order.orderNum, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                PaymentChip(order)
            }
            if (pickup != null) {
                Spacer(Modifier.height(4.dp))
                Text(pickup, style = MaterialTheme.typography.bodySmall, color = if (order.pickedUpAt != null) Palette.Green else MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                order.clientName ?: "—",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val place = Rules.placeLine(order.emirate, order.apt)   // v1.7: emirate · district (orders.apt), the city is gone
            if (place.isNotEmpty()) {
                Text(place, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            }
            val schedule = order.scheduleText
            val meta = listOfNotNull(
                schedule.takeIf { it.isNotEmpty() }?.let { "🕒 $it" },
                if (itemCount > 0) "📦 $itemCount line" + (if (itemCount == 1) "" else "s") else null
            ).joinToString("   ")
            if (meta.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(meta, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val note = order.driverNote?.lineSequence()?.firstOrNull { it.isNotBlank() }
            if (!note.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "📝 $note",
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (footer != null) {
                Spacer(Modifier.height(10.dp))
                footer()
            }
            }
            if (trailing != null) {
                Spacer(Modifier.width(10.dp))
                trailing()
            }
        }
    }
}

// ---- Done today -------------------------------------------------------------------------------

@Composable
fun DoneTab(state: UiState, onUndo: (String) -> Unit, nowMs: Long, onTripUndo: (Trip) -> Unit = {}) {
    LazyColumn(
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("Today", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    Text(
                        "${state.doneToday.size} delivered" + if (state.tripsDone.isNotEmpty()) " · ${state.tripsDone.size} trip" + (if (state.tripsDone.size == 1) "" else "s") else "",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Text(
                        (if (state.cashTodayExact) "Cash taken: " else "Cash taken ≈ ") + Rules.fmtAed(state.cashCollectedToday),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Text(
                        if (state.cashTodayExact) "The amounts you entered — hand over all of it."
                        else "Some orders were closed without an amount (≈ = the due amount). Hand over all the cash you took.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        }
        if (state.doneToday.isEmpty()) {
            item {
                Text(
                    "Nothing delivered yet today.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(8.dp)
                )
            }
        }
        items(state.doneToday, key = { "d" + it.id }) { o ->
            val deadline = state.undoDeadlines[o.id]
            val canUndo = deadline != null && deadline > nowMs
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("✓ ${o.orderNum}  ·  ${Rules.fmtTimeDubai(o.deliveredAt)}", fontWeight = FontWeight.Bold)
                        Text(
                            listOfNotNull(o.clientName, o.emirate?.uppercase()).joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (o.paymentMode == Rules.PaymentMode.CASH && o.cashTaken > 0) {
                            val over = if (o.cashReceived != null && o.cashDue != null) Rules.round2(o.cashReceived - o.cashDue) else 0.0
                            Text(
                                (if (o.cashReceived != null) "cash " else "cash ≈ ") + Rules.fmtAed(o.cashTaken) +
                                    (if (over > 0.004) "  (+" + Rules.fmtAed(over) + ")" else ""),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                    if (canUndo) {
                        val left = ((deadline!! - nowMs) / 1000).coerceAtLeast(0)
                        OutlinedButton(onClick = { onUndo(o.id) }, enabled = !state.busy) {
                            Text("↩ Undo " + String.format("%d:%02d", left / 60, left % 60))
                        }
                    }
                }
            }
        }
        if (state.tripsDone.isNotEmpty()) {
            item {
                Spacer(Modifier.height(8.dp))
                SectionTitle("TRIPS DONE TODAY · ${state.tripsDone.size}")
            }
            items(state.tripsDone, key = { "td" + it.id }) { t ->
                val left = Rules.tripUndoLeftMs(t.doneAt, java.time.Instant.ofEpochMilli(nowMs))
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("✓ ${t.kindInfo.label}  ·  ${Rules.fmtTimeDubai(t.doneAt)}", fontWeight = FontWeight.Bold)
                            Text(t.stops.joinToString(" → ") { it.place }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (t.doneSource != null && t.doneSource != "app") Text("closed by the dispatcher", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (t.doneSource == "app" && left > 0) {
                            val sec = left / 1000
                            OutlinedButton(onClick = { onTripUndo(t) }, enabled = !state.busy) {
                                Text("↩ Undo " + String.format("%d:%02d", sec / 60, sec % 60))
                            }
                        }
                    }
                }
            }
        }
        if (state.recentFails.isNotEmpty()) {
            item {
                Spacer(Modifier.height(8.dp))
                SectionTitle("RETURNED TO DISPATCHER (THIS SESSION)")
            }
            items(state.recentFails, key = { "f" + it.orderNum + it.atMs }) { f ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(
                            "↩ ${f.orderNum}  ·  " + Rules.fmtTimeDubai(java.time.Instant.ofEpochMilli(f.atMs).toString()),
                            fontWeight = FontWeight.Bold
                        )
                        Text(listOfNotNull(f.clientName, f.reason).joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

// ---- Settings ---------------------------------------------------------------------------------

@Composable
fun SettingsTab(
    state: UiState,
    appVersion: String,
    onCheckUpdate: () -> Unit,
    onInstallUpdate: () -> Unit,
    onSignOut: () -> Unit,
    onSetOnDuty: (Boolean) -> Unit = {},
    onDutySetup: () -> Unit = {}
) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        val id = state.identity
        SectionTitle("SIGNED IN AS")
        Text(id?.driverName ?: "—", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(id?.email ?: "", color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!id?.driverPhone.isNullOrBlank()) {
            Text(Rules.formatPhone(id?.driverPhone), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        if (state.duty.available) {   // v1.13: On duty — the pickup call
            Spacer(Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(Modifier.height(16.dp))
            SectionTitle("ON DUTY — PICKUP CALLS")
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text(if (state.duty.onDuty) "On duty — the phone rings when the dispatcher calls you" else "Off duty — no pickup calls",
                        style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                    val d = state.duty
                    val line = buildList {
                        if (d.onDuty) add(if (d.serviceRunning) "service running" else "service not running")
                        d.lastPollMs?.let { add("last check " + java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss").format(java.time.Instant.ofEpochMilli(it).atZone(Rules.DUBAI))) }
                        d.lastError?.let { add("⚠ $it") }
                    }.joinToString(" · ")
                    if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = state.duty.onDuty, onCheckedChange = onSetOnDuty)
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onDutySetup, modifier = Modifier.fillMaxWidth()) { Text("On duty setup (battery, autostart, test ring)") }
        }

        Spacer(Modifier.height(24.dp))
        HorizontalDivider()
        Spacer(Modifier.height(16.dp))

        SectionTitle("APP")
        Text(appVersion, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        when {
            state.update != null -> {
                Text("Version ${state.update.version} is available.", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Button(onClick = onInstallUpdate, enabled = !state.updateBusy, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                    Text(if (state.updateBusy) "Downloading…" else "Update now")
                }
            }
            state.updateChecked -> Text("Up to date", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onCheckUpdate, modifier = Modifier.fillMaxWidth()) { Text("Check for updates") }

        Spacer(Modifier.height(24.dp))
        HorizontalDivider()
        Spacer(Modifier.height(16.dp))
        state.lastUpdateMs?.let {
            Text(
                "List refreshed " + Rules.fmtTimeDubai(java.time.Instant.ofEpochMilli(it).toString()) + " · every 10 s while the app is open",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(32.dp))
        OutlinedButton(onClick = onSignOut, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Text("Log out", color = MaterialTheme.colorScheme.error, fontSize = 16.sp)
        }
        Spacer(Modifier.height(16.dp))
    }
}

/** v1.13: the On duty switch on top of My deliveries — one line, always visible. */
@Composable
fun DutyRow(duty: center.mycrm.driver.duty.CallMonitor.DutySnapshot, onSetOnDuty: (Boolean) -> Unit, onDutySetup: () -> Unit) {
    val ctx = LocalContext.current
    // Android 13+: ask for notifications first, switch on when the system answers (granted or not — the sound works either way,
    // only the notification / the self-opening screen need it); the setup screen shows the red line if it was refused
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onSetOnDuty(true) }
    Surface(color = if (duty.onDuty) Palette.Green.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).tap(onDutySetup)) {
                Text(
                    if (duty.onDuty) "🔔 On duty — pickup calls ring" else "🔕 Off duty — tap the switch at the start of your shift",
                    fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium,
                    color = if (duty.onDuty) Palette.Green else MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (duty.onDuty && duty.lastError != null) Text("⚠ " + duty.lastError, style = MaterialTheme.typography.bodySmall, color = Palette.Red)
                else if (duty.onDuty && !duty.serviceRunning) Text("service not running — switch off and on, then check the setup", style = MaterialTheme.typography.bodySmall, color = Palette.Red)
            }
            Switch(checked = duty.onDuty, onCheckedChange = { on ->
                if (on && android.os.Build.VERSION.SDK_INT >= 33 && !center.mycrm.driver.duty.Notifications.allowed(ctx)) askNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                else onSetOnDuty(on)
            })
        }
    }
}

/** Small helper so a whole row is tappable without ripple boilerplate at call sites. */
fun Modifier.tap(onClick: () -> Unit): Modifier = this.clickable(onClick = onClick)
