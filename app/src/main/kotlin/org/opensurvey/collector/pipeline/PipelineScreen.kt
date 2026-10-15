// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.pipeline

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.opensurvey.collector.session.JobSession
import org.opensurvey.collector.session.PipelineSession
import org.opensurvey.core.codes.AttributeDef
import org.opensurvey.core.pipeline.CoverMethod
import org.opensurvey.core.pipeline.Direction
import org.opensurvey.core.pipeline.Ledger
import org.opensurvey.core.pipeline.LedgerSettings
import org.opensurvey.core.pipeline.MapKind
import org.opensurvey.core.pipeline.WeldIdDefault
import java.util.Locale

private enum class Section(val label: String) { TALLY("Tally"), WELDS("Weld map"), TOOLS("Pipe COGO"), SETUP("Setup"), FILES("Files & reports") }

private val OK = Color(0xFF2E7D32)
private val BAD = Color(0xFFC62828)

/**
 * Pipe Ledger: the joint tally, the weld map and the pipeline tools, for crews building and
 * as-building a pipeline. Points on the pipe are measured in Measure, where the weld number
 * fills the rest.
 */
@Composable
fun PipelineScreen(vm: PipelineViewModel) {
    val ledger by vm.ledger.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    var section by rememberSaveable { mutableStateOf(Section.TALLY) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ProjectHeader(vm, ledger)
        message?.let { m ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(m, Modifier.weight(1f))
                    TextButton(onClick = { vm.say(null) }) { Text("OK") }
                }
            }
        }
        val l = ledger ?: return@Column
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Section.entries.forEach { s -> FilterChip(selected = section == s, onClick = { section = s }, label = { Text(s.label) }) }
        }
        when (section) {
            Section.TALLY -> TallySection(vm, l)
            Section.WELDS -> WeldMapSection(vm, l)
            Section.TOOLS -> ToolsSection(vm)
            Section.SETUP -> SetupSection(vm, l)
            Section.FILES -> FilesSection(vm, l)
        }
    }
}

@Composable
private fun ProjectHeader(vm: PipelineViewModel, ledger: Ledger?) {
    val names by vm.names.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var importName by remember { mutableStateOf("") }
    val importTally = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.importTally(it, intoOpen = false, name = importName) } }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(ledger?.let { "Pipe Ledger · ${it.name}" } ?: "Pipe Ledger", fontWeight = FontWeight.SemiBold)
                    Text(
                        ledger?.progress()?.let { p ->
                            "${p.checked}/${p.joints} joints checked · ${p.pups} PUP · ${p.welds} welds, ${p.bends} bends, ${p.looseEnds} loose ends · ${p.surveyed} surveyed" +
                                (p.tallyLength?.let { " · ${"%.1f".format(Locale.US, it)} tallied" } ?: "")
                        } ?: "Tally pipe, map welds, and survey the as-built: the X-ray number fills joints and heats.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Box {
                    TextButton(onClick = { menu = true }) { Text("Pipeline") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("New pipeline…") }, onClick = { menu = false; creating = true })
                        DropdownMenuItem(text = { Text("Import tally / mill data (CSV)…") }, onClick = { menu = false; importName = "Pipeline"; importTally.launch(arrayOf("text/*", "*/*")) })
                        names.forEach { n -> DropdownMenuItem(text = { Text(n) }, onClick = { menu = false; vm.open(n) }) }
                        if (ledger != null) DropdownMenuItem(text = { Text("Close pipeline") }, onClick = { menu = false; vm.close() })
                    }
                }
            }
            if (JobSession.store.collectAsStateWithLifecycle().value == null) Text("Open a job in Measure to survey the as-built. Tally and weld mapping work without one.", style = MaterialTheme.typography.bodySmall)
        }
    }
    if (creating) {
        var name by remember { mutableStateOf("") }
        var cols by remember { mutableStateOf(org.opensurvey.core.pipeline.Tally.DEFAULT_COLUMNS.joinToString(", ")) }
        AlertDialog(
            onDismissRequest = { creating = false },
            title = { Text("New pipeline") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field("Name", name, text = true) { name = it }
                    Field("Tally columns (first is the unique joint ID)", cols, text = true) { cols = it }
                    Text("Have mill data? Use Import instead; you can add a unique ID column in a spreadsheet first.", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(onClick = { creating = false; vm.create(name, cols) }) { Text("Create") } },
            dismissButton = { TextButton(onClick = { creating = false }) { Text("Cancel") } },
        )
    }
}

