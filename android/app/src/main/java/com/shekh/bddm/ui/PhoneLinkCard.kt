package com.shekh.bddm.ui

import android.os.Build
import androidx.compose.foundation.background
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
import com.shekh.bddm.data.PairingHandshake
import com.shekh.bddm.data.PairingQr
import com.shekh.bddm.data.PairingState
import com.shekh.bddm.data.PhoneName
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
    val handshake = remember { PairingHandshake(pairing, PhoneName.of(Build.MANUFACTURER, Build.MODEL)) }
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
            pairing.save(info)
            state = pairing.state()
            val sent = withContext(Dispatchers.IO) { handshake.sendHello() }
            if (!sent) {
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
                        state = null
                        message = if (wiped) "Unpaired." else "Unpaired on this phone. The PC could not be reached, so it may still show this phone until you unpair there too."
                        busy = false
                    }
                }) { Text("Unpair") }
            },
            dismissButton = { TextButton(onClick = { askUnpair = false }) { Text("Cancel") } },
        )
    }

    Card(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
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
                    Box(Modifier.size(10.dp).clip(CircleShape).background(if (s.confirmed) Color(0xFF22A35A) else Color(0xFFE0A100)))
                    Spacer(Modifier.width(10.dp))
                    Text(if (s.confirmed) "Paired with PC" else "Paired, waiting for PC", fontWeight = FontWeight.Medium)
                }
                Text(s.pcName, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                Text(
                    (if (s.confirmed) "Confirmed by your PC. " else "") + "Paired on " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(s.pairedAt)) + ".",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!s.confirmed) {
                        Button(onClick = {
                            scope.launch {
                                busy = true; message = null
                                val sent = withContext(Dispatchers.IO) { handshake.sendHello() }
                                if (sent) waitForPc(5) else { message = "Cannot reach the BDDM relay. Check your internet connection."; busy = false }
                            }
                        }, enabled = !busy) { Text("Check again") }
                    }
                    OutlinedButton(onClick = { message = null; scanning = true }, enabled = !busy) { Text("Scan new code") }
                    OutlinedButton(onClick = { askUnpair = true }, enabled = !busy) { Text("Unpair") }
                }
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
