// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.measure

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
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
import org.opensurvey.core.survey.JobPoint
import org.opensurvey.core.survey.PointSource
import org.opensurvey.core.survey.SurveyStyle
import org.opensurvey.core.codes.AttributeDef
import org.opensurvey.core.codes.FeatureLibrary
import org.opensurvey.core.codes.FeatureType
import org.opensurvey.core.codes.CodeParser
import androidx.compose.material3.AssistChip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.SuggestionChip
import org.opensurvey.platform.gnss.GnssHub
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Measure tab: job picker until a job is open, then the topo workflow. */
@Composable
fun MeasureScreen(vm: MeasureViewModel, onStake: (String) -> Unit = {}) {
    val store by vm.store.collectAsStateWithLifecycle()
    val current = store
    if (current == null) {
        val jobs by vm.jobs.collectAsStateWithLifecycle(emptyList())
        val ui by vm.ui.collectAsStateWithLifecycle()
        JobPicker(jobs, (ui as? MeasureUi.Problem)?.message, onCreate = vm::createJob, onOpen = vm::openJob)
    } else {
        MeasureWorkspace(vm, current.job, onStake)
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
private fun MeasureWorkspace(vm: MeasureViewModel, job: JobInfo, onStake: (String) -> Unit) {
    val form by vm.form.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val points by vm.allPoints.collectAsStateWithLifecycle()
    val library by vm.featureLibrary.collectAsStateWithLifecycle()
    val gnss by GnssHub.gnss.collectAsStateWithLifecycle(GnssState())
    val cs by vm.coordinateSystem.collectAsStateWithLifecycle()
    val converter by vm.converter.collectAsStateWithLifecycle()
    // One file-save launcher per format, so each gets its own file type.
    val exporters = MeasureViewModel.ExportFormat.entries.associateWith { f ->
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(f.mime)) { uri ->
            uri?.let { vm.exportCsv(it, f) }
        }
    }
    val libraryPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.importLibrary(it) }
    }
    var libraryMenu by remember { mutableStateOf(false) }
    var acting by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<String?>(null) }
    // Camera: the file being written, what it belongs to, and whether it's for the form (true) or a stored point.
    var pendingPhoto by remember { mutableStateOf<Triple<java.io.File, String, Boolean>?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val p = pendingPhoto
        pendingPhoto = null
        if (p != null) {
            if (ok && p.first.length() > 0) {
                if (p.third) vm.formPhoto(p.second, p.first) else vm.attachPhoto(p.second, p.first)
            } else p.first.delete()
        }
    }
    fun takePhoto(forPoint: String, target: String, isForm: Boolean) {
        vm.newPhotoFile(forPoint)?.let { (file, uri) ->
            pendingPhoto = Triple(file, target, isForm)
            camera.launch(uri)
        }
    }
    var importOrder by remember { mutableStateOf(org.opensurvey.core.io.CsvImport.Order.PNEZD) }
    val pointImporter = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.importPoints(it, importOrder) }
    }
    val designImporter = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.importDesign(it) }
    }
    var exportMenu by remember { mutableStateOf(false) }
    var editingCs by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<String?>(null) }
    val safeName = job.name.replace(Regex("[^A-Za-z0-9._-]+"), "_")
    val measuring = ui is MeasureUi.Measuring || ui is MeasureUi.Continuous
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

    val shown = remember(points, filter) {
        val q = filter.trim()
        if (q.isEmpty()) points else points.filter { p -> p.name.contains(q, true) || p.code.contains(q, true) }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      item(key = "workspace") {
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(job.name, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            Box {
                TextButton(onClick = { exportMenu = true }) { Text("Files") }
                DropdownMenu(expanded = exportMenu, onDismissRequest = { exportMenu = false }) {
                    org.opensurvey.core.io.CsvImport.Order.entries.forEach { o ->
                        DropdownMenuItem(
                            text = { Text("Import points: ${o.label}") },
                            onClick = { exportMenu = false; importOrder = o; pointImporter.launch(arrayOf("text/*", "application/octet-stream", "*/*")) },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Import design: LandXML alignments and surfaces") },
                        onClick = { exportMenu = false; designImporter.launch(arrayOf("text/xml", "application/xml", "*/*")) },
                    )
                    HorizontalDivider()
                    MeasureViewModel.ExportFormat.entries.forEach { f ->
                        DropdownMenuItem(
                            text = { Text(f.label + if (f == MeasureViewModel.ExportFormat.PNEZD) " (default)" else "") },
                            enabled = vm.canExport(f),
                            onClick = {
                                exportMenu = false
                                exporters.getValue(f).launch("$safeName${f.suffix}.${f.extension}")
                            },
                        )
                    }
                }
            }
            TextButton(enabled = !measuring, onClick = { vm.closeJob() }) { Text("Jobs") }
        }

        CoordinateSystemRow(cs, converter, enabled = !measuring, onEdit = { editingCs = true })
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(library?.let { "Codes: ${it.name}" } ?: "No feature library", fontWeight = FontWeight.SemiBold)
                Text(
                    library?.let { "${it.codes.size} codes · control ${it.control.all.joinToString(" ")}" }
                        ?: "Load a library (JSON, FXL or CSV code list) for code lists, attributes and linework",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Box {
                TextButton(enabled = !measuring, onClick = { libraryMenu = true }) { Text("Library") }
                DropdownMenu(expanded = libraryMenu, onDismissRequest = { libraryMenu = false }) {
                    DropdownMenuItem(text = { Text("Load from file…") }, onClick = { libraryMenu = false; libraryPicker.launch(arrayOf("*/*")) })
                    vm.libraryIds().forEach { id ->
                        DropdownMenuItem(text = { Text(id) }, onClick = { libraryMenu = false; vm.selectLibrary(id) })
                    }
                    if (library != null) DropdownMenuItem(text = { Text("No library") }, onClick = { libraryMenu = false; vm.selectLibrary(null) })
                }
            }
        }
        LiveSolution(gnss, converter, poleM = form.antennaHeight.toDoubleOrNull()?.let(form.antennaUnit::toMeters))

        // Form
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                form.pointName, { vm.updateForm(form.copy(pointName = it)) }, Modifier.weight(1f),
                label = { Text("Point") }, singleLine = true, enabled = !measuring,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
            )
            OutlinedTextField(
                form.code, { vm.setCode(it) }, Modifier.weight(1f),
                label = { Text("Code") }, singleLine = true, enabled = !measuring,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
            )
        }
        library?.let { lib -> CodeSuggestions(lib, form.code, enabled = !measuring, onPick = vm::setCode) }
        library?.let { lib -> ControlChips(lib, form.code, enabled = !measuring, onPick = vm::setCode) }
        library?.let { lib ->
            val attrs = remember(lib, form.code) { codeAttributes(lib, form.code) }
            if (attrs.isNotEmpty()) AttributeForm(
                attrs, form.attributes, enabled = !measuring, onChange = vm::setAttribute,
                onPhoto = { attr -> takePhoto(form.pointName, attr, isForm = true) },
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
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MeasureMode.entries.forEach { m ->
                FilterChip(
                    selected = form.mode == m,
                    enabled = !measuring,
                    onClick = { vm.updateForm(form.copy(mode = m)) },
                    label = { Text(m.label) },
                )
            }
        }
        if (form.mode == MeasureMode.CONTINUOUS) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    form.continuousDistance, { vm.updateForm(form.copy(continuousDistance = it)) }, Modifier.weight(1f),
                    label = { Text("Every (${converter?.system?.unit?.symbol ?: "m"})") }, singleLine = true, enabled = !measuring,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
                OutlinedTextField(
                    form.continuousSeconds, { vm.updateForm(form.copy(continuousSeconds = it)) }, Modifier.weight(1f),
                    label = { Text("or every (s)") }, singleLine = true, enabled = !measuring,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
            }
            Text("One-epoch points while you walk, named from ${form.pointName} on, with this code.", style = MaterialTheme.typography.bodySmall)
        }
        if (form.mode == MeasureMode.LASER) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(form.declination, { vm.updateForm(form.copy(declination = it)) }, Modifier.weight(1f),
                    label = { Text("Declination° (E +)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text))
                OutlinedTextField(form.laserHeight, { vm.updateForm(form.copy(laserHeight = it)) }, Modifier.weight(1f),
                    label = { Text("Laser ht") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                OutlinedTextField(form.laserTargetHeight, { vm.updateForm(form.copy(laserTargetHeight = it)) }, Modifier.weight(1f),
                    label = { Text("Target ht") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            }
            Text("Stand on the rod with a fixed solution and fire the laser: each shot stores ${form.pointName} onwards. Use 0 declination if the laser is set to true north.", style = MaterialTheme.typography.bodySmall)
        }
        if (form.mode != MeasureMode.CONTINUOUS && form.mode != MeasureMode.LASER) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SurveyStyle.PRESETS.forEach { s ->
                FilterChip(
                    selected = form.style.name == s.name,
                    enabled = !measuring,
                    onClick = { vm.updateForm(form.copy(style = s)) },
                    label = { Text(s.name) },
                )
            }
        }
        if (form.mode != MeasureMode.CONTINUOUS) Text(styleSummary(form.style), style = MaterialTheme.typography.bodySmall)

        val locatorState by org.opensurvey.collector.locator.LocatorLink.state.collectAsStateWithLifecycle()
        val locatorReading by org.opensurvey.collector.locator.LocatorLink.latest.collectAsStateWithLifecycle()
        if (locatorState is org.opensurvey.collector.locator.LocatorState.Connected) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Locator: " + (locatorReading?.reading?.attributes()?.entries?.joinToString("  ") { "${it.key} ${it.value}" } ?: "no reading yet"),
                    modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                )
                FilterChip(form.attachLocator, { vm.updateForm(form.copy(attachLocator = !form.attachLocator)) }, { Text("Attach") }, enabled = !measuring)
            }
        }

        // Measure / progress
        when (val u = ui) {
            is MeasureUi.Measuring -> MeasuringCard(u.progress, form.style, onCancel = vm::cancelMeasure)
            is MeasureUi.Continuous -> Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Continuous: ${u.stored} point(s) stored" + (u.last?.let { ", last $it" } ?: ""), fontWeight = FontWeight.SemiBold)
                    u.waiting?.let { Text("Waiting: $it", color = MaterialTheme.colorScheme.error) }
                    Button(onClick = vm::cancelMeasure, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("Stop", fontSize = 18.sp) }
                }
            }
            else -> Button(
                onClick = vm::measure,
                modifier = Modifier.fillMaxWidth().height(64.dp),
            ) {
                Text(
                    when (form.mode) {
                        MeasureMode.TOPO -> "Measure ${form.pointName}"
                        MeasureMode.CHECK -> "Check ${form.pointName}"
                        MeasureMode.CONTINUOUS -> "Start continuous"
                        MeasureMode.LASER -> "Waiting for laser shots"
                    },
                    fontSize = 20.sp,
                )
            }
        }
        if (form.mode == MeasureMode.CHECK) Text("Measures an existing point and reports the differences. The point itself is not changed.", style = MaterialTheme.typography.bodySmall)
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
        Text("Tap a point to stake, edit, photograph or delete it. Edits and deletions are kept in the job history.", style = MaterialTheme.typography.bodySmall)
      }
      }
      items(shown, key = { it.name }) { p -> PointRow(p, converter?.system?.unit?.symbol.orEmpty(), onTap = { acting = p.name }, onLongPress = { acting = p.name }) }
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

    (ui as? MeasureUi.ConfirmPipeline)?.let { d ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Check before storing ${d.point.request.pointName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    d.warnings.forEach { Text("• $it") }
                    Text("Nothing has been stored yet.", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(onClick = vm::storePipeAnyway) { Text("Store anyway") } },
            dismissButton = { TextButton(onClick = vm::discardPending) { Text("Discard") } },
        )
    }

    acting?.let { name ->
        AlertDialog(
            onDismissRequest = { acting = null },
            title = { Text(name) },
            text = { Text("What would you like to do with this point?") },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = { acting = null; onStake(name) }) { Text("Stake") }
                    TextButton(onClick = { acting = null; editing = name }) { Text("Edit") }
                    TextButton(onClick = { acting = null; takePhoto(name, name, isForm = false) }) { Text("Add photo") }
                    TextButton(onClick = { acting = null; deleting = name }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = { acting = null }) { Text("Cancel") }
                }
            },
        )
    }

    editing?.let { name ->
        val p = points.firstOrNull { it.name == name }
        if (p == null) editing = null
        else PointEditDialog(
            p, library, converter?.system?.unit ?: org.opensurvey.core.survey.LengthUnit.METER,
            onSave = { code, attrs, antenna, reason ->
                vm.editPoint(name, code, attrs, antenna, converter?.system?.unit ?: org.opensurvey.core.survey.LengthUnit.METER, reason)
                editing = null
            },
            onMove = { n, e, z, reason -> vm.editKeyedCoordinates(name, n, e, z, reason); editing = null },
            onDismiss = { editing = null },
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
                Text(converter.projectionDef.name + if (converter.isCalibrated) " · calibrated" else "", fontWeight = FontWeight.SemiBold)
                Text(
                    "${MeasureViewModel.unitName(cs.unit)} · " + (cs.geoidId?.let { "geoid $it" } ?: "no geoid (ellipsoid heights)") +
                        (converter.outputEpsg?.let { " · EPSG:$it" } ?: "") +
                        (if (cs.receiverDatum != org.opensurvey.core.survey.ReceiverDatum.AS_IS) " · receiver ${cs.receiverDatum.label}" else ""),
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
private fun PointRow(p: JobPoint, unit: String, onTap: () -> Unit, onLongPress: () -> Unit) {
    Column(Modifier.fillMaxWidth().combinedClickable(onClick = onTap, onLongClick = onLongPress).padding(vertical = 6.dp)) {
        Row {
            Text(p.name, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(p.code, modifier = Modifier.weight(1f))
            if (!p.hasGrid && p.ellipsoidHeight != null) Text("h %.3f m".format(Locale.US, p.ellipsoidHeight), fontFamily = FontFamily.Monospace)
        }
        if (p.hasGrid) {
            val z = p.elevation?.let { "  %s %.3f".format(Locale.US, if (p.heightType == HeightType.ELLIPSOIDAL) "h" else "Z", it) } ?: ""
            Text("N %.3f  E %.3f%s %s".format(Locale.US, p.northing, p.easting, z, unit), fontFamily = FontFamily.Monospace)
        }
        if (p.attributes.isNotEmpty()) {
            Text(p.attributes.entries.joinToString("  ") { "${it.key}=${it.value}" }, style = MaterialTheme.typography.bodySmall, maxLines = 2)
        }
        Text(
            when (p.source) {
                PointSource.GNSS -> "H ${m(p.horizontalSigma)}  V ${m(p.verticalSigma)}" + if (p.observationCount > 1) "  · ${p.observationCount} obs" else ""
                PointSource.KEYED -> "Keyed in"
                PointSource.COMPUTED -> "Computed" + if (p.note.isNotBlank()) ": ${p.note}" else ""
                PointSource.IMPORTED -> "Imported"
            },
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
        )
    }
    HorizontalDivider()
}

/** Codes from the library that start with the last word typed; tap to complete it. */
@Composable
private fun CodeSuggestions(lib: FeatureLibrary, field: String, enabled: Boolean, onPick: (String) -> Unit) {
    val words = field.trimEnd().split(Regex("\\s+"))
    val last = if (field.endsWith(" ")) "" else words.lastOrNull().orEmpty()
    val matches = remember(lib, last) {
        if (last.isEmpty() || lib.find(last) != null) emptyList() else lib.search(last, limit = 12)
    }
    if (matches.isEmpty()) return
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        matches.forEach { c ->
            SuggestionChip(
                enabled = enabled,
                onClick = { onPick((words.dropLast(1) + c.code).joinToString(" ")) },
                label = {
                    Text(
                        c.code + when (c.type) { FeatureType.LINE -> " ⟋"; FeatureType.POLYGON -> " ▱"; else -> "" } +
                            if (c.description.isNotBlank()) " · ${c.description}" else "",
                        maxLines = 1,
                    )
                },
            )
        }
    }
}

/**
 * After a line or polygon code, the control words as chips: tap ST, POC, MP, PT… to add it to
 * that code. Words the code already has are left out.
 */
@Composable
private fun ControlChips(lib: FeatureLibrary, field: String, enabled: Boolean, onPick: (String) -> Unit) {
    val last = remember(lib, field) { CodeParser.parse(field, lib).features.lastOrNull() }
    val f = last?.feature ?: return
    if (f.type == FeatureType.POINT) return
    val words = remember(lib) { lib.control.described() }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        words.filter { (w, _) -> w.uppercase() !in last.controls }.forEach { (w, what) ->
            AssistChip(
                enabled = enabled,
                onClick = { onPick(field.trimEnd() + " " + w) },
                label = { Text(w, fontWeight = FontWeight.SemiBold) },
                modifier = Modifier.semantics { contentDescription = "$w: $what" },
            )
        }
    }
}

/** One field per library attribute, checked as the crew types. */
@Composable
private fun AttributeForm(attrs: List<AttributeDef>, values: Map<String, String>, enabled: Boolean, onChange: (String, String) -> Unit, onPhoto: (String) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Attributes", fontWeight = FontWeight.SemiBold)
            attrs.forEach { a ->
                val v = values[a.name].orEmpty()
                val problem = a.validate(v)
                val label = a.name + if (a.required) " *" else ""
                when (a) {
                    is AttributeDef.Choice -> {
                        Text(label, style = MaterialTheme.typography.bodySmall, color = if (problem != null) MaterialTheme.colorScheme.error else Color.Unspecified)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            a.options.forEach { o -> FilterChip(v.equals(o, true), { onChange(a.name, if (v.equals(o, true)) "" else o) }, { Text(o) }, enabled = enabled) }
                        }
                        if (a.allowOther) OutlinedTextField(v, { onChange(a.name, it) }, Modifier.fillMaxWidth(), label = { Text("Other") }, singleLine = true, enabled = enabled)
                    }
                    is AttributeDef.Photo -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "$label: " + v.ifBlank { "none" }, modifier = Modifier.weight(1f), maxLines = 1,
                            color = if (problem != null) MaterialTheme.colorScheme.error else Color.Unspecified,
                        )
                        OutlinedButton(enabled = enabled, onClick = { onPhoto(a.name) }) { Text(if (v.isBlank()) "Take photo" else "Retake") }
                    }
                    is AttributeDef.Date -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            v, { onChange(a.name, it) }, Modifier.weight(1f), label = { Text(label) }, singleLine = true, enabled = enabled,
                            placeholder = { Text("yyyy-mm-dd") }, isError = problem != null,
                            supportingText = problem?.let { { Text(it) } },
                        )
                        OutlinedButton(enabled = enabled, onClick = { onChange(a.name, java.time.LocalDate.now().toString()) }) { Text("Today") }
                    }
                    is AttributeDef.Number -> OutlinedTextField(
                        v, { onChange(a.name, it) }, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true, enabled = enabled,
                        isError = problem != null, supportingText = problem?.let { { Text(it) } },
                        keyboardOptions = KeyboardOptions(keyboardType = if (a.integer) KeyboardType.Number else KeyboardType.Decimal),
                    )
                    is AttributeDef.Text -> OutlinedTextField(
                        v, { onChange(a.name, it) }, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true, enabled = enabled,
                        isError = problem != null, supportingText = problem?.let { { Text(it) } },
                    )
                }
            }
        }
    }
}