// --- Tally ------------------------------------------------------------------------------

@Composable
private fun TallySection(vm: PipelineViewModel, l: Ledger) {
    val t = l.tally ?: run { Text("This pipeline has no tally yet. Import one in Files & reports, or create a new pipeline."); return }
    val e by vm.editor.collectAsStateWithLifecycle()
    val pup by vm.pup.collectAsStateWithLifecycle()
    val manifest by vm.manifest.collectAsStateWithLifecycle()
    val lib by JobSession.library.collectAsStateWithLifecycle()
    val defs = remember(lib) { PipelineSession.tallyAttributes(lib) }
    var query by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf(false) }
    var cutting by remember { mutableStateOf<String?>(null) }
    var withPosition by rememberSaveable { mutableStateOf(true) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Field("Joint ID, mill # or last digits", query, Modifier.weight(1f), text = true) { query = it }
        Button(onClick = { vm.search(query) }) { Text("Find") }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = { vm.step(false) }) { Text("Prev") }
        OutlinedButton(onClick = { vm.step(true) }) { Text("Next") }
        OutlinedButton(onClick = vm::newJoint) { Text("New joint") }
        if (e.id != null) OutlinedButton(onClick = { renaming = true }) { Text("Rename") }
        if (e.id != null) OutlinedButton(onClick = { cutting = e.id }) { Text("Cut pipe") }
    }
    if (e.matches.isNotEmpty()) {
        Text("${e.matches.size} joints match:", style = MaterialTheme.typography.bodySmall)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            e.matches.forEach { id -> OutlinedButton(onClick = { vm.select(id) }) { Text(id) } }
        }
    }
    if (e.id == null && !e.creating) {
        Text("Find a joint to check it, or tap New joint to tally one that isn't in the mill data.", style = MaterialTheme.typography.bodySmall)
        return
    }
    val joint = e.id?.let { t[it] }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                if (e.creating) "New joint" else "Joint ${e.id}" + when {
                    joint?.isPup == true -> " · PUP of ${joint.pupOf}"
                    else -> ""
                },
                fontWeight = FontWeight.SemiBold,
                color = if (joint?.checked == true) OK else if (e.creating) Color.Unspecified else BAD,
            )
            if (joint != null) Text(if (joint.checked) "Checked" else "Not checked yet", style = MaterialTheme.typography.bodySmall, color = if (joint.checked) OK else BAD)
            for (c in t.columns) {
                val def = defs[c.lowercase().filter(Char::isLetterOrDigit)]
                val v = e.values[c].orEmpty()
                val locked = c == t.spec.idColumn && !e.creating
                AttributeField(c + if (def?.required == true) " *" else "", v, def, enabled = !locked) { vm.edit(c, it) }
                def?.validate(v)?.let { Text(it, color = BAD, style = MaterialTheme.typography.bodySmall) }
            }
            if (e.diffs.isNotEmpty()) {
                Text("Differs from the manifest:", color = BAD, fontWeight = FontWeight.SemiBold)
                e.diffs.forEach { d -> Text("${d.column}: tally \"${d.tally}\", manifest \"${d.manifest}\"", style = MaterialTheme.typography.bodySmall) }
            } else if (manifest != null) Text("Matches the manifest", color = OK, style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = withPosition, onCheckedChange = { withPosition = it })
                Text("Record the receiver's position", style = MaterialTheme.typography.bodySmall)
            }
            Button(onClick = { vm.saveJoint(withPosition) }, modifier = Modifier.fillMaxWidth()) { Text(if (e.creating) "Add joint" else "Checked · next") }
        }
    }
    pup?.let { p ->
        var id by remember(p) { mutableStateOf(p.suggestedId) }
        var len by remember(p) { mutableStateOf("%.2f".format(Locale.US, p.length)) }
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Add a PUP?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${p.motherId} was shortened by ${"%.2f".format(Locale.US, p.length)}. If that piece was cut off, add it as a PUP with the mother's details.")
                    Field("PUP ID", id, text = true) { id = it }
                    Field("PUP length", len) { len = it }
                }
            },
            confirmButton = { TextButton(onClick = { vm.addPup(id, len) }) { Text("Add PUP") } },
            dismissButton = { TextButton(onClick = vm::skipPup) { Text("No, a correction") } },
        )
    }
    cutting?.let { id -> CutDialog(vm, l, id) { cutting = null } }
    if (renaming) {
        var id by remember { mutableStateOf(e.id.orEmpty()) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Rename ${e.id}") },
            text = { Field("New unique ID", id, text = true) { id = it } },
            confirmButton = { TextButton(onClick = { renaming = false; vm.renameJoint(id) }) { Text("Rename") } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } },
        )
    }
}

