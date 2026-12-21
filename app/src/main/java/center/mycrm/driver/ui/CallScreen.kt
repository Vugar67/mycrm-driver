package center.mycrm.driver.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import center.mycrm.driver.core.CallRules
import center.mycrm.driver.core.PickupCall
import center.mycrm.driver.core.ReplyOption

/**
 * v1.13: the pickup call. One screen, four moods:
 *  open (sent/seen)  → big "Come to the warehouse", the order numbers, the minute buttons, "Can't come" with reasons;
 *  accepted          → "You said: coming in 30 min · by 14:35" + one button "I can't come after all" (one change allowed);
 *  declined          → what he said, Close;
 *  cancelled/arrived → "Pickup cancelled — no need to come" (dispatcher) / closed, Close.
 * Texts in English — the drivers' language in the app.
 */
@Composable
fun PickupCallScreen(
    call: PickupCall?,
    options: List<ReplyOption>,
    busy: Boolean,
    ringing: Boolean,
    onEta: (Int) -> Unit,
    onCannot: (String) -> Unit,
    onStopRinging: () -> Unit,
    onClose: () -> Unit
) {
    var pickReason by rememberSaveable { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }

    confirm?.let { (text, act) ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Send this answer?") },
            text = { Text(text, style = MaterialTheme.typography.bodyLarge) },
            confirmButton = { Button(onClick = { confirm = null; act() }) { Text("Send") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Back") } }
        )
    }

    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        if (call == null) {
            Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text("No pickup call right now", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text("When the dispatcher sends you orders, this screen opens and the phone rings.", textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(24.dp))
                OutlinedButton(onClick = onClose) { Text("Close") }
            }
            return@Surface
        }
        val open = call.isOpen
        val headerColor = when {
            open -> Palette.Red
            call.isAccepted -> Palette.Green
            call.status == "cancelled" && CallRules.cancelKind(call.cancelledReason) == CallRules.CancelKind.DISPATCHER -> Palette.Red
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp)) {
            // ── header
            Box(Modifier.fillMaxWidth().background(headerColor.copy(alpha = 0.12f), RoundedCornerShape(16.dp)).padding(18.dp)) {
                Column {
                    Text(
                        when {
                            open -> "📦 Pickup call"
                            call.isAccepted -> "✓ You are coming"
                            call.isDeclined -> "✖ You can't come"
                            call.status == "arrived" -> "✓ Bags picked up"
                            else -> if (CallRules.cancelKind(call.cancelledReason) == CallRules.CancelKind.DISPATCHER) "✖ Pickup cancelled" else "Call closed"
                        },
                        style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = headerColor
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        when {
                            open -> "Come to the warehouse — ${CallRules.bagsText(call.orderNums.size)} ready for you."
                            call.status == "cancelled" && CallRules.cancelKind(call.cancelledReason) == CallRules.CancelKind.DISPATCHER -> "No need to come. The dispatcher cancelled this pickup."
                            else -> CallRules.answerLine(call)
                        },
                        style = MaterialTheme.typography.titleMedium
                    )
                    if (open && ringing) {
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(onClick = onStopRinging) { Text("🔕 Stop the sound") }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            SectionTitle(if (call.orderNums.size == 1) "ORDER" else "ORDERS · ${call.orderNums.size}")
            Text(call.orderNums.joinToString("   "), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (call.isAccepted) {
                Spacer(Modifier.height(4.dp))
                Text("If the dispatcher adds orders while you drive, they appear here and in My deliveries.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            Spacer(Modifier.height(24.dp))

            when {
                busy -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }

                open && !pickReason -> {
                    SectionTitle("I'M COMING IN")
                    Spacer(Modifier.height(8.dp))
                    MinuteGrid(CallRules.etaOptions(options)) { m -> onEta(m) }
                    Spacer(Modifier.height(24.dp))
                    OutlinedButton(
                        onClick = { pickReason = true },
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Palette.Red)
                    ) { Text("✖ I can't come", fontSize = 18.sp) }
                }

                open && pickReason -> {
                    SectionTitle("WHY CAN'T YOU COME?")
                    Spacer(Modifier.height(8.dp))
                    ReasonList(CallRules.cannotOptions(options)) { r -> confirm = "Can't come — $r" to { pickReason = false; onCannot(r) } }
                    Spacer(Modifier.height(16.dp))
                    TextButton(onClick = { pickReason = false }) { Text("‹ Back to the minutes") }
                }

                call.isAccepted && !pickReason -> {
                    Text("Changed your mind? You can tell the dispatcher once that you can't come after all.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = { pickReason = true },
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Palette.Red)
                    ) { Text("✖ I can't come after all", fontSize = 18.sp) }
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = onClose, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("OK") }
                }

                call.isAccepted && pickReason -> {
                    SectionTitle("WHY CAN'T YOU COME?")
                    Spacer(Modifier.height(8.dp))
                    ReasonList(CallRules.cannotOptions(options)) { r -> confirm = "Can't come after all — $r (you said ${call.etaMinutes ?: "?"} min)" to { pickReason = false; onCannot(r) } }
                    Spacer(Modifier.height(16.dp))
                    TextButton(onClick = { pickReason = false }) { Text("‹ Back") }
                }

                else -> Button(onClick = onClose, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("Close") }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun MinuteGrid(opts: List<ReplyOption>, onPick: (Int) -> Unit) {
    val rows = opts.chunked(3)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (row in rows) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                for (o in row) {
                    val minutes = o.minutes ?: continue
                    Button(
                        onClick = { onPick(minutes) },
                        modifier = Modifier.weight(1f).height(64.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Palette.Green, contentColor = Color.White)
                    ) { Text(o.label, fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center) }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun ReasonList(opts: List<ReplyOption>, onPick: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (o in opts) {
            OutlinedButton(onClick = { onPick(o.label) }, modifier = Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(14.dp)) {
                Text(o.label, fontSize = 17.sp)
            }
        }
    }
}

/** The thin bar on the home screen while a call is open or accepted — tap opens the call screen. */
@Composable
fun CallBanner(call: PickupCall, ringing: Boolean, onOpen: () -> Unit) {
    val (bg, text) = when {
        call.isOpen -> Palette.Red to (if (ringing) "📦 Pickup call — ringing · tap to answer" else "📦 Pickup call waiting for your answer · tap")
        call.isAccepted -> Palette.Green to ("📦 Pickup: you said ${call.etaMinutes ?: "?"} min · " + CallRules.etaByText(call.etaAt))
        else -> return
    }
    Surface(color = bg, modifier = Modifier.fillMaxWidth().tap(onOpen)) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Text("›", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp)
        }
    }
}
