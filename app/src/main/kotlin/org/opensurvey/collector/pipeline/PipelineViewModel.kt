// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.pipeline

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.opensurvey.collector.session.JobSession
import org.opensurvey.collector.session.PipelineProjects
import org.opensurvey.collector.session.PipelineSession
import org.opensurvey.core.cogo.Coord
import org.opensurvey.core.pipeline.AsBuiltRow
import org.opensurvey.core.pipeline.Direction
import org.opensurvey.core.pipeline.Ledger
import org.opensurvey.core.pipeline.LedgerReports
import org.opensurvey.core.pipeline.LedgerSettings
import org.opensurvey.core.pipeline.Links
import org.opensurvey.core.pipeline.ManifestDiff
import org.opensurvey.core.pipeline.MapKind
import org.opensurvey.core.pipeline.MapProblem
import org.opensurvey.core.pipeline.MapRecord
import org.opensurvey.core.pipeline.Merge
import org.opensurvey.core.pipeline.PipeCogo
import org.opensurvey.core.pipeline.PupSuggestion
import org.opensurvey.core.pipeline.Tally
import org.opensurvey.core.pipeline.TallyColumns
import org.opensurvey.core.pipeline.WeldMap
import org.opensurvey.core.survey.PointNames
import org.opensurvey.core.survey.PointSource
import org.opensurvey.core.survey.StoreResult
import java.time.Instant
import java.util.Locale

/** The joint being checked or created on the tally screen. */
data class JointEditor(
    /** The joint's ID in the tally, or null while creating a new one. */
    val id: String? = null,
    val values: Map<String, String> = emptyMap(),
    val creating: Boolean = false,
    /** Differences from the mill manifest, shown before saving. */
    val diffs: List<ManifestDiff> = emptyList(),
    /** Joints matching the last search, when more than one did. */
    val matches: List<String> = emptyList(),
)

/** The weld-map record being entered. */
data class MapForm(
    val kind: MapKind = MapKind.WELD,
    val id: String = "",
    val jointBack: String = "",
    val jointAhead: String = "",
    val fields: Map<String, String> = emptyMap(),
    val note: String = "",
    /** Editing this stored record (its ID), or null for a new one. */
    val editing: String? = null,
    /** Warnings waiting for "Store anyway". */
    val warnings: List<MapProblem> = emptyList(),
)

class PipelineViewModel(app: Application) : AndroidViewModel(app) {
    private val projects = PipelineProjects(app)
    val ledger: StateFlow<Ledger?> = PipelineSession.ledger.asStateFlow()

    private val _names = MutableStateFlow(projects.list())
    val names: StateFlow<List<String>> = _names.asStateFlow()
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()
    private val _manifest = MutableStateFlow<Tally?>(null)
    val manifest: StateFlow<Tally?> = _manifest.asStateFlow()
    private val _editor = MutableStateFlow(JointEditor())
    val editor: StateFlow<JointEditor> = _editor.asStateFlow()
    private val _pup = MutableStateFlow<PupSuggestion?>(null)
    val pup: StateFlow<PupSuggestion?> = _pup.asStateFlow()
    private val _map = MutableStateFlow(MapForm())
    val map: StateFlow<MapForm> = _map.asStateFlow()
    private val _tool = MutableStateFlow<String?>(null)
    val toolResult: StateFlow<String?> = _tool.asStateFlow()

    init {
        viewModelScope.launch { PipelineSession.ledger.value?.name?.let { _manifest.value = runCatching { projects.manifest(it) }.getOrNull() } }
    }

    fun say(m: String?) { _message.value = m }

    private fun update(l: Ledger) {
        PipelineSession.ledger.value = l
        viewModelScope.launch {
            runCatching { projects.save(l, PipelineSession.alignmentName.value) }.onFailure { say("NOT SAVED: ${it.message}") }
        }
    }

    // --- Projects ----------------------------------------------------------------------

    fun open(name: String) = viewModelScope.launch {
        val l = runCatching { projects.load(name) }.getOrElse { return@launch say("Could not open $name: ${it.message}") }
        PipelineSession.ledger.value = l
        PipelineSession.alignmentName.value = projects.alignmentName(name)
        _manifest.value = runCatching { projects.manifest(name) }.getOrNull()
        JobSession.store.value?.putSetting(PipelineProjects.KEY_PROJECT, l.name)
        _editor.value = JointEditor()
        _map.value = MapForm()
        val lib = JobSession.library.value
        val hint = if (PipelineSession.weldFields(lib).isEmpty() && lib?.codes?.none { c -> Links.detect(c.attributes.map { it.name }).weldId.isNotEmpty() } != false) {
            ". Tip: choose the OpenSurvey Pipeline library in Measure → Library for WELD and the other as-built codes."
        } else ""
        say("Opened ${l.name}: ${l.tally?.joints?.size ?: 0} joints, ${l.weldMap.active.size} weld-map records$hint")
    }