// --- Weld map ---------------------------------------------------------------------------

@Composable
private fun WeldMapSection(vm: PipelineViewModel, l: Ledger) {
    val f by vm.map.collectAsStateWithLifecycle()
    val lib by JobSession.library.collectAsStateWithLifecycle()
    val fields = remember(lib) { PipelineSession.weldFields(lib) }
    var cutting by remember { mutableStateOf(false) }
    LaunchedEffect(l.name) { if (f.id.isEmpty() && f.jointBack.isEmpty() && f.jointAhead.isEmpty()) vm.nextRecord() }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        MapKind.entries.forEach { k -> FilterChip(selected = f.kind == k, onClick = { vm.nextRecord(k) }, label = { Text(k.label) }) }
        Text(if (l.settings.direction == Direction.DOWNSTREAM) "Working downstream ↓" else "Working upstream ↑", style = MaterialTheme.typography.bodySmall)
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(if (f.editing != null) "Editing ${f.editing}" else "New ${f.kind.label.lowercase()}", fontWeight = FontWeight.SemiBold)
            Field(if (f.kind == MapKind.WELD) "Weld / X-ray #" else "${f.kind.label} ID", f.id, text = true) { vm.setMap(f.copy(id = it)) }
            if (f.kind == MapKind.WELD) {
                JointField("Joint behind (any order; last digits work)", f.jointBack, l, ahead = false) { vm.setMap(f.copy(jointBack = it)) }
                JointField("Joint ahead", f.jointAhead, l, ahead = true) { vm.setMap(f.copy(jointAhead = it)) }
            } else {
                JointField("Joint", f.jointAhead, l) { vm.setMap(f.copy(jointAhead = it)) }
            }
            if (f.kind == MapKind.WELD) fields.forEach { d ->
                AttributeField(d.name + if (d.required) " *" else "", f.fields[d.name].orEmpty(), d) { vm.setMap(f.copy(fields = f.fields + (d.name to it))) }
            }
            Field("Note", f.note, text = true) { vm.setMap(f.copy(note = it)) }
            if (f.warnings.isNotEmpty()) {
                f.warnings.forEach { Text("• ${it.message}", color = BAD, style = MaterialTheme.typography.bodySmall) }
                Button(onClick = { vm.storeRecord(force = true) }, modifier = Modifier.fillMaxWidth()) { Text("Store anyway") }
            } else Button(onClick = { vm.storeRecord() }, modifier = Modifier.fillMaxWidth()) { Text(if (f.editing != null) "Update" else "Add") }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (f.kind == MapKind.WELD) OutlinedButton(onClick = vm::swap) { Text("Swap joints") }
                if (f.editing != null && f.kind == MapKind.WELD) OutlinedButton(onClick = { cutting = true }) { Text("Cut out") }
                if (f.editing != null) OutlinedButton(onClick = vm::deleteRecord) { Text("Delete") }
                if (f.editing != null) OutlinedButton(onClick = { vm.nextRecord() }) { Text("New") }
            }
        }
    }
    JointDetails(vm, l, f)
    Text("Weld map in pipeline order (tap to edit)", fontWeight = FontWeight.SemiBold)
    val seq = remember(l.weldMap) { l.weldMap.sequence() }
    seq.takeLast(60).forEach { r ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { vm.loadRecord(r.id) }, enabled = !r.cutOut) {
                Text(
                    "${r.kind.label} ${r.id}: " + when (r.kind) {
                        MapKind.WELD -> "${r.jointBack} → ${r.jointAhead}"
                        else -> r.joints.joinToString()
                    } + (if (r.cutOut) " · cut out" else "") + (r.surveyedPoint?.let { " · pt $it" } ?: ""),
                    fontFamily = FontFamily.Monospace,
                    color = if (r.cutOut) Color.Gray else Color.Unspecified,
                )
            }
        }
    }
    if (cutting) {
        var reason by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { cutting = false },
            title = { Text("Cut out ${f.editing}?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("The weld stays in the record as cut out. Its joints carry over to the replacement weld.")
                    Field("Reason (e.g. failed X-ray)", reason, text = true) { reason = it }
                }
            },
            confirmButton = { TextButton(onClick = { cutting = false; vm.cutOut(reason) }) { Text("Cut out") } },
            dismissButton = { TextButton(onClick = { cutting = false }) { Text("Cancel") } },
        )
    }
}

