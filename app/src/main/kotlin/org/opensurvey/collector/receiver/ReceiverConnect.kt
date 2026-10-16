// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.receiver

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.opensurvey.core.nmea.receivers.CommandSet
import org.opensurvey.core.nmea.receivers.ReceiverMake
import org.opensurvey.core.nmea.receivers.ReceiverMakes
import org.opensurvey.core.nmea.receivers.ReceiverReport
import org.opensurvey.core.nmea.receivers.ReceiverSetup
import org.opensurvey.platform.gnss.GnssHub
import org.opensurvey.platform.gnss.transport.ReceiverLink
import org.opensurvey.platform.gnss.transport.UsbSerialDevices

private enum class LinkKind(val label: String) {
    BT("Bluetooth"), BLE("Bluetooth LE"), USB("USB"), TCP("Wi-Fi / TCP"), LOC("Phone / vendor app"),
}

private const val PREFS = "receiver_ui"
private fun Context.uiPrefs() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)

/** The make the crew picked last; "auto" until then. Also the default command set for setup. */
internal fun savedMake(context: Context): ReceiverMake = ReceiverMakes.byId(context.uiPrefs().getString("make", "auto") ?: "auto")

private fun Context.granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

private fun bluetoothPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
    else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION) // BLE scans on Android 11 and lower

private val LOCATION = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

private data class FoundDevice(val name: String, val address: String)

@SuppressLint("MissingPermission") // callers check BLUETOOTH_CONNECT
private fun Context.paired(): List<FoundDevice> {
    if (!GnssHub.hasConnectPermission(this)) return emptyList()
    val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
    return adapter.bondedDevices.orEmpty().map { FoundDevice(it.name ?: it.address, it.address) }.sortedBy { it.name.lowercase() }
}

/**
 * Connect screen: how the receiver is linked (Bluetooth, BLE, USB, Wi-Fi, phone/vendor-app
 * location), which make it is, and what to switch on in the receiver for each make.
 */
@Composable
fun ConnectPanel() {
    val context = LocalContext.current
    var kind by remember { mutableStateOf(LinkKind.entries.getOrElse(context.uiPrefs().getInt("kind", 0)) { LinkKind.BT }) }
    var make by remember { mutableStateOf(savedMake(context)) }
    var message by remember { mutableStateOf<String?>(null) }
    var permissionTick by remember { mutableStateOf(0) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissionTick++ }

    fun connect(link: ReceiverLink, name: String? = null) {
        context.uiPrefs().edit().putInt("kind", kind.ordinal).apply()
        // A Bluetooth name that gives the make away beats "Detect automatically".
        if (make.id == "auto") ReceiverMakes.fromName(name)?.let { make = it; context.uiPrefs().edit().putString("make", it.id).apply() }
        val missing = GnssHub.missingPermissions(context, link)
        if (missing.isNotEmpty()) {
            launcher.launch((missing + if (link == ReceiverLink.PhoneLocation) LOCATION.toList() else emptyList()).distinct().toTypedArray())
            message = "Allow the permission, then tap again."
            return
        }
        message = null
        GnssHub.connect(context, link)
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        MakePicker(make) { m ->
            make = m
            context.uiPrefs().edit().putString("make", m.id).apply()
        }
        Text("Connect by", style = MaterialTheme.typography.titleSmall)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LinkKind.entries.forEach { k -> FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(k.label) }) }
        }
        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        // Re-read lists after a permission answer.
        key(permissionTick) {
            val ask: (Array<String>) -> Unit = { launcher.launch(it) }
            when (kind) {
                LinkKind.BT -> BluetoothList(context, ask) { d -> connect(ReceiverLink.Spp(d.address), d.name) }
                LinkKind.BLE -> BleScan(context, ask) { d -> connect(ReceiverLink.Ble(d.address), d.name) }
                LinkKind.USB -> UsbList(context) { link -> connect(link) }
                LinkKind.TCP -> TcpForm(context) { link -> connect(link) }
                LinkKind.LOC -> LocationChoice { connect(ReceiverLink.PhoneLocation) }
            }
        }
    }
}