    fun close() {
        PipelineSession.ledger.value = null
        JobSession.store.value?.let { s -> viewModelScope.launch { s.putSetting(PipelineProjects.KEY_PROJECT, "") } }
    }

    /** A new project with an empty tally (columns one per line or comma separated; the first is the joint ID). */
    fun create(name: String, columns: String) = viewModelScope.launch {
        val n = name.trim().ifEmpty { return@launch say("Name the pipeline") }
        if (org.opensurvey.collector.session.Libraries.safe(n) in projects.list()) return@launch say("$n already exists")
        val cols = columns.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { Tally.DEFAULT_COLUMNS }
        val l = Ledger(org.opensurvey.collector.session.Libraries.safe(n), Tally.empty(cols))
        projects.save(l)
        _names.value = projects.list()
        open(l.name)
    }

    /** A tally or mill data CSV as a new project (or replacing the open project's tally). */
    fun importTally(uri: Uri, intoOpen: Boolean, name: String) = viewModelScope.launch {
        val text = runCatching { projects.readText(uri) }.getOrElse { return@launch say(it.message) }
        val current = PipelineSession.ledger.value
        val (t, warnings) = runCatching { Tally.fromCsv(text, minPupLength = current?.settings?.minPupLength ?: 1.0, keepBlankIds = false) }
            .getOrElse { return@launch say("Tally not read: ${it.message}") }
        if (t.joints.isEmpty()) return@launch say("No joints with an ID in that file. If it's mill data without unique IDs, import it as the manifest.")
        val l = if (intoOpen && current != null) current.copy(tally = t) else Ledger(org.opensurvey.collector.session.Libraries.safe(name.ifBlank { "Pipeline" }), t)
        projects.save(l)
        _names.value = projects.list()
        open(l.name).join()
        say("${t.joints.size} joints read, ID column \"${t.spec.idColumn}\"" + if (warnings.isNotEmpty()) ". ${warnings.size} row(s) skipped: ${warnings.take(3).joinToString("; ")}" else "")
    }

    fun importManifest(uri: Uri) = viewModelScope.launch {
        val l = PipelineSession.ledger.value ?: return@launch say("Open a pipeline first")
        val text = runCatching { projects.readText(uri) }.getOrElse { return@launch say(it.message) }
        val m = runCatching { Tally.fromCsv(text, keepBlankIds = true).first }.getOrElse { return@launch say("Manifest not read: ${it.message}") }
        projects.saveManifest(l.name, text)
        _manifest.value = m
        say("Manifest: ${m.joints.size} joints. New and checked joints are compared with it.")
    }

    // --- Tally -------------------------------------------------------------------------

    /** Finds by unique ID, mill number or last digits; one match opens it, several are listed. */
    fun search(text: String) {
        val t = PipelineSession.ledger.value?.tally ?: return say("Load a tally first")
        val found = t.search(text)
        when (found.size) {
            0 -> say("No joint matches \"$text\"")
            1 -> select(t.id(found[0]))
            else -> _editor.value = _editor.value.copy(matches = found.take(50).map(t::id))
        }
    }

    fun select(id: String) {
        val t = PipelineSession.ledger.value?.tally ?: return
        val j = t[id] ?: return say("Joint $id isn't in the tally")
        _editor.value = JointEditor(t.id(j), j.values, creating = false, diffs = diffs(t, j.values))
    }

    fun step(forward: Boolean) {
        val t = PipelineSession.ledger.value?.tally ?: return
        val cur = _editor.value.id
        val j = if (cur == null) (if (forward) t.joints.firstOrNull() else t.joints.lastOrNull()) else if (forward) t.after(cur) else t.before(cur)
        j?.let { select(t.id(it)) } ?: say(if (forward) "That's the last joint" else "That's the first joint")
    }