/** The tally details of the joints on the record being entered. */
@Composable
private fun JointDetails(vm: PipelineViewModel, l: Ledger, f: MapForm) {
    val t = l.tally ?: return
    var cutting by remember { mutableStateOf<String?>(null) }
    val js = listOf(f.jointBack, f.jointAhead).filter { it.isNotBlank() }.mapNotNull { id -> t[id]?.let { t.id(it) to it } }
    if (js.isEmpty()) return
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            js.forEach { (id, j) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        id + (j.pupOf?.let { " (PUP of $it)" } ?: "") + (if (!j.checked) " (not checked)" else ""),
                        Modifier.weight(1f), fontWeight = FontWeight.SemiBold, color = if (j.checked) Color.Unspecified else BAD,
                    )
                    TextButton(onClick = { cutting = id }) { Text("Cut…") }
                }
                Text(
                    t.columns.filter { it != t.spec.idColumn }.mapNotNull { c -> j[c]?.let { "$c $it" } }.joinToString(" · ") +
                        (j.originalLength?.takeIf { j.pupOf == null }?.let { " · was ${"%.2f".format(Locale.US, it)} before cutting" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
    cutting?.let { id -> CutDialog(vm, l, id) { cutting = null } }
}

/**
 * Cut pipe off a joint: by the length cut off or the new length. The piece cut off becomes a
 * PUP named with the next "-A, -B, -C" letter (editable), or is scrapped.
 */
@Composable
private fun CutDialog(vm: PipelineViewModel, l: Ledger, id: String, onDone: () -> Unit) {
    val t = l.tally ?: return
    val j = t[id] ?: return
    val len = t.length(j)
    var cut by remember(id) { mutableStateOf("") }
    var newLen by remember(id) { mutableStateOf("") }
    var keep by remember(id) { mutableStateOf(true) }
    var pupId by remember(id) { mutableStateOf(vm.nextPupId(id)) }
    val cutValue = cut.toDoubleOrNull() ?: newLen.toDoubleOrNull()?.let { n -> len?.let { it - n } }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Cut pipe: ${t.id(j)}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Length now ${len?.let { "%.2f".format(Locale.US, it) } ?: "unknown"}" + (j.originalLength?.takeIf { j.pupOf == null }?.let { ", ${"%.2f".format(Locale.US, it)} in the manifest" } ?: ""))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field("Cut off", cut, Modifier.weight(1f)) { cut = it; if (it.isNotBlank()) newLen = "" }
                    Field("or new length", newLen, Modifier.weight(1f)) { newLen = it; if (it.isNotBlank()) cut = "" }
                }
                if (cutValue != null && len != null) Text(
                    "${t.id(j)} becomes ${"%.2f".format(Locale.US, len - cutValue)}; ${if (keep) "$pupId is ${"%.2f".format(Locale.US, cutValue)}" else "${"%.2f".format(Locale.US, cutValue)} scrapped"}",
                    color = if (cutValue <= 0 || cutValue >= len) BAD else OK, style = MaterialTheme.typography.bodySmall,
                )
                Check("Keep the cut piece as a PUP", keep) { keep = it }
                if (keep) Field("PUP joint #", pupId, text = true) { pupId = it }
                Text("The PUP takes this joint's heat, size, wall, grade and coating. The shortened joint keeps its welds.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { vm.cutJoint(t.id(j), cut, newLen, keep, pupId); onDone() }) { Text("Cut") } },
        dismissButton = { TextButton(onClick = onDone) { Text("Cancel") } },
    )
}

@Composable
private fun JointField(label: String, value: String, l: Ledger, ahead: Boolean? = null, onChange: (String) -> Unit) {
    val match = remember(value, l) { if (value.isBlank()) null else l.resolveJoint(value, ahead) }
    Column {
        Field(label, value, text = true, onChange = onChange)
        when (match) {
            null -> Unit
            is Ledger.JointMatch.Found -> if (match.id.equals(value.trim(), true)) {
                val j = l.tally?.get(match.id)
                Text("In the tally" + (j?.pupOf?.let { " · PUP of $it" } ?: ""), color = OK, style = MaterialTheme.typography.bodySmall)
            } else TextButton(onClick = { onChange(match.id) }) { Text("→ ${match.id}") }
            is Ledger.JointMatch.Several -> Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                match.ids.take(8).forEach { id -> TextButton(onClick = { onChange(id) }) { Text(id) } }
            }
            Ledger.JointMatch.None -> Text("Not in the tally", color = BAD, style = MaterialTheme.typography.bodySmall)
        }
    }
}

