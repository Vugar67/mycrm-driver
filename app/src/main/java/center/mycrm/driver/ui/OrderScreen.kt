@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package center.mycrm.driver.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import center.mycrm.driver.pod.Pod
import java.io.File
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import center.mycrm.driver.core.MessageTemplate
import center.mycrm.driver.core.Rules
import center.mycrm.driver.data.Order
import center.mycrm.driver.data.OrderItem

@Composable
fun OrderScreen(
    order: Order,
    items: List<OrderItem>,
    busy: Boolean,
    isEnRoute: Boolean,
    pod: PodState?,
    payPhoto: PayPhotoState?,
    messages: List<MessageTemplate>,
    driverName: String,
    cashChecking: Boolean,
    pickupAvailable: Boolean,
    onBack: () -> Unit,
    onCheckCash: () -> Unit,
    onPrefetchFix: () -> Unit,
    onPhotoTaken: (PodKind, File, String?) -> Unit,
    onPaymentPhotoTaken: (File) -> Unit,
    onSkipPayment: (String) -> Unit,
    onCancelPayment: () -> Unit,
    onConfirmPod: (Double?) -> Unit,
    onCancelPod: (Boolean) -> Unit,
    onDeliveredNoPhoto: (String, Double?) -> Unit,
    onFailed: (String) -> Unit
) {
    val context = LocalContext.current
    var askFail by rememberSaveable { mutableStateOf(false) }
    var waPick by rememberSaveable { mutableStateOf(false) }
    // v1.2: WhatsApp texts written by the admin (Directory → Driver messages); seller's own replace the general ones
    val waMessages = remember(messages, order.sellerName) { Rules.pickMessages(messages, order.sellerName) }
    val waVars = remember(order, driverName) {
        mapOf(
            "client" to (order.clientName ?: ""),
            "order" to order.orderNum,
            "driver" to driverName,
            "seller" to (order.sellerName?.takeIf { it.isNotBlank() } ?: "Pure Peptides"),
            "amount" to Rules.fmtAed(if (order.split) order.cashToCollect else order.amountDue),   // v1.11: split → only the cash part
            "window" to order.scheduleText,
            "address" to order.addressText
        )
    }
    var noPhotoAsk by rememberSaveable { mutableStateOf(false) }   // camera closed without a photo (Delivered)
    var skipAsk by rememberSaveable { mutableStateOf(false) }      // "Can't take photo" → reason
    var capturePath by rememberSaveable { mutableStateOf<String?>(null) }
    var captureKind by rememberSaveable { mutableStateOf(PodKind.DELIVERED.name) }
    var captureReason by rememberSaveable { mutableStateOf<String?>(null) }
    // v1.3: Cash on delivery — the amount taken is asked before the photo and sent with Delivered
    var cashAsk by rememberSaveable { mutableStateOf(false) }
    var cashTaken by rememberSaveable { mutableStateOf<Double?>(null) }
    val isCash = order.paymentMode == Rules.PaymentMode.CASH
    // v1.7: Link on delivery — photo 1 of 2 is the client's payment confirmation
    val isLink = order.needsPaymentPhoto   // v1.11: split orders — from the server
    var payNoPhotoAsk by rememberSaveable { mutableStateOf(false) }
    var paySkipAsk by rememberSaveable { mutableStateOf(false) }

    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val path = capturePath
        val kind = PodKind.valueOf(captureKind)
        if (ok && path != null && File(path).length() > 0) {
            if (kind == PodKind.PAYMENT) onPaymentPhotoTaken(File(path)) else onPhotoTaken(kind, File(path), captureReason)
        } else {
            path?.let { File(it).delete() }
            if (kind == PodKind.PAYMENT) {
                payNoPhotoAsk = true
            } else if (pod == null) {
                if (kind == PodKind.DELIVERED) noPhotoAsk = true else askFail = true
            }
        }
    }

    fun launchCamera(kind: PodKind, reason: String?) {
        val (file, uri) = Pod.newCaptureTarget(context)
        capturePath = file.path
        captureKind = kind.name
        captureReason = reason
        onPrefetchFix()
        try {
            camera.launch(uri)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, "No camera app on this phone", Toast.LENGTH_LONG).show()
            if (kind == PodKind.DELIVERED) noPhotoAsk = true
        } catch (e: SecurityException) {
            // v1.6: the app now declares CAMERA (QR scanner) — Android requires it to be granted before the camera intent
            Toast.makeText(context, "Allow the camera for MyCRM Driver (Settings → Apps → Permissions)", Toast.LENGTH_LONG).show()
            if (kind == PodKind.DELIVERED) noPhotoAsk = true
        }
    }

    var pendingKind by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingReason by rememberSaveable { mutableStateOf<String?>(null) }
    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
        // location granted or not — the photo is taken anyway (without it the stamp says "GPS: off");
        // the camera itself: launchCamera reports when CAMERA was refused
        val k = pendingKind
        pendingKind = null
        if (k != null) launchCamera(PodKind.valueOf(k), pendingReason)
    }

    fun startCapture(kind: PodKind, reason: String?) {
        // v1.6: CAMERA is declared for the QR scanner, so the camera intent needs it granted too (asked together with location)
        if (!Pod.hasLocationPermission(context) || !Pod.hasCameraPermission(context)) {
            pendingKind = kind.name
            pendingReason = reason
            locationPermission.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        } else {
            launchCamera(kind, reason)
        }
    }

    BackHandler(onBack = onBack)

    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            // Header
            Row(verticalAlignment = Alignment.CenterVertically) {
                PriorityDot(order.priority)
                Spacer(Modifier.width(8.dp))
                Text(order.orderNum, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                if (order.priority == 1) Chip("URGENT", Palette.Red, Color.White)
                else if (order.priority == 2) Chip("P2", Palette.Yellow, Color.Black)
            }
            Spacer(Modifier.height(8.dp))

            // Money first — the thing a driver must not get wrong
            MoneyCard(order)
            Spacer(Modifier.height(12.dp))

            // Customer
            SectionTitle("CUSTOMER")
            Text(order.clientName ?: "—", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            if (order.phoneText.isNotEmpty()) {
                Text(order.phoneText, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                FilledTonalButton(
                    onClick = { dial(context, order.clientNumber) },
                    enabled = order.phoneText.isNotEmpty(),
                    modifier = Modifier.weight(1f).height(52.dp)
                ) { Text("📞  Call", fontSize = 16.sp) }
                FilledTonalButton(
                    onClick = {
                        if (waMessages.size == 1) {
                            openLink(context, Rules.whatsappLink(order.clientNumber, Rules.fillMessage(waMessages[0].body, waVars)))
                        } else {
                            waPick = true
                        }
                    },
                    enabled = order.phoneText.isNotEmpty(),
                    modifier = Modifier.weight(1f).height(52.dp)
                ) { Text("💬  WhatsApp", fontSize = 16.sp) }
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(Modifier.height(12.dp))

            // Address
            SectionTitle("ADDRESS")
            InfoRow("Emirate", order.emirate?.uppercase() ?: "", FontWeight.Bold)
            InfoRow("District", order.apt ?: "", FontWeight.Bold)   // v1.7: the district (orders.apt); the city row is gone
            InfoRow("Villa / bldg", order.villa ?: "")
            if (order.scheduleText.isNotEmpty()) InfoRow("When", order.scheduleText, FontWeight.Bold)
            if (pickupAvailable && isEnRoute) {
                InfoRow("Bag", if (order.pickedUpAt != null) "📦 picked up " + Rules.fmtTimeDubai(order.pickedUpAt) else "not scanned yet", if (order.pickedUpAt != null) FontWeight.Bold else FontWeight.Normal)
            }
            Spacer(Modifier.height(8.dp))
            val nav = order.navigateLink
            val waze = order.wazeLink
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = { nav?.let { openLink(context, it) } },
                    enabled = nav != null,
                    modifier = Modifier.weight(1f).height(56.dp)
                ) { Text("🧭  Navigate", fontSize = 17.sp) }
                if (waze != null) {
                    OutlinedButton(
                        onClick = { openLink(context, waze) },
                        modifier = Modifier.weight(0.6f).height(56.dp)
                    ) { Text("Waze", fontSize = 16.sp) }
                }
            }
            if (order.locationUrl.isNullOrBlank()) {
                Text(
                    if (nav == null) "No location and no address on this order — call the customer."
                    else "No location pin on this order — Navigate searches by the address text.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Palette.Red,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            // Driver note
            if (!order.driverNote.isNullOrBlank()) {
                Spacer(Modifier.height(16.dp))
                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text("NOTE FOR DRIVER", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text(order.driverNote, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(Modifier.height(12.dp))

            // Items
            SectionTitle("ITEMS (${items.size})")
            if (items.isEmpty()) {
                Text("—", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items.forEach { line ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Text(line.productName, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    Text(Rules.pcs(line.quantity), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
                }
            }
            if (!order.sellerName.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Text("Seller: ${order.sellerName}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(24.dp))
        }

        // Action bar
        if (isEnRoute) {
            Surface(tonalElevation = 3.dp, shadowElevation = 6.dp) {
                Row(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = { askFail = true },
                        enabled = !busy,
                        modifier = Modifier.weight(1f).height(60.dp)
                    ) { Text("✕  Could not deliver", color = Palette.Red, fontSize = 15.sp) }
                    Button(
                        onClick = {
                            if (isCash) {
                                cashTaken = null
                                cashAsk = true
                                onCheckCash()
                            } else if (isLink) {
                                startCapture(PodKind.PAYMENT, null)
                            } else {
                                startCapture(PodKind.DELIVERED, null)
                            }
                        },
                        enabled = !busy && pod == null,
                        colors = ButtonDefaults.buttonColors(containerColor = Palette.Green, contentColor = Color.White),
                        modifier = Modifier.weight(1.2f).height(60.dp)
                    ) { Text(if (busy) "Saving…" else "📷  Delivered", fontSize = 18.sp, fontWeight = FontWeight.Bold) }
                }
            }
        }
    }

    if (cashAsk) {
        CashDialog(
            order = order,
            checking = cashChecking,
            onConfirm = { amount ->
                cashAsk = false
                cashTaken = amount
                // v1.11.1: a split order with a link part — after the cash comes the payment-confirmation photo (1 of 2), then the door
                if (isLink) startCapture(PodKind.PAYMENT, null) else startCapture(PodKind.DELIVERED, null)
            },
            onDismiss = { cashAsk = false }
        )
    }
    if (waPick) {
        AlertDialog(
            onDismissRequest = { waPick = false },
            title = { Text("WhatsApp to ${order.clientName ?: "customer"}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    waMessages.forEach { m ->
                        val text = Rules.fillMessage(m.body, waVars)
                        Surface(
                            onClick = { waPick = false; openLink(context, Rules.whatsappLink(order.clientNumber, text)) },
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Text(m.title, fontWeight = FontWeight.Bold)
                                Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { waPick = false; openLink(context, Rules.whatsappLink(order.clientNumber, null)) }) { Text("Open chat without text") }
            },
            dismissButton = { TextButton(onClick = { waPick = false }) { Text("Cancel") } }
        )
    }
    if (noPhotoAsk) {
        AlertDialog(
            onDismissRequest = { noPhotoAsk = false },
            title = { Text("No photo taken") },
            text = { Text("A photo of the package at the door (villa / flat number visible) is required to close ${order.orderNum}.") },
            confirmButton = {
                Button(onClick = { noPhotoAsk = false; startCapture(PodKind.DELIVERED, null) }) { Text("📷 Take photo") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { noPhotoAsk = false; skipAsk = true }) { Text("Can't take photo") }
                    TextButton(onClick = { noPhotoAsk = false }) { Text("Cancel") }
                }
            }
        )
    }
    if (skipAsk) {
        SkipPhotoDialog(
            order = order,
            busy = busy,
            cash = cashTaken,
            onConfirm = { reason -> skipAsk = false; onDeliveredNoPhoto(reason, cashTaken) },
            onDismiss = { skipAsk = false }
        )
    }
    if (askFail) {
        FailDialog(
            orderNum = order.orderNum,
            onConfirm = { reason -> askFail = false; onFailed(reason) },
            onConfirmWithPhoto = { reason -> askFail = false; startCapture(PodKind.FAILED, reason) },
            onDismiss = { askFail = false }
        )
    }
    if (pod != null && pod.orderId == order.id) {
        PodDialog(
            order = order,
            pod = pod,
            cash = cashTaken,
            payPhoto = if (isLink && payPhoto?.orderId == order.id) payPhoto else null,
            onConfirm = { onConfirmPod(cashTaken) },
            onRetake = {
                val k = pod.kind
                val r = pod.failReason
                onCancelPod(false)   // keep the payment photo, retake only the door photo
                startCapture(k, r)
            },
            onCancel = { onCancelPod(true) }
        )
    }
    // v1.7: payment confirmation — preview before the door photo
    val pay = payPhoto
    if (isLink && pay != null && pay.orderId == order.id && pay.file != null && pod == null && !paySkipAsk && !noPhotoAsk && !skipAsk) {
        PaymentPhotoDialog(
            order = order,
            pay = pay,
            onNext = { startCapture(PodKind.DELIVERED, null) },
            onRetake = { startCapture(PodKind.PAYMENT, null) },
            onCancel = onCancelPayment
        )
    }
    if (payNoPhotoAsk) {
        AlertDialog(
            onDismissRequest = { payNoPhotoAsk = false },
            title = { Text("No photo of the payment screen") },
            text = { Text("${order.orderNum} is paid by link at the door. Take a photo of the client's screen with the payment confirmation, then the package at the door.") },
            confirmButton = {
                Button(onClick = { payNoPhotoAsk = false; startCapture(PodKind.PAYMENT, null) }) { Text("📷 Take photo") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { payNoPhotoAsk = false; paySkipAsk = true }) { Text("Can't take photo") }
                    TextButton(onClick = { payNoPhotoAsk = false }) { Text("Cancel") }
                }
            }
        )
    }
    if (paySkipAsk) {
        PaySkipDialog(
            order = order,
            onConfirm = { reason -> paySkipAsk = false; onSkipPayment(reason); startCapture(PodKind.DELIVERED, null) },
            onDismiss = { paySkipAsk = false }
        )
    }
}

/** v1.7 — photo 1 of 2 on a Link on delivery order: the client's screen with the payment confirmation. */
@Composable
private fun PaymentPhotoDialog(order: Order, pay: PayPhotoState, onNext: () -> Unit, onRetake: () -> Unit, onCancel: () -> Unit) {
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth(0.94f)) {
            Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState())) {
                Text("Payment confirmation — ${order.orderNum}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("Photo 1 of 2", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(10.dp))
                val file = pay.file
                val bitmap = remember(file?.path, pay.stage) {
                    if (file != null && file.exists()) runCatching { BitmapFactory.decodeFile(file.path)?.asImageBitmap() }.getOrNull() else null
                }
                if (bitmap != null) {
                    Image(bitmap = bitmap, contentDescription = "Payment confirmation", contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).clip(RoundedCornerShape(10.dp)))
                } else {
                    Box(Modifier.fillMaxWidth().height(220.dp), contentAlignment = Alignment.Center) {
                        if (pay.stage == PodStage.ERROR) Text(pay.error ?: "No photo", color = Palette.Red)
                        else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                            Spacer(Modifier.height(8.dp))
                            Text("Preparing photo…", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text("Check that the amount and the word Paid / Successful are readable.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = onNext,
                    enabled = pay.ready && pay.stage != PodStage.ERROR,
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.Green, contentColor = Color.White),
                    modifier = Modifier.fillMaxWidth().height(56.dp)
                ) { Text("✓ Next — photo at the door", fontSize = 17.sp, fontWeight = FontWeight.Bold) }
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = onRetake) { Text("📷 Retake") }
                    TextButton(onClick = onCancel) { Text("Cancel") }
                }
            }
        }
    }
}

@Composable
private fun PaySkipDialog(order: Order, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var other by rememberSaveable { mutableStateOf("") }
    val isOther = selected == Pod.PAY_SKIP_REASONS.last()
    val reason = when {
        selected == null -> null
        isOther -> other.trim().takeIf { it.isNotEmpty() }
        else -> selected
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("No payment photo — why?") },
        text = {
            Column {
                Text("The admin sees the reason. Next comes the photo of the package at the door.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                Pod.PAY_SKIP_REASONS.forEach { r ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = selected == r, onClick = { selected = r }, role = Role.RadioButton).padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = selected == r, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Text(r, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                if (isOther) {
                    OutlinedTextField(value = other, onValueChange = { other = it.take(200) }, label = { Text("What happened?") }, modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            Button(onClick = { reason?.let(onConfirm) }, enabled = reason != null) { Text("Next — photo at the door") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun MoneyCard(order: Order) {
    val (title, amount, color, hint) = when (order.paymentMode) {
        Rules.PaymentMode.CASH -> if (order.split) Quad(   // v1.11: split payment — the driver sees only the cash part
            "CASH TO COLLECT", Rules.fmtAed(order.cashToCollect), Palette.Orange,
            "Split payment — collect this cash" + (if (order.splitLink) "\n🔗 + link payment: take a photo of the client's payment confirmation" else "") +
                (if (order.cashToCollect <= 0.0) " — amount is 0, check with the dispatcher" else "")
        ) else Quad(
            "CASH TO COLLECT", Rules.fmtAed(order.cashToCollect), Palette.Orange,
            "Payment: " + (order.paymentStatus ?: "") + (if (order.vatApplied) " · incl. 5% VAT" else "") +
                (if (order.cashToCollect <= 0.0) " — amount is 0, check with the dispatcher" else "")
        )
        Rules.PaymentMode.LINK -> if (order.split) Quad("PAYMENT LINK AT THE DOOR", "", MaterialTheme.colorScheme.secondary,
            "Split payment — no cash. Take a photo of the client's payment confirmation")
        else Quad("PAYMENT LINK AT THE DOOR", Rules.fmtAed(order.amountDue), MaterialTheme.colorScheme.secondary,
            "Payment: " + (order.paymentStatus ?: "") + (if (order.vatApplied) " · incl. 5% VAT" else "") + " — customer pays by link at the door")
        Rules.PaymentMode.NONE -> Quad("NOTHING TO COLLECT", "", Palette.Green, "Payment: " + (order.paymentStatus ?: ""))   // v1.7: no total — the driver does not need it
        Rules.PaymentMode.UNKNOWN -> Quad(
            if (order.paymentStatus.isNullOrBlank()) "PAYMENT NOT SET" else "CHECK PAYMENT",
            if (order.showLinkAmount) Rules.fmtAed(order.amountDue) else "",   // v1.11: split → no amount
            Palette.Red,
            (if (order.paymentStatus.isNullOrBlank()) "" else "Payment: \"" + order.paymentStatus + "\" — ") + "ask the dispatcher before you take money"
        )
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = color),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, color = Color.White, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            if (amount.isNotEmpty()) {
                Text(amount, color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Black)
            }
            if (hint.isNotEmpty()) {
                Text(hint, color = Color.White, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

private data class Quad(val a: String, val b: String, val c: Color, val d: String)

@Composable
private fun SkipPhotoDialog(order: Order, busy: Boolean, cash: Double?, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var other by rememberSaveable { mutableStateOf("") }
    val isOther = selected == Pod.SKIP_REASONS.last()
    val reason = when {
        selected == null -> null
        isOther -> other.trim().takeIf { it.isNotEmpty() }
        else -> selected
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delivered ${order.orderNum} without photo") },
        text = {
            Column {
                Text("Why is there no photo? The dispatcher sees the reason.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                Pod.SKIP_REASONS.forEach { r ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = selected == r, onClick = { selected = r }, role = Role.RadioButton).padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = selected == r, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Text(r, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                if (isOther) {
                    OutlinedTextField(value = other, onValueChange = { other = it.take(200) }, label = { Text("What happened?") }, modifier = Modifier.fillMaxWidth())
                }
                Spacer(Modifier.height(8.dp))
                MoneyLine(order, cash)
            }
        },
        confirmButton = {
            Button(
                onClick = { reason?.let(onConfirm) },
                enabled = reason != null && !busy,
                colors = ButtonDefaults.buttonColors(containerColor = Palette.Green, contentColor = Color.White)
            ) { Text("✓ Delivered") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** What the driver collected — one line, used in the confirm dialogs. cash = the amount entered in the cash step (v1.3). */
@Composable
private fun MoneyLine(order: Order, cash: Double? = null) {
    when (order.paymentMode) {
        Rules.PaymentMode.CASH -> {
            if (cash != null) {
                val over = Rules.round2(cash - order.cashToCollect)
                Text(
                    "Cash taken: " + Rules.fmtAed(cash) + (if (over > 0.004) "  (+" + Rules.fmtAed(over) + " over)" else ""),
                    fontWeight = FontWeight.Bold, color = Palette.Orange
                )
            } else {
                Text("Cash to collect: " + Rules.fmtAed(order.cashToCollect), fontWeight = FontWeight.Bold, color = Palette.Orange)
            }
        }
        Rules.PaymentMode.LINK -> Text(if (order.showLinkAmount) "Paid by link: " + Rules.fmtAed(order.amountDue) else "Paid by link", fontWeight = FontWeight.Bold)
        Rules.PaymentMode.UNKNOWN -> Text("Check payment with the dispatcher" + (if (order.showLinkAmount) " — amount " + Rules.fmtAed(order.amountDue) else ""), fontWeight = FontWeight.Bold, color = Palette.Red)
        Rules.PaymentMode.NONE -> Text("Nothing to collect", fontWeight = FontWeight.Bold)
    }
}

/** The photo with its stamp, then Confirm (upload + close) / Retake / Cancel. */
@Composable
private fun PodDialog(order: Order, pod: PodState, cash: Double?, payPhoto: PayPhotoState? = null, onConfirm: () -> Unit, onRetake: () -> Unit, onCancel: () -> Unit) {
    val uploading = pod.stage == PodStage.UPLOADING
    Dialog(
        onDismissRequest = { if (!uploading) onCancel() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)
    ) {
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth(0.94f)) {
            Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState())) {
                Text(
                    if (pod.kind == PodKind.DELIVERED) "Delivered ${order.orderNum}?" else "Could not deliver ${order.orderNum}",
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(10.dp))
                val file = pod.file
                val bitmap = remember(file?.path, pod.stage) {
                    if (file != null && file.exists()) runCatching { BitmapFactory.decodeFile(file.path)?.asImageBitmap() }.getOrNull() else null
                }
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = "Photo at the door",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).clip(RoundedCornerShape(10.dp))
                    )
                } else {
                    Box(Modifier.fillMaxWidth().height(220.dp), contentAlignment = Alignment.Center) {
                        if (pod.stage == PodStage.ERROR && file == null) {
                            Text(pod.error ?: "No photo", color = Palette.Red)
                        } else {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator()
                                Spacer(Modifier.height(8.dp))
                                Text("Preparing photo…", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                if (pod.fix == null && pod.stage != PodStage.PROCESSING) {
                    Text("GPS was not available — the photo is still accepted.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("Check that the villa / flat number or the door is visible.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                if (pod.kind == PodKind.DELIVERED) MoneyLine(order, cash) else Text("Reason: " + (pod.failReason ?: ""), fontWeight = FontWeight.Bold)
                if (pod.kind == PodKind.DELIVERED && payPhoto != null) {
                    Text(
                        if (payPhoto.skipReason != null) "💳 No payment photo: " + payPhoto.skipReason else "💳 Payment confirmation photo ✓",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (payPhoto.skipReason != null) Palette.Yellow else Palette.Green,
                        fontWeight = FontWeight.Bold
                    )
                }
                if (pod.stage == PodStage.ERROR && pod.error != null && file != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(pod.error, color = Palette.Red, style = MaterialTheme.typography.bodyMedium)
                }
                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = onConfirm,
                    enabled = file != null && (pod.stage == PodStage.READY || pod.stage == PodStage.ERROR),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (pod.kind == PodKind.DELIVERED) Palette.Green else Palette.Red,
                        contentColor = Color.White
                    ),
                    modifier = Modifier.fillMaxWidth().height(56.dp)
                ) {
                    when {
                        uploading -> {
                            CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp, color = Color.White)
                            Spacer(Modifier.width(10.dp))
                            Text("Sending photo…")
                        }
                        pod.stage == PodStage.ERROR && file != null -> Text("Try again", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                        pod.kind == PodKind.DELIVERED -> Text("✓ Confirm delivered", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                        else -> Text("Return to dispatcher", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = onRetake, enabled = !uploading) { Text("📷 Retake") }
                    TextButton(onClick = onCancel, enabled = !uploading) { Text("Cancel") }
                }
                if (pod.kind == PodKind.DELIVERED) {
                    Text("You can undo for 5 minutes.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/**
 * v1.3 — Cash on delivery: how much cash the driver took (after change).
 * "Exactly X" in one tap, or "Other amount" → typed. Less than due is refused (the dispatcher changes the order first);
 * a lot more must be confirmed once more; an absurd amount (typo) is refused — the same limits as the database.
 */
@Composable
private fun CashDialog(order: Order, checking: Boolean, onConfirm: (Double) -> Unit, onDismiss: () -> Unit) {
    val due = order.cashToCollect
    var other by rememberSaveable { mutableStateOf(false) }
    var text by rememberSaveable { mutableStateOf("") }
    var sure by rememberSaveable { mutableStateOf(false) }
    val typed = Rules.parseCash(text)
    val check = typed?.let { Rules.checkCash(it, due) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Cash from the client") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    listOfNotNull(order.orderNum, order.clientName).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                Text("DUE", style = MaterialTheme.typography.labelLarge, color = Palette.Orange, fontWeight = FontWeight.Bold)
                Text(Rules.fmtAed(due), fontSize = 30.sp, fontWeight = FontWeight.Black, color = Palette.Orange)
                if (order.vatApplied) Text("incl. 5% VAT — same as the invoice", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)   // v1.9
                if (checking) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Checking the amount…", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = { onConfirm(due) },
                    enabled = !checking,
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.Green, contentColor = Color.White),
                    modifier = Modifier.fillMaxWidth().height(56.dp)
                ) { Text("✓ Exactly " + Rules.fmtAed(due), fontSize = 17.sp, fontWeight = FontWeight.Bold) }
                Spacer(Modifier.height(8.dp))
                if (!other) {
                    OutlinedButton(
                        onClick = { other = true },
                        enabled = !checking,
                        modifier = Modifier.fillMaxWidth().height(52.dp)
                    ) { Text("Other amount", fontSize = 16.sp) }
                } else {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it.take(12); sure = false },
                        label = { Text("Cash you took, AED") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(6.dp))
                    if (text.isNotBlank() && typed == null) {
                        Text("Numbers only, for example 900 or 900.50", color = Palette.Red, style = MaterialTheme.typography.bodyMedium)
                    } else if (check != null) {
                        val overText = "+" + Rules.fmtAed(check.over) + " more than due. Hand over ALL the cash you took."
                        when (check.kind) {
                            Rules.CashKind.LESS ->
                                Text("Less than " + Rules.fmtAed(due) + " is not allowed. Call the dispatcher — he changes the order first.",
                                    color = Palette.Red, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                            Rules.CashKind.TOO_MUCH ->
                                Text("Too much for this order — check the number.", color = Palette.Red, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                            Rules.CashKind.EXACT ->
                                Text("Same as due.", style = MaterialTheme.typography.bodyMedium)
                            Rules.CashKind.OVER ->
                                Text(overText, color = Palette.Orange, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                            Rules.CashKind.BIG_OVER -> Column {
                                Text(overText, color = Palette.Orange, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                                Row(
                                    Modifier.fillMaxWidth().selectable(selected = sure, onClick = { sure = !sure }, role = Role.Checkbox).padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(checked = sure, onCheckedChange = null)
                                    Spacer(Modifier.width(6.dp))
                                    Text("Yes, the client gave me " + Rules.fmtAed(check.received), style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    val canSave = check != null && check.canSave && (check.kind != Rules.CashKind.BIG_OVER || sure)
                    Button(
                        onClick = { if (check != null && canSave) onConfirm(check.received) },
                        enabled = !checking && canSave,
                        modifier = Modifier.fillMaxWidth().height(52.dp)
                    ) { Text(if (check != null && check.canSave) "Save " + Rules.fmtAed(check.received) + " → photo" else "Save → photo", fontSize = 16.sp) }
                }
                Spacer(Modifier.height(10.dp))
                Text("Enter the cash you keep after giving change.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun FailDialog(orderNum: String, onConfirm: (String) -> Unit, onConfirmWithPhoto: (String) -> Unit, onDismiss: () -> Unit) {
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var other by rememberSaveable { mutableStateOf("") }
    val isOther = selected == Rules.FAIL_REASONS.last()
    val reason = remember(selected, other) {
        when {
            selected == null -> null
            isOther -> other.trim().takeIf { it.isNotEmpty() }
            else -> selected
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Could not deliver $orderNum") },
        text = {
            Column {
                Text(
                    "The order goes back to the dispatcher's queue. A photo (closed door, wrong address) helps — optional.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Rules.FAIL_REASONS.forEach { r ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = selected == r, onClick = { selected = r }, role = Role.RadioButton)
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = selected == r, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Text(r, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                if (isOther) {
                    OutlinedTextField(
                        value = other,
                        onValueChange = { other = it.take(200) },
                        label = { Text("What happened?") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                Button(
                    onClick = { reason?.let(onConfirmWithPhoto) },
                    enabled = reason != null,
                    colors = ButtonDefaults.buttonColors(containerColor = Palette.Red, contentColor = Color.White)
                ) { Text("📷 Photo + return") }
                TextButton(onClick = { reason?.let(onConfirm) }, enabled = reason != null) { Text("Return without photo") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