    /** A blank joint: the unique ID steps on from the last one; size, wall, grade, coating… carry over. */
    fun newJoint() {
        val t = PipelineSession.ledger.value?.tally ?: return say("Load or create a tally first")
        val prev = _editor.value.values.takeIf { it.isNotEmpty() } ?: t.joints.lastOrNull()?.values.orEmpty()
        val keep = t.columns - setOfNotNull(t.spec.idColumn, t.spec.pipeNumberColumn, t.spec.heatColumn, t.spec.lengthColumn) - t.columns.filter { it.contains("comment", true) || it.contains("note", true) }.toSet()
        val lastId = t.joints.lastOrNull()?.let(t::id).orEmpty()
        val nextId = WeldMap.step(lastId, 1).takeIf { it.isNotEmpty() && it !in t }.orEmpty()
        _editor.value = JointEditor(null, prev.filterKeys { it in keep } + (t.spec.idColumn to nextId), creating = true)
    }

    fun edit(column: String, value: String) {
        val t = PipelineSession.ledger.value?.tally
        val v = _editor.value.values + (column to value)
        _editor.value = _editor.value.copy(values = v, diffs = t?.let { diffs(it, v) }.orEmpty())
    }

    private fun diffs(t: Tally, values: Map<String, String>): List<ManifestDiff> {
        val m = _manifest.value ?: return emptyList()
        return t.compare(org.opensurvey.core.pipeline.Joint(values), m)
    }

    /** Stores the joint (new or edited), marks it checked, optionally with the receiver's position; then moves to the next. */
    fun saveJoint(recordPosition: Boolean) {
        val l = PipelineSession.ledger.value ?: return
        val t = l.tally ?: return
        val e = _editor.value
        val fix = if (recordPosition) PipelineSession.currentFix() else org.opensurvey.core.pipeline.Fix(Instant.now())
        try {
            if (e.creating) {
                val nt = t.add(e.values, fix)
                update(l.copy(tally = nt))
                say("Joint ${e.values[t.spec.idColumn]} added")
                newJoint()
            } else {
                val id = e.id ?: return
                val u = t.update(id, e.values, fix)
                update(l.copy(tally = u.tally))
                if (u.pup != null) _pup.value = u.pup
                else { say("Joint $id checked"); step(true) }
            }
        } catch (x: IllegalArgumentException) {
            say(x.message)
        }
    }

    fun addPup(id: String, length: String) {
        val p = _pup.value ?: return
        val l = PipelineSession.ledger.value ?: return
        val len = length.trim().toDoubleOrNull() ?: return say("Enter the PUP length")
        try {
            update(l.copy(tally = l.tally!!.addPup(p.motherId, id.trim(), len, PipelineSession.currentFix())))
            _pup.value = null
            say("PUP ${id.trim()} added from ${p.motherId}")
            step(true)
        } catch (x: IllegalArgumentException) { say(x.message) }
    }

    fun skipPup() { _pup.value = null; step(true) }

    /** The PUP name a cut on [id] would get: 220 → 220-A, then 220-B… */
    fun nextPupId(id: String): String = PipelineSession.ledger.value?.tally?.nextPupId(id).orEmpty()

    /**
     * Cuts pipe off a joint (a tie-in, a fit-up): shortened by [cutLength], or to [newLength];
     * the piece cut off becomes a PUP ([pupId], "-A, -B, -C") with the joint's details unless scrapped.
     */
    fun cutJoint(id: String, cutLength: String, newLength: String, keepPup: Boolean, pupId: String) {
        val l = PipelineSession.ledger.value ?: return
        val t = l.tally ?: return say("Load a tally first")
        val j = t[id] ?: return say("Joint $id isn't in the tally")
        val len = t.length(j) ?: return say("Joint $id has no length")
        val cut = cutLength.trim().toDoubleOrNull() ?: newLength.trim().toDoubleOrNull()?.let { len - it } ?: return say("Enter the length cut off or the new length")
        try {
            val (nl, r) = l.cut(t.id(j), cut, keepPup, pupId, PipelineSession.currentFix())
            update(nl)
            if (_editor.value.id?.equals(r.jointId, true) == true) select(r.jointId)
            say(
                "${r.jointId} cut to ${"%.2f".format(Locale.US, r.newLength)} (was ${"%.2f".format(Locale.US, len)})" +
                    (r.pupId?.let { ". PUP $it, ${"%.2f".format(Locale.US, r.cutLength)} long, added to the tally" } ?: ". The ${"%.2f".format(Locale.US, r.cutLength)} cut off was scrapped"),
            )
        } catch (x: IllegalArgumentException) { say(x.message) }
    }

