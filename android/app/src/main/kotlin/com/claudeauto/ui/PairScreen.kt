package com.claudeauto.ui

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.claudeauto.graph
import com.claudeauto.net.Connection
import com.claudeauto.net.PinnedTls
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlinx.coroutines.launch

/**
 * Pairing: scan the QR shown by the PC launcher (address + certificate fingerprint + one-time
 * secret, fully verified), or type the address and the 6-digit code (the certificate is then
 * shown so you can compare it with the one on the PC page).
 */
@Composable
fun PairScreen(link: PairLink?, onDone: () -> Unit) {
    val context = LocalContext.current
    val g = context.graph
    val scope = rememberCoroutineScope()
    var host by remember { mutableStateOf(g.settings.value.hosts.firstOrNull().orEmpty()) }
    var port by remember { mutableStateOf(g.settings.value.port.toString()) }
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var verifyFp by remember { mutableStateOf("") }

    fun pairWith(l: PairLink) {
        busy = true; message = "Connecting to ${l.name.ifEmpty { l.hosts.first() }}…"
        scope.launch {
            val r = g.connection.pair(l.hosts, l.port, code = null, secret = l.secret, expectedFingerprint = l.fingerprint, deviceName = Connection.deviceName)
            busy = false
            message = r.message
            if (r.ok) onDone()
        }
    }

    Column(
        Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AndroidView(factory = { SceneView(it).apply { renderer.showHud = false } }, modifier = Modifier.size(120.dp, 90.dp).clip(RoundedCornerShape(16.dp)))
            Spacer(Modifier.padding(8.dp))
            Column {
                Text("Claude Auto", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = C.Snow)
                Text("Pair with the companion on your PC", color = C.Muted, fontSize = 14.sp)
            }
        }

        if (verifyFp.isNotEmpty()) {
            Card(title = "Check the certificate") {
                Text("Paired. Make sure this matches the fingerprint on the PC pairing page:", color = C.Snow, fontSize = 14.sp)
                Spacer(Modifier.height(10.dp))
                Text(PinnedTls.short(verifyFp), fontFamily = FontFamily.Monospace, fontSize = 22.sp, color = C.Gold)
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { verifyFp = ""; onDone() }, colors = ButtonDefaults.buttonColors(containerColor = C.Green)) { Text("It matches") }
                    OutlinedButton(onClick = { g.connection.forget(); verifyFp = ""; message = "Pairing removed. Something on your network answered with a different certificate." }) { Text("Different — undo") }
                }
            }
            return@Column
        }

        if (link != null) {
            Card(title = "Pairing link") {
                Text("Pair with ${link.name.ifEmpty { "this PC" }}?", color = C.Snow, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                KeyValue("Addresses", link.hosts.joinToString(", "))
                KeyValue("Certificate", PinnedTls.short(link.fingerprint))
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { pairWith(link) }, enabled = !busy) { Text("Pair") }
                    OutlinedButton(onClick = onDone) { Text("Cancel") }
                }
            }
        }

        Card(title = "1 · Scan the QR code") {
            Text("Run “Start Claude Auto” on the PC. The pairing page shows a QR code.", color = C.Muted, fontSize = 13.sp)
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = {
                    val opts = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
                    GmsBarcodeScanning.getClient(context, opts).startScan()
                        .addOnSuccessListener { bc ->
                            val l = bc.rawValue?.let { MainActivity.parsePairUri(Uri.parse(it)) }
                            if (l == null) message = "That QR code isn't a Claude Auto pairing code." else pairWith(l)
                        }
                        .addOnFailureListener { message = "Scanner unavailable: ${it.message}" }
                },
                enabled = !busy, modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.QrCodeScanner, null); Spacer(Modifier.padding(4.dp)); Text("Scan pairing QR")
            }
        }

        Card(title = "2 · Or type it in") {
            OutlinedTextField(host, { host = it.trim() }, label = { Text("PC address (e.g. 192.168.1.20)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(port, { port = it.filter(Char::isDigit).take(5) }, label = { Text("Port") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, label = { Text("6-digit pairing code") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = {
                    busy = true; message = "Connecting…"
                    scope.launch {
                        val r = g.connection.pair(listOf(host), port.toIntOrNull() ?: 8787, code = code, secret = null, expectedFingerprint = "", deviceName = Connection.deviceName)
                        busy = false
                        message = r.message
                        if (r.ok) verifyFp = r.fingerprint
                    }
                },
                enabled = !busy && host.isNotBlank() && code.length == 6, modifier = Modifier.fillMaxWidth(),
            ) { Text("Pair") }
        }

        if (busy) CircularProgressIndicator(color = C.Claude)
        if (message.isNotEmpty()) Text(message, color = C.Snow, fontSize = 14.sp)
        Text("The connection is encrypted (TLS) and pinned to your PC's certificate. No passwords or API keys are stored on the phone.", color = C.Muted, fontSize = 12.sp)
    }
}
