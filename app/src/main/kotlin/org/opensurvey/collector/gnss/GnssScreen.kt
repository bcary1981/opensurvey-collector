// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.gnss

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import org.opensurvey.collector.session.JobSession
import org.opensurvey.core.io.gnss.AntexTypes
import org.opensurvey.core.io.gnss.OpusProcessor
import org.opensurvey.core.nmea.GnssState
import org.opensurvey.core.survey.AntennaHeight
import org.opensurvey.core.survey.BaseOptions
import org.opensurvey.core.survey.BasePosition
import org.opensurvey.core.survey.CorrectionFormat
import org.opensurvey.core.survey.CorrectionLink
import org.opensurvey.core.survey.GnssStyle
import org.opensurvey.core.survey.HeightMethod
import org.opensurvey.core.survey.LoggingDevice
import org.opensurvey.core.survey.LoggingOptions
import org.opensurvey.core.survey.NetworkSolution
import org.opensurvey.core.survey.OccupationRule
import org.opensurvey.core.survey.RadioProtocol
import org.opensurvey.core.survey.RadioSettings
import org.opensurvey.core.survey.SurveyStyle
import org.opensurvey.core.survey.SurveyType
import org.opensurvey.platform.gnss.GnssHub
import org.opensurvey.platform.opus.OpusReply
import java.util.Locale

private enum class Section(val label: String) { STYLES("Survey styles"), BASE("Base"), OCCUPY("Static occupation"), FILES("Files & OPUS") }

private val WARN = Color(0xFFB26A00)

/** The antenna and height used for the base, occupations and RINEX conversion. */
private class Setup {
    var antenna by mutableStateOf("")
    var measured by mutableStateOf("")
    var method by mutableStateOf(HeightMethod.ARP)
    var offset by mutableStateOf("0")
    var radius by mutableStateOf("0")
    val height: AntennaHeight?
        get() = runCatching { AntennaHeight(measured.trim().toDouble(), method, offset.trim().toDoubleOrNull() ?: 0.0, radius.trim().toDoubleOrNull() ?: 0.0) }.getOrNull()
}

@Composable
fun GnssScreen(vm: GnssViewModel) {
    var section by remember { mutableStateOf(Section.STYLES) }
    val message by vm.message.collectAsStateWithLifecycle()
    val active by vm.active.collectAsStateWithLifecycle()
    val setup = remember { Setup() }
    LaunchedEffect(active.antennaCode) { if (setup.antenna.isBlank()) setup.antenna = active.antennaCode }
    LaunchedEffect(Unit) { vm.refreshJob() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Survey styles, base & OPUS", style = MaterialTheme.typography.headlineSmall)
        Text("Active style: ${active.name} · ${active.type.label} · ${active.link.label}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Section.entries.forEach { s -> FilterChip(selected = section == s, onClick = { section = s; vm.refreshJob() }, label = { Text(s.label) }) }
        }
        message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
        when (section) {
            Section.STYLES -> StylesSection(vm)
            Section.BASE -> BaseSection(vm, setup)
            Section.OCCUPY -> OccupySection(vm, setup)
            Section.FILES -> FilesSection(vm, setup)
        }
    }
}

// --- Small building blocks ----------------------------------------------------------------------

@Composable
private fun <T> Chips(options: List<T>, selected: T?, label: (T) -> String, enabled: Boolean = true, onSelect: (T) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { o -> FilterChip(selected = o == selected, enabled = enabled, onClick = { onSelect(o) }, label = { Text(label(o)) }) }
    }
}