    fun renameJoint(newId: String) {
        val l = PipelineSession.ledger.value ?: return
        val id = _editor.value.id ?: return
        try {
            update(l.renameJoint(id, newId))
            select(newId.trim())
            say("Joint $id renamed ${newId.trim()}; weld-map records updated")
        } catch (x: IllegalArgumentException) { say(x.message) }
    }

    // --- Weld map ----------------------------------------------------------------------

    fun setMap(f: MapForm) { _map.value = f.copy(warnings = emptyList()) }

    /** Starts the next record from the last one, the way the crew is working. */
    fun nextRecord(kind: MapKind = _map.value.kind) {
        val l = PipelineSession.ledger.value ?: return
        val last = l.weldMap.records.lastOrNull { !it.cutOut && it.kind == MapKind.WELD }
        val d = l.weldMap.nextDefaults(last, l.settings.direction, l.settings.weldIdDefault, l.tally, l.settings.nextJointFromTally)
        val carried = _map.value.fields.filterKeys { k -> !k.contains("date", true) }
        _map.value = when (kind) {
            MapKind.WELD -> MapForm(kind, d.id, d.jointBack.orEmpty(), d.jointAhead.orEmpty(), carried + today())
            else -> MapForm(kind, "", "", if (l.settings.direction == Direction.DOWNSTREAM) d.jointBack.orEmpty() else d.jointAhead.orEmpty(), today())
        }
    }

    private fun today(): Map<String, String> {
        val lib = JobSession.library.value
        val dateField = PipelineSession.weldFields(lib).firstOrNull { it is org.opensurvey.core.codes.AttributeDef.Date }?.name ?: return emptyMap()
        return mapOf(dateField to java.time.LocalDate.now().toString())
    }

    fun loadRecord(id: String) {
        val r = PipelineSession.ledger.value?.weldMap?.get(id) ?: return say("$id isn't in the weld map")
        _map.value = MapForm(r.kind, r.id, r.jointBack.orEmpty(), r.jointAhead.orEmpty(), r.fields, r.note, editing = r.id)
    }

    /** Stores the record. Warnings (joint not in tally, joint reused) ask once; [force] stores anyway. */
    fun storeRecord(force: Boolean = false) {
        val l = PipelineSession.ledger.value ?: return say("Open a pipeline first")
        var f = _map.value
        // Joints go in out of order: resolve what was typed (full ID, mill number or last digits).
        fun resolve(text: String, ahead: Boolean?): String? {
            if (text.isBlank()) return text
            return when (val m = l.resolveJoint(text, ahead)) {
                is Ledger.JointMatch.Found -> m.id
                is Ledger.JointMatch.Several -> { say("\"${text.trim()}\" matches ${m.ids.take(6).joinToString()}: type more of it"); null }
                Ledger.JointMatch.None -> text
            }
        }
        val back = if (f.kind == MapKind.WELD) resolve(f.jointBack, ahead = false) ?: return else f.jointBack
        val ahead = resolve(f.jointAhead, ahead = if (f.kind == MapKind.WELD) true else null) ?: return
        f = f.copy(jointBack = back, jointAhead = ahead)
        _map.value = f
        val r = MapRecord(
            f.kind, f.id.trim(),
            jointBack = f.jointBack.trim().takeIf { it.isNotEmpty() && f.kind == MapKind.WELD },
            jointAhead = f.jointAhead.trim().ifEmpty { null },
            fields = f.fields.filterValues { it.isNotBlank() }, note = f.note,
            fix = PipelineSession.currentFix(),
            surveyedPoint = f.editing?.let { l.weldMap[it]?.surveyedPoint },
        )
        val problems = l.weldMap.validate(r, l.tally.takeIf { l.settings.warnJointNotInTally }, f.editing)
        problems.firstOrNull { it.blocking }?.let { return say(it.message) }
        if (problems.isNotEmpty() && !force) { _map.value = f.copy(warnings = problems); return }
        val m = l.weldMap.put(r, l.tally, f.editing)
        update(l.copy(weldMap = m))
        say("${r.kind.label} ${r.id} stored")
        nextRecord(f.kind)
    }

    fun swap() { _map.value = _map.value.let { it.copy(jointBack = it.jointAhead, jointAhead = it.jointBack) } }

    fun deleteRecord() {
        val l = PipelineSession.ledger.value ?: return
        val id = _map.value.editing ?: return
        update(l.copy(weldMap = l.weldMap.delete(id)))
        say("$id deleted")
        nextRecord()
    }