// --- Pipe COGO --------------------------------------------------------------------------

@Composable
private fun ToolsSection(vm: PipelineViewModel) {
    val result by vm.toolResult.collectAsStateWithLifecycle()
    val points by JobSession.points.collectAsStateWithLifecycle()
    var tool by rememberSaveable { mutableIntStateOf(0) }
    val tools = listOf("Deflection", "Crossing", "Averaged laser", "Corridor surface")
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        tools.forEachIndexed { i, n -> FilterChip(selected = tool == i, onClick = { tool = i }, label = { Text(n) }) }
    }
    when (tool) {
        0 -> {
            var a by remember { mutableStateOf("") }; var b by remember { mutableStateOf("") }; var c by remember { mutableStateOf("") }
            Text("Horizontal, vertical and true deflection at the middle point (e.g. three welds).", style = MaterialTheme.typography.bodySmall)
            org.opensurvey.collector.ui.PointPicker("First point", a, points) { a = it }
            org.opensurvey.collector.ui.PointPicker("Middle point", b, points) { b = it }
            org.opensurvey.collector.ui.PointPicker("Third point", c, points) { c = it }
            Button(onClick = { vm.deflection(a, b, c) }, modifier = Modifier.fillMaxWidth()) { Text("Compute") }
        }
        1 -> {
            var a by remember { mutableStateOf("") }; var b by remember { mutableStateOf("") }
            var c by remember { mutableStateOf("") }; var d by remember { mutableStateOf("") }
            var dia by remember { mutableStateOf("") }; var name by remember { mutableStateOf("") }; var code by remember { mutableStateOf("XPL") }
            Text("Angle and vertical clearance where a road, line or cable crosses the pipe. Shots on both are taken as their tops.", style = MaterialTheme.typography.bodySmall)
            org.opensurvey.collector.ui.PointPicker("Pipe point (upstream)", a, points) { a = it }
            org.opensurvey.collector.ui.PointPicker("Pipe point (downstream)", b, points) { b = it }
            org.opensurvey.collector.ui.PointPicker("Crossing point 1", c, points) { c = it }
            org.opensurvey.collector.ui.PointPicker("Crossing point 2", d, points) { d = it }
            Field("Diameter of the upper one (optional)", dia) { dia = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field("Store crossing as (optional)", name, Modifier.weight(1f), text = true) { name = it }
                Field("Code", code, Modifier.weight(1f), text = true) { code = it }
            }
            Button(onClick = { vm.crossing(a, b, c, d, dia, name, code) }, modifier = Modifier.fillMaxWidth()) { Text("Compute") }
        }
        2 -> {
            var names by remember { mutableStateOf("") }; var name by remember { mutableStateOf("") }; var code by remember { mutableStateOf("") }
            Text("Average two or more laser offset shots to the same target from different places.", style = MaterialTheme.typography.bodySmall)
            Field("Laser points (comma separated)", names, text = true) { names = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field("Store as (optional)", name, Modifier.weight(1f), text = true) { name = it }
                Field("Code", code, Modifier.weight(1f), text = true) { code = it }
            }
            Button(onClick = { vm.averaged(names, name, code) }, modifier = Modifier.fillMaxWidth()) { Text("Compute") }
        }
        else -> {
            var names by remember { mutableStateOf("") }; var left by remember { mutableStateOf("15") }; var right by remember { mutableStateOf("15") }
            var start by remember { mutableStateOf("") }; var code by remember { mutableStateOf("NG") }
            Text("Copies ground shots along the route out to the corridor edges at the same elevation, for a cover surface.", style = MaterialTheme.typography.bodySmall)
            Field("Route ground shots in order (comma separated)", names, text = true) { names = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field("Left width", left, Modifier.weight(1f)) { left = it }
                Field("Right width", right, Modifier.weight(1f)) { right = it }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field("First new point", start, Modifier.weight(1f), text = true) { start = it }
                Field("Code", code, Modifier.weight(1f), text = true) { code = it }
            }
            Button(onClick = { vm.corridor(names, left, right, start, code) }, modifier = Modifier.fillMaxWidth()) { Text("Create points") }
        }
    }
    result?.let { Card(Modifier.fillMaxWidth()) { Text(it, Modifier.padding(12.dp), fontFamily = FontFamily.Monospace) } }
}

