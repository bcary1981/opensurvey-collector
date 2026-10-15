// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.measure

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import org.opensurvey.core.survey.GridCoordinate
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.opensurvey.core.nmea.FixQuality
import org.opensurvey.core.nmea.GnssState
import org.opensurvey.core.survey.CoordinateSystem
import org.opensurvey.core.survey.GridConverter
import org.opensurvey.core.survey.HeightType
import org.opensurvey.core.survey.JobInfo
import org.opensurvey.core.survey.MeasureProgress
import org.opensurvey.core.survey.SurveyPoint
import org.opensurvey.core.survey.SurveyStyle
import org.opensurvey.platform.gnss.GnssHub
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Measure tab: job picker until a job is open, then the topo workflow. */
@Composable
fun MeasureScreen(vm: MeasureViewModel) {
    val store by vm.store.collectAsStateWithLifecycle()
    val current = store
    if (current == null) {
        val jobs by vm.jobs.collectAsStateWithLifecycle(emptyList())
        val ui by vm.ui.collectAsStateWithLifecycle()
        JobPicker(jobs, (ui as? MeasureUi.Problem)?.message, onCreate = vm::createJob, onOpen = vm::openJob)
    } else {
        MeasureWorkspace(vm, current.job)
    }
}

@Composable
private fun JobPicker(jobs: List<JobInfo>, error: String?, onCreate: (String) -> Unit, onOpen: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    val date = remember { DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US).withZone(ZoneId.systemDefault()) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("Jobs", style = MaterialTheme.typography.headlineSmall) }
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    name, { name = it }, Modifier.weight(1f), label = { Text("New job name") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                )
                Button(enabled = name.isNotBlank(), onClick = { onCreate(name); name = "" }) { Text("Create") }
            }
        }
        error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
        if (jobs.isEmpty()) item { Text("No jobs yet.") }
        items(jobs, key = { it.id }) { j ->
            Card(onClick = { onOpen(j.id) }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(j.name, fontWeight = FontWeight.SemiBold)
                    Text("Created ${date.format(j.createdAt)}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun MeasureWorkspace(vm: MeasureViewModel, job: JobInfo) {
    val form by vm.form.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val points by vm.points.collectAsStateWithLifecycle(emptyList())
    val gnss by GnssHub.gnss.collectAsStateWithLifecycle(GnssState())
    val cs by vm.coordinateSystem.collectAsStateWithLifecycle()
    val converter by vm.converter.collectAsStateWithLifecycle()
    var exportFormat by remember { mutableStateOf(MeasureViewModel.ExportFormat.PNEZD) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        uri?.let { vm.exportCsv(it, exportFormat) }
    }
    var exportMenu by remember { mutableStateOf(false) }
    var editingCs by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<String?>(null) }
    val safeName = job.name.replace(Regex("[^A-Za-z0-9._-]+"), "_")
    val measuring = ui is MeasureUi.Measuring
    var filter by remember { mutableStateOf("") }

    // Keep the display on while a shot is being collected; the crew may not touch the screen.
    val view = LocalView.current
    DisposableEffect(measuring) {
        view.keepScreenOn = measuring
        onDispose { view.keepScreenOn = false }
    }
    // A shot that is committed to disk is felt as well as heard.
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(ui) {
        if (ui is MeasureUi.Stored) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    // Grid coordinates are computed once per change of points or coordinate system, not per frame.
    val rows: List<Pair<SurveyPoint, GridCoordinate?>> = remember(points, converter) {
        points.map { it to converter?.convert(it) }
    }
    val shown = remember(rows, filter) {
        val q = filter.trim()
        if (q.isEmpty()) rows else rows.filter { (p, _) -> p.name.contains(q, true) || p.code.contains(q, true) }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      item(key = "workspace") {
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(job.name, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            Box {
                TextButton(onClick = { exportMenu = true }) { Text("Export") }
                DropdownMenu(expanded = exportMenu, onDismissRequest = { exportMenu = false }) {
                    MeasureViewModel.ExportFormat.entries.forEach { f ->
                        DropdownMenuItem(
                            text = { Text(f.label + if (f == MeasureViewModel.ExportFormat.PNEZD) " (default)" else "") },
                            enabled = vm.canExport(f),
                            onClick = {
                                exportMenu = false
                                exportFormat = f
                                val suffix = if (f == MeasureViewModel.ExportFormat.PNEZD) "_PNEZD" else "_geodetic"
                                exporter.launch("$safeName$suffix.${f.extension}")
                            },
                        )
                    }
                }
            }
            TextButton(enabled = !measuring, onClick = { vm.closeJob() }) { Text("Jobs") }
        }

        CoordinateSystemRow(cs, converter, enabled = !measuring, onEdit = { editingCs = true })
        LiveSolution(gnss, converter, poleM = form.antennaHeight.toDoubleOrNull()?.let(form.antennaUnit::toMeters))

        // Form
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                form.pointName, { vm.updateForm(form.copy(pointName = it)) }, Modifier.weight(1f),
                label = { Text("Point") }, singleLine = true, enabled = !measuring,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
            )
            OutlinedTextField(
                form.code, { vm.updateForm(form.copy(code = it)) }, Modifier.weight(1f),
                label = { Text("Code") }, singleLine = true, enabled = !measuring,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                form.antennaHeight, { vm.updateForm(form.copy(antennaHeight = it)) }, Modifier.weight(1f),
                label = { Text("Antenna height to ARP") }, singleLine = true, enabled = !measuring,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
            OutlinedButton(enabled = !measuring, onClick = vm::cycleAntennaUnit) { Text(form.antennaUnit.symbol) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SurveyStyle.PRESETS.forEach { s ->
                FilterChip(
                    selected = form.style.name == s.name,
                    enabled = !measuring,
                    onClick = { vm.updateForm(form.copy(style = s)) },
                    label = { Text(s.name) },
                )
            }
        }
        Text(styleSummary(form.style), style = MaterialTheme.typography.bodySmall)

        // Measure / progress
        when (val u = ui) {
            is MeasureUi.Measuring -> MeasuringCard(u.progress, form.style, onCancel = vm::cancelMeasure)
            else -> Button(
                onClick = vm::measure,
                modifier = Modifier.fillMaxWidth().height(64.dp),
            ) { Text("Measure ${form.pointName}", fontSize = 20.sp) }
        }
        when (val u = ui) {
            is MeasureUi.Stored -> Message(u.summary, MaterialTheme.colorScheme.primary, vm::dismissMessage)
            is MeasureUi.Problem -> Message(u.message, MaterialTheme.colorScheme.error, vm::dismissMessage)
            else -> Unit
        }

        // Points
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (filter.isBlank()) "Points (${points.size})" else "Points (${shown.size} of ${points.size})",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
        }
        OutlinedTextField(
            filter, { filter = it }, Modifier.fillMaxWidth(),
            label = { Text("Find point or code") }, singleLine = true,
        )
        Text("Long-press a point to delete it. Deleted points stay in the job history.", style = MaterialTheme.typography.bodySmall)
      }
      }
      items(shown, key = { it.first.name }) { (p, g) -> PointRow(p, g, onLongPress = { deleting = p.name }) }
    }

    if (editingCs) {
        CoordinateSystemDialog(
            current = cs,
            gnss = gnss,
            geoids = remember { vm.availableGeoids() },
            onImportGeoid = vm::importGeoid,
            onSave = { vm.setCoordinateSystem(it); editingCs = false },
            onDismiss = { editingCs = false },
        )
    }

    (ui as? MeasureUi.ConfirmDuplicate)?.let { d ->
        val name = d.point.request.pointName
        AlertDialog(
            onDismissRequest = {},
            title = { Text("$name already exists") },
            text = { Text("Store this measurement as another observation of $name, or under the next free name? Nothing has been stored yet.") },
            confirmButton = { TextButton(onClick = vm::storeAsAnotherObservation) { Text("Add to $name") } },
            dismissButton = {
                Row {
                    TextButton(onClick = vm::discardPending) { Text("Discard") }
                    TextButton(onClick = vm::storeUnderNewName) { Text("New name") }
                }
            },
        )
    }

    deleting?.let { name ->
        var reason by remember(name) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete $name?") },
            text = {
                Column {
                    Text("The point is hidden, not erased: its observations stay in the job file.")
                    OutlinedTextField(reason, { reason = it }, label = { Text("Reason") }, singleLine = true)
                }
            },
            confirmButton = { TextButton(onClick = { vm.deletePoint(name, reason); deleting = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

/** [poleM] reduces the live height to the ground; null shows the antenna height and says so. */
@Composable
private fun LiveSolution(s: GnssState, converter: GridConverter?, poleM: Double?) {
    val color = when (s.fixQuality) {
        FixQuality.RTK_FIXED -> Color(0xFF1B7F3B)
        FixQuality.RTK_FLOAT -> Color(0xFFB26A00)
        FixQuality.INVALID, FixQuality.UNKNOWN -> Color(0xFFB3261E)
        else -> Color(0xFF5F6368)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(s.fixQuality.label, color = color, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Text(
            "H ${m(s.horizontalSigma)}  V ${m(s.sigmaHeight)}  PDOP ${s.pdop?.let { "%.1f".format(Locale.US, it) } ?: "—"}",
            fontFamily = FontFamily.Monospace,
        )
    }
    val lat = s.latitude; val lon = s.longitude; val h = s.ellipsoidHeight
    if (converter != null && lat != null && lon != null && h != null) {
        val g = converter.convert(lat, lon, h - (poleM ?: 0.0))
        Text(
            "N ${"%.3f".format(Locale.US, g.northing)}  E ${"%.3f".format(Locale.US, g.easting)}  " +
                "${if (g.heightType == HeightType.ORTHOMETRIC) "Z" else "h"} ${"%.3f".format(Locale.US, g.elevation)} ${converter.system.unit.symbol}" +
                if (poleM == null) " (at antenna)" else "",
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun CoordinateSystemRow(cs: CoordinateSystem?, converter: GridConverter?, enabled: Boolean, onEdit: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            if (cs == null || converter == null) {
                Text("Coordinate system not set", color = MaterialTheme.colorScheme.error)
                Text("Needed for Northing/Easting and PNEZD export", style = MaterialTheme.typography.bodySmall)
            } else {
                Text(converter.projectionDef.name, fontWeight = FontWeight.SemiBold)
                Text(
                    "${MeasureViewModel.unitName(cs.unit)} · " + (cs.geoidId?.let { "geoid $it" } ?: "no geoid (ellipsoid heights)") +
                        (converter.outputEpsg?.let { " · EPSG:$it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        TextButton(enabled = enabled, onClick = onEdit) { Text(if (cs == null) "Set" else "Change") }
    }
}

@Composable
private fun MeasuringCard(p: MeasureProgress.Collecting?, style: SurveyStyle, onCancel: () -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val accepted = p?.accepted ?: 0
            Text("Measuring: $accepted / ${style.epochs} epochs", fontWeight = FontWeight.SemiBold)
            LinearProgressIndicator(progress = { accepted / style.epochs.toFloat() }, modifier = Modifier.fillMaxWidth())
            p?.lastRejection?.let { Text("Waiting: ${it.message}", color = MaterialTheme.colorScheme.error) }
            if ((p?.restarts ?: 0) > 0) Text("Restarted ${p!!.restarts}× after losing the fix")
            OutlinedButton(onClick = onCancel) { Text("Cancel") }
        }
    }
}

@Composable
private fun Message(text: String, color: Color, onDismiss: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = color, modifier = Modifier.weight(1f))
        TextButton(onClick = onDismiss) { Text("OK") }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PointRow(p: SurveyPoint, g: GridCoordinate?, onLongPress: () -> Unit) {
    Column(Modifier.fillMaxWidth().combinedClickable(onClick = {}, onLongClick = onLongPress).padding(vertical = 6.dp)) {
        Row {
            Text(p.name, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(p.code, modifier = Modifier.weight(1f))
            if (g == null) Text("h %.3f m".format(Locale.US, p.ellipsoidHeight), fontFamily = FontFamily.Monospace)
        }
        if (g != null) {
            Text(
                "N %.3f  E %.3f  %s %.3f".format(Locale.US, g.northing, g.easting, if (g.heightType == HeightType.ORTHOMETRIC) "Z" else "h", g.elevation),
                fontFamily = FontFamily.Monospace,
            )
        }
        Text(
            "H ${m(p.horizontalSigma)}  V ${m(p.verticalSigma)}" + if (p.observationCount > 1) "  · ${p.observationCount} obs" else "",
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
        )
    }
    HorizontalDivider()
}

private fun m(v: Double?) = v?.let { "%.3f".format(Locale.US, it) } ?: "—"

private fun styleSummary(s: SurveyStyle): String = buildList {
    add("${s.epochs} epoch" + if (s.epochs > 1) "s" else "")
    s.maxHorizontalSigma?.let { add("H ≤ ${m(it)} m") }
    s.maxVerticalSigma?.let { add("V ≤ ${m(it)} m") }
    s.maxPdop?.let { add("PDOP ≤ $it") }
    add(s.allowedFixes.joinToString("/") { it.label })
}.joinToString(" · ")