@Composable
private fun MakePicker(make: ReceiverMake, onPick: (ReceiverMake) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Receiver make", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { open = true }) { Text("Change") }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    ReceiverMakes.ALL.forEach { m ->
                        DropdownMenuItem(text = { Text(m.label) }, onClick = { open = false; onPick(m) })
                    }
                }
            }
            Text(make.label, fontWeight = FontWeight.SemiBold)
            if (make.id != "auto") Text("Links: ${make.links}", style = MaterialTheme.typography.bodySmall)
            Text(make.setup, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun DeviceCard(d: FoundDevice, onClick: () -> Unit) {
    val guess = remember(d.name) { ReceiverMakes.fromName(d.name) }
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(d.name, fontWeight = FontWeight.SemiBold)
            Text(listOfNotNull(d.address, guess?.label?.substringBefore(" (")).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun BluetoothList(context: Context, ask: (Array<String>) -> Unit, onPick: (FoundDevice) -> Unit) {
    if (!bluetoothPermissions().all { context.granted(it) } && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        Text("Bluetooth permission is needed to see paired receivers.")
        Button(onClick = { ask(bluetoothPermissions()) }) { Text("Grant permission") }
        return
    }
    val devices = remember { context.paired() }
    if (devices.isEmpty()) {
        Text("No paired devices. Pair the receiver in Android's Bluetooth settings (PIN is often 0000 or 1234), then come back.")
        return
    }
    Text("Paired devices: most survey receivers use this (Bluetooth Classic, SPP).", style = MaterialTheme.typography.bodySmall)
    devices.forEach { d -> DeviceCard(d) { onPick(d) } }
}

@SuppressLint("MissingPermission") // scans only after the permission check below
@Composable
private fun BleScan(context: Context, ask: (Array<String>) -> Unit, onPick: (FoundDevice) -> Unit) {
    if (!bluetoothPermissions().all { context.granted(it) }) {
        Text("Bluetooth LE needs permission to scan for nearby receivers.")
        Button(onClick = { ask(bluetoothPermissions()) }) { Text("Grant permission") }
        return
    }
    val found = remember { mutableStateListOf<FoundDevice>() }
    var scanning by remember { mutableStateOf(false) }
    var runs by remember { mutableStateOf(0) }
    val scanner = remember { context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner }
    val callback = remember {
        object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName ?: runCatching { result.device.name }.getOrNull() ?: return
                if (found.none { it.address == result.device.address }) found += FoundDevice(name, result.device.address)
            }
        }
    }
    LaunchedEffect(runs) {
        if (scanner == null) return@LaunchedEffect
        found.clear()
        scanning = true
        runCatching { scanner.startScan(callback) }
        delay(10_000)
        runCatching { scanner.stopScan(callback) }
        scanning = false
    }
    DisposableEffect(Unit) { onDispose { runCatching { scanner?.stopScan(callback) } } }
    if (scanner == null) {
        Text("Bluetooth is off or this phone has no Bluetooth LE.")
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (scanning) "Scanning for 10 s…" else "For receivers with a BLE serial service (many low-cost RTK units, ArduSimple and SparkFun BLE).",
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f),
        )
        if (!scanning) TextButton(onClick = { runs++ }) { Text("Scan again") }
    }
    found.sortedBy { ReceiverMakes.fromName(it.name) == null }.forEach { d -> DeviceCard(d) { onPick(d) } }
}

@Composable
private fun UsbList(context: Context, onPick: (ReceiverLink) -> Unit) {
    var tick by remember { mutableStateOf(0) }
    val devices = remember(tick) { UsbSerialDevices.list(context) }
    var baud by remember { mutableStateOf(context.uiPrefs().getInt("baud", 115_200)) }
    // Pick up a permission answer from Android's dialog.
    LaunchedEffect(tick) { delay(2_000); if (devices.any { !it.hasPermission }) tick++ }
    Text("Plug the receiver in with a USB OTG cable. Native USB (CDC-ACM) ignores the baud rate; adapters (FTDI, CP210x, CH34x, PL2303) need the receiver's.", style = MaterialTheme.typography.bodySmall)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(9_600, 19_200, 38_400, 57_600, 115_200, 230_400, 460_800, 921_600).forEach { b ->
            FilterChip(selected = baud == b, onClick = { baud = b; context.uiPrefs().edit().putInt("baud", b).apply() }, label = { Text("$b") })
        }
    }
    if (devices.isEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("No USB serial device found.", modifier = Modifier.weight(1f))
            TextButton(onClick = { tick++ }) { Text("Refresh") }
        }
        return
    }
    devices.forEach { d ->
        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(d.name, fontWeight = FontWeight.SemiBold)
                    Text("${d.key} · ${d.driver}", style = MaterialTheme.typography.bodySmall)
                }
                if (d.hasPermission) Button(onClick = { onPick(ReceiverLink.Usb(d.key, baud)) }) { Text("Connect") }
                else OutlinedButton(onClick = { UsbSerialDevices.requestPermission(context, d.device) }) { Text("Allow") }
            }
        }
    }
}