// --- Setup ------------------------------------------------------------------------------

@Composable
private fun SetupSection(vm: PipelineViewModel, l: Ledger) {
    val s = l.settings
    val design by JobSession.design.collectAsStateWithLifecycle()
    val alignment by PipelineSession.alignmentName.collectAsStateWithLifecycle()
    val cols = l.tally?.columns.orEmpty()
    var spec by remember(l.name) { mutableStateOf(l.tally?.spec) }
    var dir by remember(l.name) { mutableStateOf(s.direction) }
    var idDef by remember(l.name) { mutableStateOf(s.weldIdDefault) }
    var nextFromTally by remember(l.name) { mutableStateOf(s.nextJointFromTally) }
    var warnTally by remember(l.name) { mutableStateOf(s.warnJointNotInTally) }
    var tol by remember(l.name) { mutableStateOf(s.jointLengthTolerance.toString()) }
    var pup by remember(l.name) { mutableStateOf(s.minPupLength.toString()) }
    var cover by remember(l.name) { mutableStateOf(s.coverMethod) }
    var ground by remember(l.name) { mutableStateOf(s.groundCode) }
    var maxGround by remember(l.name) { mutableStateOf(s.maxGroundDistance.toString()) }
    var minCover by remember(l.name) { mutableStateOf(s.minimumCover?.toString().orEmpty()) }
    var byStation by remember(l.name) { mutableStateOf(s.minimumCoverByStation.joinToString("\n") { "${it.first},${it.second}" }) }
    var left by remember(l.name) { mutableStateOf(s.corridorLeft?.toString().orEmpty()) }
    var right by remember(l.name) { mutableStateOf(s.corridorRight?.toString().orEmpty()) }
    var topOffset by remember(l.name) { mutableStateOf(s.shotsToTopOfPipe.toString()) }
    var align by remember(l.name) { mutableStateOf(alignment) }

    Text("Tally columns", fontWeight = FontWeight.SemiBold)
    spec?.let { sp ->
        Choose("Unique joint ID", sp.idColumn, cols) { spec = sp.copy(idColumn = it!!) }
        Choose("Mill / pipe number", sp.pipeNumberColumn, cols, allowNone = true) { spec = sp.copy(pipeNumberColumn = it) }
        Choose("Joint length", sp.lengthColumn, cols, allowNone = true) { spec = sp.copy(lengthColumn = it) }
        Choose("Heat number", sp.heatColumn, cols, allowNone = true) { spec = sp.copy(heatColumn = it) }
    }
    Field("Minimum PUP length", pup) { pup = it }
    HorizontalDivider()
    Text("Weld mapping", fontWeight = FontWeight.SemiBold)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Direction.entries.forEach { d -> FilterChip(selected = dir == d, onClick = { dir = d }, label = { Text(d.name.lowercase().replaceFirstChar { it.uppercase() }) }) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        WeldIdDefault.entries.forEach { d -> FilterChip(selected = idDef == d, onClick = { idDef = d }, label = { Text(d.name.lowercase().replaceFirstChar { it.uppercase() }) }) }
    }
    Check("Offer the next joint in the tally (only if pipe is laid in tally order)", nextFromTally) { nextFromTally = it }
    Check("Warn when a joint isn't in the tally", warnTally) { warnTally = it }
    HorizontalDivider()
    Text("As-built checks", fontWeight = FontWeight.SemiBold)
    Field("Joint length tolerance (measured vs tally)", tol) { tol = it }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        CoverMethod.entries.forEach { m -> FilterChip(selected = cover == m, onClick = { cover = m }, label = { Text(m.label) }) }
    }
    if (cover == CoverMethod.LAST_GROUND || cover == CoverMethod.CLOSEST_GROUND) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("Ground shot code", ground, Modifier.weight(1f), text = true) { ground = it }
            Field("Max distance to it", maxGround, Modifier.weight(1f)) { maxGround = it }
        }
    }
    if (cover == CoverMethod.SURFACE && design.surfaces.isEmpty()) Text("Import a LandXML surface in Measure → Files first.", color = BAD, style = MaterialTheme.typography.bodySmall)
    Field("Shots are this far below top of pipe (0 = on top)", topOffset) { topOffset = it }
    Field("Minimum cover", minCover) { minCover = it }
    Field("Minimum cover by station (\"station,minimum\" per line)", byStation, text = true) { byStation = it }
    Text("Alignment (stations, offsets, corridor, profile cover)", fontWeight = FontWeight.SemiBold)
    if (design.alignments.isEmpty()) Text("No alignment in this job. Import a LandXML design in Measure → Files.", style = MaterialTheme.typography.bodySmall)
    else Choose("Alignment", align, design.alignments.map { it.name }, allowNone = true) { align = it }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Field("Corridor left", left, Modifier.weight(1f)) { left = it }
        Field("Corridor right", right, Modifier.weight(1f)) { right = it }
    }
    Button(
        onClick = {
            val table = byStation.lines().mapNotNull { line ->
                val p = line.split(',', ';', ' ', '\t').filter { it.isNotBlank() }
                p.getOrNull(0)?.toDoubleOrNull()?.let { a -> p.getOrNull(1)?.toDoubleOrNull()?.let { b -> a to b } }
            }.sortedBy { it.first }
            vm.saveSettings(
                LedgerSettings(
                    direction = dir, weldIdDefault = idDef, nextJointFromTally = nextFromTally, warnJointNotInTally = warnTally,
                    jointLengthTolerance = tol.toDoubleOrNull() ?: s.jointLengthTolerance, minPupLength = pup.toDoubleOrNull() ?: s.minPupLength,
                    coverMethod = cover, groundCode = ground.trim(), maxGroundDistance = maxGround.toDoubleOrNull() ?: s.maxGroundDistance,
                    minimumCover = minCover.toDoubleOrNull(), minimumCoverByStation = table,
                    corridorLeft = left.toDoubleOrNull(), corridorRight = right.toDoubleOrNull(), shotsToTopOfPipe = topOffset.toDoubleOrNull() ?: 0.0,
                ),
                spec, align,
            )
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Save settings") }
    Text("Lengths are in the job's unit. The tolerance default 0.2 suits metres; use about 0.66 for feet.", style = MaterialTheme.typography.bodySmall)
}

// --- Files ------------------------------------------------------------------------------

@Composable
private fun FilesSection(vm: PipelineViewModel, l: Ledger) {
    var pending by remember { mutableStateOf<PipelineViewModel.Output?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri -> val o = pending; if (uri != null && o != null) vm.write(uri, o) }
    val replaceTally = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.importTally(it, intoOpen = true, name = l.name) } }
    val manifest = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::importManifest) }
    var crewTally by remember { mutableStateOf<android.net.Uri?>(null) }
    val pickCrewMap = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> vm.merge(crewTally, uri); crewTally = null }
    val pickCrewTally = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> crewTally = uri; pickCrewMap.launch(arrayOf("text/*", "*/*")) }

    Text("Reports and exports", fontWeight = FontWeight.SemiBold)
    PipelineViewModel.Output.entries.forEach { o ->
        OutlinedButton(onClick = { pending = o; save.launch("${l.name}-${o.suffix}") }, modifier = Modifier.fillMaxWidth()) { Text(o.label) }
    }
    HorizontalDivider()
    Text("Tally and mill data", fontWeight = FontWeight.SemiBold)
    OutlinedButton(onClick = { replaceTally.launch(arrayOf("text/*", "*/*")) }, modifier = Modifier.fillMaxWidth()) { Text("Replace the tally from a CSV…") }
    OutlinedButton(onClick = { manifest.launch(arrayOf("text/*", "*/*")) }, modifier = Modifier.fillMaxWidth()) { Text("Load the mill manifest to check against…") }
    HorizontalDivider()
    Text("Crews", fontWeight = FontWeight.SemiBold)
    Text(
        "Each crew exports its tally and weld map at the end of the day. Merge them here (the later change to a joint or weld wins; checks, surveys and cut-outs are never lost), then share the merged files back.",
        style = MaterialTheme.typography.bodySmall,
    )
    OutlinedButton(onClick = { pickCrewTally.launch(arrayOf("text/*", "*/*")) }, modifier = Modifier.fillMaxWidth()) { Text("Merge a crew's tally, then weld map…") }
    Text("Cancel either picker to merge only the other file.", style = MaterialTheme.typography.bodySmall)
}

