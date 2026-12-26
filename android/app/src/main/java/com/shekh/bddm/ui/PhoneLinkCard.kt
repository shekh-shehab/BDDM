package com.shekh.bddm.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shekh.bddm.BDDMApp
import com.shekh.bddm.data.PairResult
import com.shekh.bddm.data.PairingQr
import com.shekh.bddm.data.PairingState
import com.shekh.bddm.data.OutLink
import com.shekh.bddm.data.RelayStatus
import com.shekh.bddm.data.SendState
import com.shekh.bddm.data.SendToPc
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** Item 62: "Phone link" card in Settings: scan the PC's QR code, see "Paired with PC", unpair. */
@Composable
fun PhoneLinkCard() {
    val app = BDDMApp.instance
    val pairing = app.phonePairing
    val scope = rememberCoroutineScope()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val sender = app.phoneSender
    val handshake = sender.handshake
    var sent by remember { mutableStateOf(sender.outbox.list()) }
    var pc by remember { mutableStateOf<RelayStatus.Side?>(null) }
    var pcChecked by remember { mutableStateOf(false) }
    var state by remember { mutableStateOf<PairingState?>(if (pairing.isPaired()) pairing.state() else null) }
    var scanning by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var askUnpair by remember { mutableStateOf(false) }

    suspend fun waitForPc(tries: Int) {
        busy = true
        var result = PairResult.WAITING_FOR_PC
        for (i in 0 until tries) {
            result = withContext(Dispatchers.IO) { handshake.checkAck() }
            if (result == PairResult.CONFIRMED) break
            delay(2000)
        }
        state = pairing.state()
        message = when (result) {
            PairResult.CONFIRMED -> null
            PairResult.WAITING_FOR_PC -> "Your PC has not answered yet. Make sure BDDM is open on the PC, then tap Check again."
            PairResult.OFFLINE -> "Cannot reach the BDDM relay. Check your internet connection, then tap Check again."
        }
        busy = false
    }

    // Opening Settings while an earlier pairing is still unconfirmed: look once.
    LaunchedEffect(Unit) {
        if (state != null && state?.confirmed == false) waitForPc(1)
    }
    // Item 64: PC presence and delivery receipts, refreshed while this card is on screen.
    LaunchedEffect(state?.relay) {
        while (state != null) {
            withContext(Dispatchers.IO) {
                sender.flush()
                sender.checkReceipts()
            }
            pc = withContext(Dispatchers.IO) { sender.pcStatus() }
            pcChecked = true
            sent = sender.outbox.list()
            state = pairing.state()
            delay(20_000)
        }
    }

    fun onScanned(text: String) {
        scanning = false
        val info = PairingQr.parse(text)
        if (info == null) {
            message = "That is not a BDDM pairing code. On your PC, open BDDM, go to Settings, then Phone link, then Pair a phone."
            return
        }
        scope.launch {
            busy = true
            message = null
            if (pairing.isPaired()) withContext(Dispatchers.IO) { handshake.unpair() }
            sender.outbox.clear()
            pairing.save(info)
            SendToPc.syncShareTarget(ctx)
            state = pairing.state()
            val helloOk = withContext(Dispatchers.IO) { handshake.sendHello() }
            if (!helloOk) {
                message = "Paired, but the PC could not be reached yet. Check your internet connection, then tap Check again."
                busy = false
            } else {
                waitForPc(15)
            }
        }
    }

    if (scanning) QrScannerDialog(onText = { onScanned(it) }, onClose = { scanning = false })
    if (askUnpair) {
        AlertDialog(
            onDismissRequest = { askUnpair = false },
            title = { Text("Unpair from ${state?.pcName ?: "PC"}?") },
            text = { Text("This phone will no longer be able to send links to that PC. You can pair again any time with a new QR code.") },
            confirmButton = {
                TextButton(onClick = {
                    askUnpair = false
                    scope.launch {
                        busy = true
                        val wiped = withContext(Dispatchers.IO) { handshake.unpair() }
                        sender.outbox.clear()
                        SendToPc.syncShareTarget(ctx)
                        sent = emptyList()
                        state = null
                        message = if (wiped) "Unpaired." else "Unpaired on this phone. The PC could not be reached, so it may still show this phone until you unpair there too."
                        busy = false
                    }
                }) { Text("Unpair") }
            },
            dismissButton = { TextButton(onClick = { askUnpair = false }) { Text("Cancel") } },
        )
    }

    Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = BDDMTheme.colors.surface), border = BorderStroke(1.dp, BDDMTheme.colors.border), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text("Phone link", fontWeight = FontWeight.SemiBold)
            Text("Pair this phone with BDDM on your PC. Everything is encrypted end to end.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp))
            val s = state
            if (s == null) {
                Text("Not paired with a PC.", fontWeight = FontWeight.Medium)
                Text("On your PC open BDDM, go to Settings, then Phone link, then Pair a phone. Then scan the code here.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(10.dp))
                Button(onClick = { message = null; scanning = true }, enabled = !busy) { Text("Scan QR code") }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(if (s.confirmed) BDDMTheme.colors.success else BDDMTheme.colors.warning))
                    Spacer(Modifier.width(10.dp))
                    Text(if (s.confirmed) "Paired with PC" else "Paired, waiting for PC", fontWeight = FontWeight.Medium)
                }
                Text(s.pcName, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                Text(
                    (if (s.confirmed) "Confirmed by your PC. " else "") + "Paired on " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(s.pairedAt)) + ".",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (pcChecked) {
                    val side = pc
                    Text(
                        when {
                            side == null -> "Cannot check the PC right now."
                            side.online -> "PC online: links start downloading right away."
                            side.lastSeen != null -> "PC offline, last seen ${ago(side.lastSeen)}. Links wait up to 30 days."
                            else -> "PC not seen yet. Links wait up to 30 days until BDDM opens on the PC."
                        },
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp),
                    )
                }
                Text("To send a link: Share it and pick Send to PC, or use Send to PC when you add a download.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!s.confirmed) {
                        Button(onClick = {
                            scope.launch {
                                busy = true; message = null
                                val helloOk = withContext(Dispatchers.IO) { handshake.sendHello() }
                                if (helloOk) waitForPc(5) else { message = "Cannot reach the BDDM relay. Check your internet connection."; busy = false }
                            }
                        }, enabled = !busy) { Text("Check again") }
                    }
                    OutlinedButton(onClick = { message = null; scanning = true }, enabled = !busy) { Text("Scan new code") }
                    OutlinedButton(onClick = { askUnpair = true }, enabled = !busy) { Text("Unpair") }
                }
            }
            if (state != null && sent.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                Text("Sent to PC", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                sent.take(6).forEach { l -> SentRow(l, onRetry = {
                    sender.retry(l.id); sent = sender.outbox.list(); SendToPc.kick(ctx)
                }) }
            }
            if (busy) {
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("Talking to your PC...", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            }
            message?.let { Text(it, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp)) }
        }
    }
}

private fun ago(t: Long): String {
    val m = ((System.currentTimeMillis() - t) / 60_000).coerceAtLeast(0)
    return when {
        m < 1 -> "just now"
        m < 60 -> "$m min ago"
        m < 48 * 60 -> "${m / 60} h ago"
        else -> "${m / 1440} days ago"
    }
}

@Composable
private fun SentRow(l: OutLink, onRetry: () -> Unit) {
    val (label, color) = when (l.state) {
        SendState.WAITING -> "Waiting for internet" to BDDMTheme.colors.warning
        SendState.SENT -> "Sent. PC will download it when it is online" to BDDMTheme.colors.accent
        SendState.DELIVERED -> "Delivered to PC" to BDDMTheme.colors.success
        SendState.FAILED -> (l.error.ifBlank { "Could not send" }) to MaterialTheme.colorScheme.error
        SendState.EXPIRED -> "Expired: the PC did not pick it up in 30 days" to MaterialTheme.colorScheme.error
    }
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(l.title.ifBlank { l.url }, fontSize = 13.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
        }
        if (l.state == SendState.FAILED || l.state == SendState.EXPIRED) {
            TextButton(onClick = onRetry) { Text("Retry") }
        }
    }
}