@Composable
private fun TcpForm(context: Context, onPick: (ReceiverLink) -> Unit) {
    val prefs = context.uiPrefs()
    var host by remember { mutableStateOf(prefs.getString("host", "") ?: "") }
    var port by remember { mutableStateOf(prefs.getString("port", "") ?: "") }
    Text("Join the receiver's Wi-Fi hotspot (or the same network), and set the receiver to serve NMEA on a TCP port.", style = MaterialTheme.typography.bodySmall)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        // Emlid Reach's hotspot address; the port is the one set in Flow → Position output → TCP server.
        FilterChip(selected = host == "192.168.42.1", onClick = { host = "192.168.42.1" }, label = { Text("Emlid Reach hotspot") })
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(host, { host = it.trim() }, label = { Text("Host or IP") }, singleLine = true, modifier = Modifier.weight(2f))
        OutlinedTextField(
            port, { port = it.filter(Char::isDigit).take(5) }, label = { Text("Port") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.width(110.dp),
        )
    }
    val p = port.toIntOrNull()
    Button(enabled = host.isNotBlank() && p != null && p in 1..65_535, onClick = {
        prefs.edit().putString("host", host).putString("port", port).apply()
        onPick(ReceiverLink.Tcp(host, p!!))
    }) { Text("Connect") }
}

@Composable
private fun LocationChoice(onConnect: () -> Unit) {
    Text(
        "Uses Android's location: the phone's own GNSS, or a receiver whose maker's app provides a mock location " +
            "(Trimble Mobile Manager, Leica Zeno Connect, Emlid Flow and others; turn mock location on in that app and " +
            "pick it under Android Developer options → Select mock location app).",
        style = MaterialTheme.typography.bodySmall,
    )
    Text(
        "Android doesn't pass on RTK status, so these positions count as autonomous: RTK measurement styles will refuse them. " +
            "Corrections can't be sent this way; the maker's app handles NTRIP.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
    )
    Button(onClick = onConnect) { Text("Use phone / vendor app location") }
}

/** When connected: who the receiver is, what its NMEA lacks, one-tap NMEA setup, and a command terminal. */
@Composable
fun ReceiverCard() {
    val context = LocalContext.current
    val report by GnssHub.receiver.collectAsStateWithLifecycle(ReceiverReport())
    val replies by GnssHub.replies.collectAsStateWithLifecycle(emptyList())
    val link by GnssHub.link.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val chosen = remember { savedMake(context) }
    val detected = report.commands
    var set by remember { mutableStateOf<CommandSet?>(null) }
    val effective = set ?: detected ?: chosen.commands
    var rate by remember { mutableStateOf(5) }
    var save by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var command by remember { mutableStateOf("") }
    val writable = link != null && link != ReceiverLink.PhoneLocation

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Receiver", style = MaterialTheme.typography.titleMedium)
            val who = detected?.let { ReceiverMakes.forCommands(it)?.label } ?: report.maker ?: if (chosen.id != "auto") "${chosen.label} (chosen)" else "Not identified yet"
            Text(who, fontWeight = FontWeight.SemiBold)
            report.evidence?.let { Text("Recognised by: $it", style = MaterialTheme.typography.bodySmall) }
            val seen = report.sentences.entries.joinToString(" · ") { "${it.key} ${it.value}" }
            if (seen.isNotEmpty()) Text("Sentences: $seen", style = MaterialTheme.typography.bodySmall)
            report.ggaRateHz?.let { Text("Position rate: ${"%.1f".format(it)} Hz", style = MaterialTheme.typography.bodySmall) }
            report.problems().forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = Color(0xFFB26A00)) }

            if (writable) {
                HorizontalDivider()
                Text("Set up NMEA output", style = MaterialTheme.typography.titleSmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CommandSet.entries.filter { it != CommandSet.NONE }.forEach { c ->
                        FilterChip(selected = effective == c, onClick = { set = c }, label = { Text(c.label) })
                    }
                }
                if (effective == CommandSet.NONE) {
                    Text("This make has no public command set. ${chosen.setup}", style = MaterialTheme.typography.bodySmall)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ReceiverSetup.RATES.forEach { r -> FilterChip(selected = rate == r, onClick = { rate = r }, label = { Text("$r Hz") }) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(save, { save = it })
                        Text("Save in the receiver", modifier = Modifier.weight(1f))
                        Button(enabled = !busy, onClick = {
                            busy = true
                            scope.launch {
                                result = GnssHub.configure(effective, rate, save)
                                busy = false
                            }
                        }) { Text(if (busy) "Sending…" else "Send setup") }
                    }
                    Text(
                        "Turns on GGA, GST and RMC at the chosen rate and GSA, GSV, ZDA at 1 Hz on the port this app uses" +
                            if (effective == CommandSet.UBX) ", plus RTCM input and high-precision NMEA." else ".",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

                HorizontalDivider()
                Text("Send a command", style = MaterialTheme.typography.titleSmall)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(command, { command = it }, singleLine = true, label = { Text("e.g. lif, Identification") }, modifier = Modifier.weight(1f))
                    OutlinedButton(enabled = command.isNotBlank(), onClick = {
                        val c = command
                        scope.launch { if (GnssHub.sendCommand(c)) command = "" }
                    }) { Text("Send") }
                }
                if (replies.isNotEmpty()) {
                    Column(Modifier.fillMaxWidth()) {
                        replies.takeLast(14).forEach { Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
                    }
                }
            }
        }
    }
}