    /** Keeps the weld in the record as cut out, and starts its replacement on the same joints. */
    fun cutOut(reason: String) {
        val l = PipelineSession.ledger.value ?: return
        val f = _map.value
        val id = f.editing ?: return
        update(l.copy(weldMap = l.weldMap.cutOut(id, reason)))
        _map.value = MapForm(MapKind.WELD, "", f.jointBack, f.jointAhead, f.fields - f.fields.keys.filter { it.contains("x-ray", true) || it.contains("xray", true) }.toSet() + today())
        say("$id cut out. Enter the replacement weld's number.")
    }

    // --- Settings ----------------------------------------------------------------------

    fun saveSettings(s: LedgerSettings, columns: TallyColumns?, alignment: String?) {
        val l = PipelineSession.ledger.value ?: return
        PipelineSession.alignmentName.value = alignment
        val t = l.tally?.let { if (columns != null && columns.idColumn in it.columns) it.copy(spec = columns, minPupLength = s.minPupLength) else it.copy(minPupLength = s.minPupLength) }
        val nl = l.copy(tally = t, settings = s)
        PipelineSession.ledger.value = nl
        viewModelScope.launch { runCatching { projects.save(nl, alignment) }.onSuccess { say("Settings saved") }.onFailure { say("NOT SAVED: ${it.message}") } }
    }

    // --- Files and reports -------------------------------------------------------------

    enum class Output(val label: String, val mime: String, val suffix: String) {
        TALLY_CSV("Tally (CSV)", "text/csv", "tally.csv"),
        MAP_CSV("Weld map (CSV)", "text/csv", "weldmap.csv"),
        TALLY_REPORT("Tally report", "text/html", "tally-report.html"),
        MAP_REPORT("Weld map report", "text/html", "weldmap-report.html"),
        ASBUILT_REPORT("As-built pipe report", "text/html", "asbuilt-report.html"),
    }

    fun write(uri: Uri, out: Output) = viewModelScope.launch {
        val l = PipelineSession.ledger.value ?: return@launch say("Open a pipeline first")
        val now = Instant.now()
        val text = when (out) {
            Output.TALLY_CSV -> l.tally?.toCsv() ?: return@launch say("No tally")
            Output.MAP_CSV -> l.weldMap.toCsv()
            Output.TALLY_REPORT -> LedgerReports.tally(l, now)
            Output.MAP_REPORT -> LedgerReports.weldMap(l, now)
            Output.ASBUILT_REPORT -> {
                val lib = JobSession.library.value
                val pts = JobSession.points.value.sortedBy { it.storedAt }.filter { p -> PipelineSession.links(lib, p.code).isPipeFeature(p.attributes.keys) }
                val links = Links.detect(pts.flatMap { it.attributes.keys })
                LedgerReports.asBuilt(l, pts.map { AsBuiltRow(it.name, it.code, it.northing, it.easting, it.elevation, it.attributes) }, links, now)
            }
        }
        runCatching { projects.writeTo(uri, text) }.onSuccess { say("${out.label} saved") }.onFailure { say("Not saved: ${it.message}") }
    }

    /** Brings another crew's tally and/or weld map into this project. */
    fun merge(tallyUri: Uri?, mapUri: Uri?) = viewModelScope.launch {
        val l = PipelineSession.ledger.value ?: return@launch say("Open a pipeline first")
        val crewTally = tallyUri?.let { u -> runCatching { Tally.fromCsv(projects.readText(u), l.tally?.spec).first }.getOrElse { return@launch say("Tally not read: ${it.message}") } }
        val crewMap = mapUri?.let { u -> runCatching { WeldMap.fromCsv(projects.readText(u)) }.getOrElse { return@launch say("Weld map not read: ${it.message}") } }
        val (merged, r) = Merge.ledgers(l, Ledger(l.name, crewTally, crewMap ?: WeldMap(emptyList()), l.settings))
        update(merged)
        say("Merged: ${r.jointsAdded} joints added, ${r.jointsUpdated} updated, ${r.recordsAdded} weld-map records added, ${r.recordsUpdated} updated" +
            if (r.conflicts.isNotEmpty()) ". ${r.conflicts.size} conflict(s): ${r.conflicts.take(3).joinToString("; ")}" else "")
    }

    // --- Pipeline COGO -----------------------------------------------------------------

    private fun coord(name: String): Coord? = JobSession.find(JobSession.points.value, name)?.takeIf { it.hasGrid }?.let { Coord(it.northing!!, it.easting!!, it.elevation) }