private fun m(v: Double?) = v?.let { "%.3f".format(Locale.US, it) } ?: "—"

private fun styleSummary(s: SurveyStyle): String = buildList {
    add("${s.epochs} epoch" + if (s.epochs > 1) "s" else "")
    s.maxHorizontalSigma?.let { add("H ≤ ${m(it)} m") }
    s.maxVerticalSigma?.let { add("V ≤ ${m(it)} m") }
    s.maxPdop?.let { add("PDOP ≤ $it") }
    add(s.allowedFixes.joinToString("/") { it.label })
}.joinToString(" · ")

/**
 * Corrects a point. Measured points: code, attributes, antenna height (the position is
 * recomputed from the raw observation). Keyed points: code, attributes and coordinates.
 * A reason is required and stays in the job history.
 */
@Composable
private fun PointEditDialog(
    p: JobPoint,
    library: FeatureLibrary?,
    unit: org.opensurvey.core.survey.LengthUnit,
    onSave: (String, Map<String, String>, String?, String) -> Unit,
    onMove: (String, String, String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var code by remember(p.name) { mutableStateOf(p.code) }
    var attrs by remember(p.name) { mutableStateOf(p.attributes) }
    var antenna by remember(p.name) { mutableStateOf(p.antennaHeightMeters?.let { "%.3f".format(Locale.US, unit.fromMeters(it)) }.orEmpty()) }
    var n by remember(p.name) { mutableStateOf(p.northing?.let { "%.4f".format(Locale.US, it) }.orEmpty()) }
    var e by remember(p.name) { mutableStateOf(p.easting?.let { "%.4f".format(Locale.US, it) }.orEmpty()) }
    var z by remember(p.name) { mutableStateOf(p.elevation?.let { "%.4f".format(Locale.US, it) }.orEmpty()) }
    var reason by remember(p.name) { mutableStateOf("") }
    val measured = p.source == PointSource.GNSS
    val defs = remember(library, code) { library?.let { codeAttributes(it, code) }.orEmpty() }
    val extra = attrs.keys.filter { k -> defs.none { it.name == k } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit ${p.name}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(code, { code = it }, label = { Text("Code") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters))
                defs.filter { it !is AttributeDef.Photo }.forEach { a ->
                    val v = attrs[a.name].orEmpty()
                    val problem = a.validate(v)
                    OutlinedTextField(v, { attrs = attrs + (a.name to it) }, label = { Text(a.name + if (a.required) " *" else "") },
                        singleLine = true, isError = problem != null, supportingText = problem?.let { { Text(it) } })
                }
                extra.forEach { k ->
                    OutlinedTextField(attrs[k].orEmpty(), { attrs = attrs + (k to it) }, label = { Text(k) }, singleLine = true)
                }
                if (measured) {
                    OutlinedTextField(antenna, { antenna = it }, label = { Text("Antenna height to ARP (${unit.symbol})") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                } else {
                    Text("Coordinates (${unit.symbol})", fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(n, { n = it }, label = { Text("Northing") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    OutlinedTextField(e, { e = it }, label = { Text("Easting") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    OutlinedTextField(z, { z = it }, label = { Text("Elevation") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                }
                OutlinedTextField(reason, { reason = it }, label = { Text("Reason (kept with the point) *") }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton(enabled = reason.isNotBlank(), onClick = {
                val origN = p.northing?.let { "%.4f".format(Locale.US, it) }.orEmpty()
                val origE = p.easting?.let { "%.4f".format(Locale.US, it) }.orEmpty()
                val origZ = p.elevation?.let { "%.4f".format(Locale.US, it) }.orEmpty()
                if (!measured && (n != origN || e != origE || z != origZ)) onMove(n, e, z, reason)
                if (code != p.code || attrs != p.attributes || (measured && antenna.isNotBlank())) {
                    onSave(code, attrs, if (measured) antenna else null, reason)
                } else if (measured || (n == origN && e == origE && z == origZ)) onDismiss()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