// --- Small fields -----------------------------------------------------------------------

@Composable
private fun Field(label: String, value: String, modifier: Modifier = Modifier.fillMaxWidth(), text: Boolean = false, enabled: Boolean = true, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange, modifier, enabled = enabled, singleLine = true, label = { Text(label) },
        keyboardOptions = if (text) KeyboardOptions(capitalization = KeyboardCapitalization.Characters) else KeyboardOptions(keyboardType = KeyboardType.Decimal),
    )
}

/** A field shaped by its library attribute: a pick list, a number or text. */
@Composable
private fun AttributeField(label: String, value: String, def: AttributeDef?, enabled: Boolean = true, onChange: (String) -> Unit) {
    when (def) {
        is AttributeDef.Choice -> {
            var open by remember { mutableStateOf(false) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(value, onChange, Modifier.weight(1f), enabled = enabled && def.allowOther, singleLine = true, label = { Text(label) })
                Box {
                    TextButton(onClick = { open = true }, enabled = enabled) { Text("▾") }
                    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                        def.options.forEach { o -> DropdownMenuItem(text = { Text(o) }, onClick = { open = false; onChange(o) }) }
                    }
                }
            }
        }
        is AttributeDef.Number -> Field(label, value, enabled = enabled, onChange = onChange)
        else -> Field(label, value, text = true, enabled = enabled, onChange = onChange)
    }
}

@Composable
private fun Choose(label: String, value: String?, options: List<String>, allowNone: Boolean = false, onPick: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("$label: ", style = MaterialTheme.typography.bodyMedium)
        Box {
            TextButton(onClick = { open = true }) { Text(value ?: "(none)") }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                if (allowNone) DropdownMenuItem(text = { Text("(none)") }, onClick = { open = false; onPick(null) })
                options.forEach { o -> DropdownMenuItem(text = { Text(o) }, onClick = { open = false; onPick(o) }) }
            }
        }
    }
}

@Composable
private fun Check(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(label)
    }
}