    private fun f(v: Double, d: Int = 3) = "%.${d}f".format(Locale.US, v)

    fun deflection(a: String, b: String, c: String) {
        val pa = coord(a) ?: return say("Point $a not found"); val pb = coord(b) ?: return say("Point $b not found"); val pc = coord(c) ?: return say("Point $c not found")
        val d = PipeCogo.deflection(pa, pb, pc)
        _tool.value = buildString {
            append("Horizontal deflection at $b: ${f(d.horizontal, 4)}° ${if (d.horizontal >= 0) "right" else "left"}")
            d.vertical?.let { append("\nVertical deflection: ${f(it, 4)}° ${if (it >= 0) "(sag)" else "(overbend)"}") }
            d.trueDeflection?.let { append("\nTrue (combined) deflection: ${f(it, 4)}°") }
        }
    }

    fun crossing(a: String, b: String, c: String, d: String, diameter: String, storeAs: String, code: String) {
        val pa = coord(a) ?: return say("Point $a not found"); val pb = coord(b) ?: return say("Point $b not found")
        val pc = coord(c) ?: return say("Point $c not found"); val pd = coord(d) ?: return say("Point $d not found")
        val x = PipeCogo.crossing(pa, pb, pc, pd, diameter.trim().toDoubleOrNull() ?: 0.0) ?: return say("The lines are parallel")
        val so = PipelineSession.stationOffset()?.invoke(x.point.n, x.point.e)
        _tool.value = buildString {
            append("Crossing angle: ${f(x.angle, 2)}° clockwise from the flow ($a→$b)")
            append("\nAt N ${f(x.point.n)} E ${f(x.point.e)}, ${f(x.along, 2)} from $a")
            so?.let { append(", station ${f(it.first, 2)}") }
            x.clearance?.let { append("\nVertical clearance ${f(it)}; the pipe is ${if (x.pipeIsAbove == true) "above" else "below"}") }
        }
        if (storeAs.isNotBlank()) storePoint(storeAs, x.point, code, mapOf("Crossing Angle" to f(x.angle, 1)) + (x.clearance?.let { mapOf("Clearance" to f(it, 2)) } ?: emptyMap()), "Pipe crossing of $c–$d over $a–$b")
    }

    fun averaged(names: String, storeAs: String, code: String) {
        val pts = names.split(',', ' ').filter { it.isNotBlank() }.map { n -> coord(n) ?: return say("Point $n not found") }
        val a = runCatching { PipeCogo.averaged(pts) }.getOrElse { return say(it.message) }
        _tool.value = "Averaged position N ${f(a.point.n)} E ${f(a.point.e)}" + (a.point.z?.let { " Z ${f(it)}" } ?: "") +
            "\nHorizontal RMS ${f(a.horizontalRms)}" + (a.verticalRms?.let { ", vertical RMS ${f(it)}" } ?: "")
        if (storeAs.isNotBlank()) storePoint(storeAs, a.point, code, emptyMap(), "Average of $names")
    }

    fun corridor(names: String, left: String, right: String, startName: String, code: String) {
        val route = names.split(',', ' ').filter { it.isNotBlank() }.map { n -> coord(n) ?: return say("Point $n not found") }
        val pts = runCatching { PipeCogo.corridorPoints(route, left.toDoubleOrNull() ?: 0.0, right.toDoubleOrNull() ?: 0.0) }.getOrElse { return say(it.message) }
        val store = JobSession.store.value ?: return say("Open a job first")
        viewModelScope.launch {
            var name = startName.trim().ifEmpty { JobSession.nextPointName.value }
            var n = 0
            for (p in pts) {
                name = PointNames.nextFree(name, store.pointNames())
                if (JobSession.storeKeyed(name, p.n, p.e, p.z, code, PointSource.COMPUTED, "Corridor surface point") is StoreResult.Stored) n++
            }
            _tool.value = "$n corridor points stored. Use them with the route shots to make a cover surface."
        }
    }

    private fun storePoint(name: String, p: Coord, code: String, attrs: Map<String, String>, note: String) = viewModelScope.launch {
        val r = runCatching { JobSession.storeKeyed(name, p.n, p.e, p.z, code, PointSource.COMPUTED, note, attributes = attrs) }.getOrElse { return@launch say(it.message) }
        say(if (r is StoreResult.Stored) "Stored $name" else "$name already exists; not stored")
    }
}