@Composable
private fun NumberField(label: String, value: Double?, modifier: Modifier = Modifier, onValue: (Double?) -> Unit) {
    var text by remember(label) { mutableStateOf(value?.let { fmt(it) }.orEmpty()) }
    OutlinedTextField(
        text, { t -> text = t; if (t.isBlank()) onValue(null) else t.trim().toDoubleOrNull()?.let(onValue) }, modifier,
        label = { Text(label) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
    )
}

@Composable
private fun IntField(label: String, value: Int, modifier: Modifier = Modifier, onValue: (Int) -> Unit) {
    var text by remember(label) { mutableStateOf(value.toString()) }
    OutlinedTextField(
        text, { t -> text = t; t.trim().toIntOrNull()?.let(onValue) }, modifier,
        label = { Text(label) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}

@Composable
private fun Problems(list: List<String>) {
    list.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = WARN) }
}

private fun fmt(v: Double) = String.format(Locale.US, "%.4f", v).trimEnd('0').trimEnd('.')

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

/** Antenna code with suggestions from the NGS list, and the height measured to the antenna. */
@Composable
private fun AntennaFields(vm: GnssViewModel, antenna: String, onAntenna: (String) -> Unit, method: HeightMethod, onMethod: (HeightMethod) -> Unit,
                          measured: String, onMeasured: (String) -> Unit, offset: String, onOffset: (String) -> Unit, radius: String, onRadius: (String) -> Unit) {
    val codes by vm.antennas.collectAsStateWithLifecycle()
    val atx = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::loadAntex) }
    OutlinedTextField(antenna, { onAntenna(it.uppercase(Locale.US)) }, Modifier.fillMaxWidth(), label = { Text("Antenna (NGS code + radome)") }, singleLine = true)
    val matches = remember(antenna, codes) { if (antenna.length >= 2 && antenna !in codes) AntexTypes.search(codes, antenna, 6) else emptyList() }
    if (matches.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        matches.forEach { m -> TextButton(onClick = { onAntenna(m) }) { Text(m, fontFamily = FontFamily.Monospace, fontSize = 12.sp) } }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (codes.isEmpty()) "No NGS antenna list yet." else "${codes.size} NGS antenna codes.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = vm::downloadAntennas) { Text("Download") }
        TextButton(onClick = { atx.launch(arrayOf("*/*")) }) { Text("Load .atx") }
    }
    Text("Measured to", style = MaterialTheme.typography.labelMedium)
    Chips(HeightMethod.entries, method, { it.label }) { onMethod(it) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(measured, onMeasured, Modifier.weight(1f), label = { Text("Measured height (m)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
        if (method != HeightMethod.ARP) OutlinedTextField(offset, onOffset, Modifier.weight(1f), label = { Text("Offset to ARP (m)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
        if (method == HeightMethod.SLANT) OutlinedTextField(radius, onRadius, Modifier.weight(1f), label = { Text("Radius (m)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
    }
    val h = runCatching { AntennaHeight(measured.trim().toDouble(), method, offset.trim().toDoubleOrNull() ?: 0.0, radius.trim().toDoubleOrNull() ?: 0.0) }
    Text(
        h.fold({ "ARP height: ${"%.4f".format(Locale.US, it.arpHeightMeters)} m" }, { if (measured.isBlank()) "Enter the measured height." else it.message ?: "Check the height." }),
        style = MaterialTheme.typography.bodySmall,
    )
    if (method != HeightMethod.ARP) Text("Offsets and radius come from the antenna's data sheet; the offset is positive when the ARP is above the point you measured to.", style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun SetupFields(vm: GnssViewModel, s: Setup) = AntennaFields(
    vm, s.antenna, { s.antenna = it }, s.method, { s.method = it }, s.measured, { s.measured = it }, s.offset, { s.offset = it }, s.radius, { s.radius = it },
)

// --- Styles ---------------------------------------------------------------------------------------

@Composable
private fun StylesSection(vm: GnssViewModel) {
    val styles by vm.styles.collectAsStateWithLifecycle()
    val active by vm.active.collectAsStateWithLifecycle()
    val editing by vm.editing.collectAsStateWithLifecycle()
    var original by remember { mutableStateOf<String?>(null) }
    val draft = editing
    if (draft != null) {
        StyleEditor(vm, draft, original)
        return
    }
    Text("A survey style says how you work: RTK from a network or your own base by radio or internet, RTK with infill or logging, FastStatic, PPK, or static sessions for OPUS. Built-in styles are copied when you edit them.", style = MaterialTheme.typography.bodySmall)
    styles.forEach { s ->
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(s.name + if (s.name == active.name) "  (active)" else "", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                    if (s.builtIn) Text("built-in", style = MaterialTheme.typography.labelSmall)
                }
                Text(summary(s), style = MaterialTheme.typography.bodySmall)
                val p = s.problems()
                if (p.isNotEmpty()) Text("${p.size} setting${if (p.size > 1) "s" else ""} to fill in: ${p.first()}", style = MaterialTheme.typography.bodySmall, color = WARN)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (s.name != active.name) Button(onClick = { vm.activate(s) }) { Text("Use") }
                    OutlinedButton(onClick = { original = if (s.builtIn) null else s.name; vm.edit(s) }) { Text(if (s.builtIn) "Copy & edit" else "Edit") }
                    if (!s.builtIn) TextButton(onClick = { vm.delete(s) }) { Text("Delete") }
                }
            }
        }
    }
    OutlinedButton(onClick = { original = null; vm.edit(GnssStyle.RTK_NETWORK.copy(name = "New style", builtIn = true)) }) { Text("New style") }
}

private fun summary(s: GnssStyle): String = buildList {
    add(s.type.label); add(s.link.label)
    if (s.link.usesAppNtrip) add(s.network.label)
    s.point?.let { add("points: ${it.name}") }
    s.radio?.let { r -> add("radio ${r.frequencyMHz?.let { fmt(it) + " MHz" } ?: "(no frequency)"} ${r.protocol.label}") }
    s.base?.let { add("base ${it.format.label}") }
    s.logging?.let { add("logging ${fmt(it.intervalSeconds)} s") }
}.joinToString(" · ")

@Composable
private fun StyleEditor(vm: GnssViewModel, d: GnssStyle, original: String?) {
    fun up(s: GnssStyle) = vm.updateDraft(s)
    SectionCard("Style") {
        OutlinedTextField(d.name, { up(d.copy(name = it)) }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
        Text("Survey type", style = MaterialTheme.typography.labelMedium)
        Chips(SurveyType.entries, d.type, { it.label }) { t ->
            up(d.copy(
                type = t,
                link = if (t.isRealTime) (if (d.link == CorrectionLink.NONE) CorrectionLink.NTRIP_NETWORK else d.link) else CorrectionLink.NONE,
                point = if (t.isRealTime) d.point ?: SurveyStyle.TOPO else null,
                logging = if (t.logsRawData) d.logging ?: LoggingOptions() else null,
                occupation = if (t.usesOccupations) d.occupation ?: if (t == SurveyType.STATIC) OccupationRule.OPUS_STATIC else OccupationRule.FAST_STATIC else null,
            ))
        }
        if (d.type.isRealTime) {
            Text("Corrections", style = MaterialTheme.typography.labelMedium)
            Chips(CorrectionLink.entries.filter { it != CorrectionLink.NONE }, d.link, { it.label }) { l ->
                up(d.copy(link = l, radio = if (l == CorrectionLink.RADIO) d.radio ?: RadioSettings() else d.radio,
                    network = if (l == CorrectionLink.NTRIP_OWN_BASE) NetworkSolution.SINGLE_BASE else d.network))
            }
            if (d.link.usesAppNtrip) {
                Text("Network solution", style = MaterialTheme.typography.labelMedium)
                Chips(NetworkSolution.entries, d.network, { it.label }) { up(d.copy(network = it)) }
                Text(if (d.network.sendsPosition) "The app sends your position (GGA) to the caster, as VRS/MAC/FKP/nearest-base networks need." else "No position is sent: the caster streams one base.", style = MaterialTheme.typography.bodySmall)
            }
            Text("Point acceptance", style = MaterialTheme.typography.labelMedium)
            Chips(SurveyStyle.PRESETS, d.point, { it.name }) { up(d.copy(point = it)) }
        }
        OutlinedTextField(d.antennaCode, { up(d.copy(antennaCode = it.uppercase(Locale.US))) }, Modifier.fillMaxWidth(), label = { Text("Default antenna (NGS code + radome)") }, singleLine = true)
    }

    SectionCard("Own base") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("This style uses my own base", Modifier.weight(1f))
            Switch(d.base != null, { up(d.copy(base = if (it) BaseOptions(logRawData = d.type.logsRawData) else null)) })
        }
        d.base?.let { b -> BaseEditor(b, d.type.isRealTime) { up(d.copy(base = it)) } }
    }

    if (d.link == CorrectionLink.RADIO || d.radio != null) SectionCard("Radio") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Base and rover radios", Modifier.weight(1f))
            Switch(d.radio != null, { up(d.copy(radio = if (it) RadioSettings() else null)) })
        }
        d.radio?.let { r -> RadioEditor(r) { up(d.copy(radio = it)) } }
    }

    d.logging?.let { l ->
        SectionCard("Raw data logging") {
            Text("Interval (OPUS accepts 1, 2, 3, 5, 10, 15 or 30 s)", style = MaterialTheme.typography.labelMedium)
            Chips(LoggingOptions.OPUS_INTERVALS, LoggingOptions.OPUS_INTERVALS.firstOrNull { it == l.intervalSeconds }, { fmt(it) + " s" }) { up(d.copy(logging = l.copy(intervalSeconds = it))) }
            NumberField("Elevation mask (°)", l.elevationMaskDegrees) { v -> v?.let { up(d.copy(logging = l.copy(elevationMaskDegrees = it))) } }
            Text("Log on", style = MaterialTheme.typography.labelMedium)
            Chips(LoggingDevice.entries, l.device, { it.label }) { up(d.copy(logging = l.copy(device = it))) }
        }
    }

    d.occupation?.let { o ->
        SectionCard("Occupation times") {
            var table by remember(d.name) { mutableStateOf(o.minutesBySatellites.toSortedMap().entries.joinToString(", ") { "${it.key}:${fmt(it.value)}" }) }
            OutlinedTextField(table, { t ->
                table = t
                val m = t.split(',').mapNotNull { p -> p.split(':').takeIf { it.size == 2 }?.let { (a, b) -> a.trim().toIntOrNull()?.let { k -> b.trim().toDoubleOrNull()?.let { k to it } } } }.toMap()
                up(d.copy(occupation = o.copy(minutesBySatellites = m)))
            }, Modifier.fillMaxWidth(), label = { Text("Minutes by satellites, e.g. 4:20, 5:15, 6:8") }, singleLine = true)
            NumberField("Minimum minutes", o.minimumMinutes) { v -> up(d.copy(occupation = o.copy(minimumMinutes = v ?: 0.0))) }
        }
    }

    val problems = d.problems()
    if (problems.isNotEmpty()) SectionCard("Still to set") { Problems(problems) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { vm.saveDraft(original) }) { Text("Save style") }
        OutlinedButton(onClick = vm::cancelEdit) { Text("Cancel") }
    }
}

@Composable
private fun BaseEditor(b: BaseOptions, realTime: Boolean, onChange: (BaseOptions) -> Unit) {
    if (realTime) {
        Text("Base position", style = MaterialTheme.typography.labelMedium)
        val kinds = listOf("Known point", "Average here", "Survey-in")
        val kind = when (b.position) { is BasePosition.KnownPoint -> kinds[0]; is BasePosition.AverageHere -> kinds[1]; is BasePosition.SurveyIn -> kinds[2] }
        Chips(kinds, kind, { it }) { k ->
            onChange(b.copy(position = when (k) { kinds[1] -> BasePosition.AverageHere(300); kinds[2] -> BasePosition.SurveyIn(300, 2.0); else -> BasePosition.KnownPoint("") }))
        }
        when (val p = b.position) {
            is BasePosition.KnownPoint -> OutlinedTextField(p.pointName, { onChange(b.copy(position = BasePosition.KnownPoint(it))) }, Modifier.fillMaxWidth(), label = { Text("Point in the job") }, singleLine = true)
            is BasePosition.AverageHere -> {
                IntField("Average for (s)", p.seconds) { onChange(b.copy(position = BasePosition.AverageHere(it))) }
                Text("Every rover position will be off by this average's error (metres). Use a known point for survey work.", style = MaterialTheme.typography.bodySmall, color = WARN)
            }
            is BasePosition.SurveyIn -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IntField("Survey-in (s)", p.seconds, Modifier.weight(1f)) { onChange(b.copy(position = p.copy(seconds = it))) }
                NumberField("Accuracy limit (m)", p.accuracyMeters, Modifier.weight(1f)) { v -> v?.let { onChange(b.copy(position = p.copy(accuracyMeters = it))) } }
            }
        }
        Text("Correction format", style = MaterialTheme.typography.labelMedium)
        Chips(CorrectionFormat.entries, b.format, { it.label }) { onChange(b.copy(format = it)) }
        if (!b.format.isRtcm3) Text("${b.format.label} must be set in the maker's software; the app sets up RTCM 3 only.", style = MaterialTheme.typography.bodySmall, color = WARN)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IntField("Station ID", b.stationId, Modifier.weight(1f)) { onChange(b.copy(stationId = it)) }
            IntField("Rate (Hz)", b.rateHz, Modifier.weight(1f)) { onChange(b.copy(rateHz = it)) }
            IntField("1006/1033 every (s)", b.slowSeconds, Modifier.weight(1f)) { onChange(b.copy(slowSeconds = it)) }
        }
        OutlinedTextField(b.outputPort, { onChange(b.copy(outputPort = it.trim())) }, Modifier.fillMaxWidth(), label = { Text("Correction port (COM2 for a radio, \"current\" for the app's link)") }, singleLine = true)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Log raw data at the base", Modifier.weight(1f))
        Switch(b.logRawData, { onChange(b.copy(logRawData = it)) })
    }
}

@Composable
private fun RadioEditor(r: RadioSettings, onChange: (RadioSettings) -> Unit) {
    Text("Protocol (must match on base and rover)", style = MaterialTheme.typography.labelMedium)
    Chips(RadioProtocol.entries, r.protocol, { it.label }) { onChange(r.copy(protocol = it)) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        NumberField("Frequency (MHz)", r.frequencyMHz, Modifier.weight(1f)) { onChange(r.copy(frequencyMHz = it)) }
        NumberField("Power (W)", r.transmitPowerWatts, Modifier.weight(1f)) { v -> v?.let { onChange(r.copy(transmitPowerWatts = it)) } }
    }
    Text("Channel spacing", style = MaterialTheme.typography.labelMedium)
    Chips(listOf(12.5, 25.0), r.channelSpacingKHz, { fmt(it) + " kHz" }) { onChange(r.copy(channelSpacingKHz = it)) }
    Text("Over-the-air link rate", style = MaterialTheme.typography.labelMedium)
    Chips(listOf(4800, 9600, 19200), r.airLinkBps, { "$it bps" }) { onChange(r.copy(airLinkBps = it)) }
    Text("Receiver ↔ radio baud", style = MaterialTheme.typography.labelMedium)
    Chips(listOf(9600, 19200, 38400, 57600, 115200), r.receiverBaud, { "$it" }) { onChange(r.copy(receiverBaud = it)) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Forward error correction", Modifier.weight(1f)); Switch(r.forwardErrorCorrection, { onChange(r.copy(forwardErrorCorrection = it)) })
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Scrambling", Modifier.weight(1f)); Switch(r.scrambling, { onChange(r.copy(scrambling = it)) })
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        IntField("Radio station ID", r.stationId, Modifier.weight(1f)) { onChange(r.copy(stationId = it)) }
        OutlinedTextField(r.callSign, { onChange(r.copy(callSign = it.uppercase(Locale.US))) }, Modifier.weight(1f), label = { Text("FCC call sign") }, singleLine = true)
    }
    Text("The app keeps these with the job and shows them as a setup sheet; program the radios with their own software or keypad.", style = MaterialTheme.typography.bodySmall)
}

// --- Base -----------------------------------------------------------------------------------------

@Composable
private fun BaseSection(vm: GnssViewModel, setup: Setup) {
    val active by vm.active.collectAsStateWithLifecycle()
    val log by vm.baseLog.collectAsStateWithLifecycle()
    val b = active.base
    if (b == null) {
        Text("${active.name} doesn't use your own base. Pick a style with a base on Survey styles (for example \"RTK own base, radio\" or \"RTK & infill\").", color = WARN)
        return
    }
    SectionCard("Base antenna") { SetupFields(vm, setup) }
    SectionCard("Start the base") {
        Text("Connect to the base receiver on the Receiver tab, then send the setup. u-blox, Septentrio and Unicore receivers are set up from the app; other makes use the setup sheet below in their own software.", style = MaterialTheme.typography.bodySmall)
        Problems(b.problems(active.type.isRealTime))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { setup.height?.let { vm.startBase(it, setup.antenna) } ?: vm.say("Enter the antenna height.") }) { Text("Set up base") }
            if (b.logRawData || active.type.logsRawData) OutlinedButton(onClick = vm::startRawOutput) { Text("Raw output (u-blox)") }
        }
        if (active.link == CorrectionLink.NTRIP_OWN_BASE) Text("To send the corrections over the internet, start Base station relay on the Receiver tab.", style = MaterialTheme.typography.bodySmall)
        log.takeLast(12).forEach { Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
    }
    SectionCard("Setup sheet") {
        Text(setupSheet(active, setup), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
    }
}

private fun setupSheet(s: GnssStyle, setup: Setup): String = buildList {
    add("Style: ${s.name} (${s.type.label})")
    s.base?.let { b ->
        add("Base position: " + when (val p = b.position) {
            is BasePosition.KnownPoint -> "point ${p.pointName.ifBlank { "(choose)" }}"
            is BasePosition.AverageHere -> "average ${p.seconds} s here"
            is BasePosition.SurveyIn -> "survey-in ${p.seconds} s / ${fmt(p.accuracyMeters)} m"
        })
        add("Antenna: ${setup.antenna.ifBlank { "(set)" }}, ARP height ${setup.height?.let { fmt(it.arpHeightMeters) + " m" } ?: "(set)"}")
        add("Corrections: ${b.format.label}, ${b.rateHz} Hz, station ID ${b.stationId}, port ${b.outputPort}")
        if (b.format.isRtcm3) add("Messages: " + b.format.rtcmMessages.joinToString(" ") { m -> if (b.format.isSlow(m)) "$m/${b.slowSeconds}s" else "$m" })
        if (b.logRawData) add("Log raw data: yes" + (s.logging?.let { ", every ${fmt(it.intervalSeconds)} s, mask ${fmt(it.elevationMaskDegrees)}°" } ?: ""))
    }
    s.radio?.let { r ->
        add("Radio: ${r.protocol.label}, ${r.frequencyMHz?.let { fmt(it) + " MHz" } ?: "(frequency)"}, ${fmt(r.channelSpacingKHz)} kHz, ${r.airLinkBps} bps, ${fmt(r.transmitPowerWatts)} W")
        add("       FEC ${if (r.forwardErrorCorrection) "on" else "off"}, scrambling ${if (r.scrambling) "on" else "off"}, receiver baud ${r.receiverBaud}, ID ${r.stationId}${if (r.callSign.isNotBlank()) ", call sign ${r.callSign}" else ""}")
    }
}.joinToString("\n")

// --- Occupations ----------------------------------------------------------------------------------

@Composable
private fun OccupySection(vm: GnssViewModel, setup: Setup) {
    val active by vm.active.collectAsStateWithLifecycle()
    val running by vm.occupying.collectAsStateWithLifecycle()
    val list by vm.occupations.collectAsStateWithLifecycle()
    val gnss by GnssHub.gnss.collectAsStateWithLifecycle(GnssState())
    var point by remember { mutableStateOf(JobSession.nextPointName.value) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(running) { while (running != null) { now = System.currentTimeMillis(); delay(1000) } }
    if (active.occupation == null) Text("${active.name} has no occupation times. Use a FastStatic, PPK, Static or RTK & infill style.", color = WARN)
    SectionCard("Antenna") { SetupFields(vm, setup) }
    SectionCard("Occupy a point") {
        Text("Make sure the receiver is logging raw data (on the receiver, or Raw output on the Base page for u-blox). The app times the occupation and records it with the job.", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(point, { point = it }, Modifier.fillMaxWidth(), label = { Text("Point") }, singleLine = true, enabled = running == null)
        Text("Satellites now: ${gnss.satellitesUsed ?: "—"} · ${gnss.fixQuality.label}", style = MaterialTheme.typography.bodySmall)
        val r = running
        if (r == null) {
            Button(onClick = { vm.startOccupation(point) }) { Text("Start occupation") }
        } else {
            val min = (now - r.startMillis) / 60_000.0
            val need = r.requiredMinutes
            Text(
                "${r.pointName}: ${"%.1f".format(Locale.US, min)} min" + (need?.let { " of ${fmt(it)} (fewest satellites ${r.minSats})" } ?: " (too few satellites for this rule)"),
                fontWeight = FontWeight.SemiBold, color = if (need != null && min >= need) Color(0xFF1D8A3C) else MaterialTheme.colorScheme.onSurface,
            )
            Button(onClick = { setup.height?.let { vm.stopOccupation(it, setup.antenna) } ?: vm.say("Enter the antenna height before stopping.") }) { Text("Stop and store") }
        }
    }
    if (list.isNotEmpty()) SectionCard("Occupations in this job") {
        list.takeLast(30).reversed().forEach { o ->
            Text("${o.pointName}  ${"%.1f".format(Locale.US, o.minutes)} min${if (o.longEnough) "" else " (short)"}  ${o.minSatellites} sats  ARP ${fmt(o.height.arpHeightMeters)} m  ${o.antennaCode}", fontFamily = FontFamily.Monospace, fontSize = 12.sp)
        }
    }
}

// --- Files and OPUS -------------------------------------------------------------------------------

@Composable
private fun FilesSection(vm: GnssViewModel, setup: Setup) {
    val files by vm.files.collectAsStateWithLifecycle()
    val draft by vm.draft.collectAsStateWithLifecycle()
    val log by vm.opusLog.collectAsStateWithLifecycle()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::importRaw) }
    if (vm.jobName().isBlank()) Text("Open a job on the Measure tab: raw files are kept in the job's folder.", color = WARN)
    SectionCard("Raw data in this job") {
        Text("Copy base or static files from the receiver (USB, its web page, or a card) to the phone, then add them here. They're kept in the job's raw folder (Android/data/…/files/gnss/<job>/raw), which you can also reach from a computer over USB.", style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = { pick.launch(arrayOf("*/*")) }) { Text("Add a file") }
        files.forEach { f ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(f.name, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                    Text("${f.length() / 1024} KB", style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { vm.chooseFile(f) }) { Text("OPUS") }
                TextButton(onClick = { vm.deleteRaw(f) }) { Text("Remove") }
            }
        }
        if (files.isEmpty()) Text("No files yet.", style = MaterialTheme.typography.bodySmall)
    }
    ConvertCard(vm, setup)
    OpusWizard(vm, draft)
    if (log.isNotEmpty()) SectionCard("OPUS uploads from this job") {
        log.reversed().take(20).forEach { r ->
            Text("${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(java.util.Date(r.sentAtMillis))}  ${r.file}  ${r.service}  ${r.outcome}", fontFamily = FontFamily.Monospace, fontSize = 12.sp)
        }
    }
    SolutionCard(vm)
}

@Composable
private fun ConvertCard(vm: GnssViewModel, setup: Setup) {
    var open by remember { mutableStateOf(false) }
    val chosen = remember { mutableStateListOf<String>() }
    var marker by remember { mutableStateOf("BASE") }
    SectionCard("Convert receiver logs to RINEX (u-blox)") {
        Text("The app saves everything the receiver sends. With raw output on (u-blox), those logs become a RINEX file OPUS accepts.", style = MaterialTheme.typography.bodySmall)
        if (!open) OutlinedButton(onClick = { open = true }) { Text("Choose logs") } else ConvertPicker(vm, setup, chosen, marker) { marker = it }
    }
}

@Composable
private fun ConvertPicker(vm: GnssViewModel, setup: Setup, chosen: MutableList<String>, marker: String, onMarker: (String) -> Unit) {
    run {
        val logs = remember { vm.receiverLogs().take(30) }
        if (logs.isEmpty()) Text("No receiver logs yet.", style = MaterialTheme.typography.bodySmall)
        logs.forEach { f ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(f.name in chosen, { if (it) chosen += f.name else chosen -= f.name })
                Text("${f.name}  ${f.length() / 1024} KB", fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            }
        }
        OutlinedTextField(marker, { onMarker(it.take(20)) }, Modifier.fillMaxWidth(), label = { Text("Marker (station) name") }, singleLine = true)
        Text("Uses the antenna and height from the Base / Static occupation pages: ${setup.antenna.ifBlank { "(no antenna)" }}, ${setup.height?.let { fmt(it.arpHeightMeters) + " m" } ?: "(no height)"}.", style = MaterialTheme.typography.bodySmall)
        Button(onClick = {
            val h = setup.height ?: return@Button vm.say("Enter the antenna height on the Base or Static occupation page.")
            vm.convertLogs(logs.filter { it.name in chosen }, marker, setup.antenna, h)
        }) { Text("Convert to RINEX") }
    }
}

@Composable
private fun OpusWizard(vm: GnssViewModel, d: OpusDraft) {
    SectionCard("Send to OPUS") {
        Chips(OpusStep.entries, d.step, { "${it.ordinal + 1}. ${it.label}" }, enabled = d.file != null && d.fileProblem == null) { vm.updateDraft(d.copy(step = it)) }
        when (d.step) {
            OpusStep.FILE -> {
                Text("Choose a RINEX observation file from the list above (OPUS button). OPUS takes RINEX 2 or 3, plain, gzip, zip, .Z or Hatanaka, 15 minutes to 48 hours of dual-frequency GPS.", style = MaterialTheme.typography.bodySmall)
                d.file?.let { Text("File: ${it.name}", fontWeight = FontWeight.SemiBold) }
                d.fileProblem?.let { Text(it, color = WARN) }
            }
            OpusStep.ANTENNA -> {
                d.info?.let { i ->
                    Text(listOfNotNull(
                        "File ${i.fileName}", "Receiver ${i.receiverType.ifBlank { "?" }} ${i.receiverNumber}",
                        "First ${i.firstObs ?: "?"}", "Last ${i.lastObs ?: "?"}",
                        i.duration?.let { val t = it.seconds; "Duration ${t / 3600}:${"%02d".format(t / 60 % 60)}:${"%02d".format(t % 60)}" },
                        i.intervalSeconds?.let { "Interval ${fmt(it)} s" }, "RINEX ${i.version} (${i.packing.label})",
                    ).joinToString("\n"), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                }
                OutlinedTextField(d.pointName, { vm.updateDraft(d.copy(pointName = it)) }, Modifier.fillMaxWidth(), label = { Text("Point name (for your records)") }, singleLine = true)
                AntennaFields(vm, d.antenna, { vm.updateDraft(d.copy(antenna = it)) }, d.method, { vm.updateDraft(d.copy(method = it)) },
                    d.measured, { vm.updateDraft(d.copy(measured = it)) }, d.offset, { vm.updateDraft(d.copy(offset = it)) }, d.radius, { vm.updateDraft(d.copy(radius = it)) })
                Button(onClick = { vm.updateDraft(d.copy(step = OpusStep.OPTIONS)) }) { Text("Next") }
            }
            OpusStep.OPTIONS -> {
                val plan = vm.plan()
                Text("Processor", style = MaterialTheme.typography.labelMedium)
                Chips(OpusProcessor.entries, d.processor ?: plan?.processor, { it.label }) { vm.updateDraft(d.copy(processor = it)) }
                val suits = plan?.processor
                if (d.processor != null && suits != null && d.processor != suits) Text("The file's length suits ${suits.label}.", color = WARN, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(d.projectId, { vm.updateDraft(d.copy(projectId = it.trim())) }, Modifier.fillMaxWidth(), label = { Text("OPUS Projects ID (optional)") }, singleLine = true)
                Text("The solution comes back by email in the standard extended format with NAD 83, ITRF, State Plane, UTM and NAVD 88 (GEOID18).", style = MaterialTheme.typography.bodySmall)
                Button(onClick = { vm.updateDraft(d.copy(step = OpusStep.EMAIL)) }) { Text("Next") }
            }
            OpusStep.EMAIL -> {
                OutlinedTextField(d.email, { vm.updateDraft(d.copy(email = it.trim())) }, Modifier.fillMaxWidth(), label = { Text("Email address for the solution") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
                Button(onClick = { vm.updateDraft(d.copy(step = OpusStep.SUBMIT)) }) { Text("Next") }
            }
            OpusStep.SUBMIT -> {
                val plan = vm.plan()
                Text(listOfNotNull(
                    d.file?.name, "Antenna ${d.antenna}", d.height?.let { "ARP height ${"%.4f".format(Locale.US, it.arpHeightMeters)} m" },
                    (d.processor ?: plan?.processor)?.label, "Email ${d.email}", d.projectId.takeIf { it.isNotBlank() }?.let { "Project $it" },
                ).joinToString("\n"), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                plan?.let { Problems(it.errors); it.warnings.forEach { w -> Text("• $w", style = MaterialTheme.typography.bodySmall) } }
                if (d.info == null) Text("The file couldn't be checked here; OPUS will check it.", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !d.sending && (plan?.errors?.isEmpty() ?: true), onClick = vm::submit) { Text(if (d.sending) "Uploading…" else "Submit to OPUS") }
                    OutlinedButton(onClick = vm::restartOpus) { Text("Start over") }
                }
                d.reply?.let { r ->
                    HorizontalDivider()
                    Text(
                        when (r) {
                            is OpusReply.Accepted -> "OPUS accepted the file. The solution will arrive by email."
                            is OpusReply.Rejected -> "OPUS refused the file:"
                            is OpusReply.Unclear -> "OPUS answered (read its reply):"
                            is OpusReply.Failed -> "Not sent:"
                        },
                        fontWeight = FontWeight.SemiBold, color = if (r is OpusReply.Accepted) Color(0xFF1D8A3C) else WARN,
                    )
                    Text(r.message.take(1200), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    if (r !is OpusReply.Accepted) Text("You can also upload the same file at geodesy.noaa.gov/OPUS in a browser.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun SolutionCard(vm: GnssViewModel) {
    val s by vm.solution.collectAsStateWithLifecycle()
    var text by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("CP") }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::readReport) }
    SectionCard("OPUS solution") {
        Text("Paste the solution email (or load it as a text file) to check it and store the position as a control point, for example the base's known point.", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text("Paste the OPUS report") }, minLines = 3, maxLines = 8)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { vm.readReport(text) }, enabled = text.isNotBlank()) { Text("Read report") }
            OutlinedButton(onClick = { file.launch(arrayOf("text/*", "message/*", "*/*")) }) { Text("Load file") }
        }
        s?.let { sol ->
            val p = sol.primary
            Text(listOfNotNull(
                p.frame, "Lat ${"%.9f".format(Locale.US, p.latitude)}  Lon ${"%.9f".format(Locale.US, p.longitude)}",
                "Ell. height ${"%.3f".format(Locale.US, p.ellipsoidHeight)} m" + (p.sigmaHeight?.let { " ±$it" } ?: ""),
                sol.orthometricHeight?.let { "Ortho height ${"%.3f".format(Locale.US, it)} m ${sol.geoidNote.orEmpty()}" },
                sol.itrf?.let { "Also ${it.frame}" },
                listOfNotNull(sol.obsUsedPercent?.let { "obs $it%" }, sol.fixedAmbiguityPercent?.let { "amb $it%" }, sol.rmsMeters?.let { "RMS $it m" }).joinToString(" · "),
                "Antenna ${sol.antenna ?: "?"}, ARP ${sol.arpHeight ?: "?"} m",
            ).joinToString("\n"), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            val q = sol.qualityWarnings()
            if (q.isEmpty()) Text("Passes the usual OPUS quality checks.", color = Color(0xFF1D8A3C)) else Problems(q)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, Modifier.weight(1f), label = { Text("Point name") }, singleLine = true)
                OutlinedTextField(code, { code = it }, Modifier.weight(1f), label = { Text("Code") }, singleLine = true)
            }
            Button(onClick = { vm.storeSolution(name, code) }) { Text("Store as control point") }
        }
    }
}
