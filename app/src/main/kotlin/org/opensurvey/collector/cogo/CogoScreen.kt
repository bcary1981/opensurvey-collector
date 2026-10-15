// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.cogo

import android.app.Application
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.opensurvey.collector.session.JobSession
import org.opensurvey.collector.ui.PointPicker
import org.opensurvey.core.cogo.Angles
import org.opensurvey.core.cogo.Areas

import org.opensurvey.core.cogo.Cogo
import org.opensurvey.core.cogo.Coord
import org.opensurvey.core.survey.JobPoint
import org.opensurvey.core.survey.JobSettings
import org.opensurvey.core.survey.LengthUnit
import org.opensurvey.core.survey.PointNames
import org.opensurvey.core.survey.PointSource
import org.opensurvey.core.survey.StoreResult
import java.util.Locale

class CogoViewModel(app: Application) : AndroidViewModel(app) {
    private val _message = MutableStateFlow<Pair<String, Boolean>?>(null)
    val message: StateFlow<Pair<String, Boolean>?> = _message.asStateFlow()

    /** Stores a keyed or computed point and moves the shared next point name on. */
    fun store(name: String, c: Coord, code: String, source: PointSource, note: String, replace: Boolean = false) = viewModelScope.launch {
        val store = JobSession.store.value ?: run { _message.value = "Open a job first" to false; return@launch }
        val r = runCatching { JobSession.storeKeyed(name, c.n, c.e, c.z, code, source, note, replace) }
            .getOrElse { _message.value = (it.message ?: "Not stored") to false; return@launch }
        when (r) {
            is StoreResult.NameExists -> _message.value = "$name already exists; choose another name" to false
            is StoreResult.Stored -> {
                val next = PointNames.nextFree(r.pointName, store.pointNames())
                if (r.pointName == JobSession.nextPointName.value) {
                    store.putSetting(JobSettings.NEXT_POINT_NAME, next)
                    JobSession.nextPointName.value = next
                }
                _message.value = "Stored ${r.pointName}" to true
            }
        }
    }

    fun dismiss() {
        _message.value = null
    }
}

private enum class Tool(val label: String) {
    KEY_IN("Key in"), INVERSE("Inverse"), TRAVERSE("Brg–dist"), INTERSECT("Intersect"), BASELINE("From line"), AREA("Area"), TAPED("Taped sides"), VOLUME("Volumes"), CALIBRATE("Calibrate")
}

private enum class IntersectKind(val label: String) { BB("Brg–brg"), BD("Brg–dist"), DD("Dist–dist"), FOUR("4-point") }

@Composable
fun CogoScreen(vm: CogoViewModel) {
    val points by JobSession.points.collectAsStateWithLifecycle()
    val conv by JobSession.converter.collectAsStateWithLifecycle()
    val store by JobSession.store.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val unit = conv?.system?.unit
    var tool by rememberSaveable { mutableStateOf(Tool.INVERSE) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("COGO", style = MaterialTheme.typography.headlineSmall)
        if (store == null) {
            Text("Open a job on the Measure tab first.")
            return@Column
        }
        if (conv == null) Text("The job has no coordinate system: measured points have no grid coordinates yet. Keyed points still work.", color = MaterialTheme.colorScheme.error)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Tool.entries.forEach { t -> FilterChip(tool == t, { tool = t; vm.dismiss() }, { Text(t.label) }) }
        }
        when (tool) {
            Tool.KEY_IN -> KeyIn(vm, unit)
            Tool.INVERSE -> Inverse(points, unit)
            Tool.TRAVERSE -> Traverse(vm, points, unit)
            Tool.INTERSECT -> Intersect(vm, points, unit)
            Tool.BASELINE -> Baseline(vm, points, unit)
            Tool.AREA -> Area(points, unit)
            Tool.TAPED -> Taped(vm, points, unit)
            Tool.VOLUME -> Volume(unit)
            Tool.CALIBRATE -> CalibrationPanel()
        }
        message?.let { (text, ok) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text, color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                TextButton(onClick = vm::dismiss) { Text("OK") }
            }
        }
        Text(
            "Distances and azimuths are grid values in the job's coordinate system, azimuths clockwise from grid north. " +
                "Angles: 123.4506 (DDD.MMSS), 123-45-06, 123°45'06\" or bearings like N45-30-15E.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

// --- Tools ---------------------------------------------------------------------------------

@Composable
private fun KeyIn(vm: CogoViewModel, unit: LengthUnit?) {
    val next by JobSession.nextPointName.collectAsStateWithLifecycle()
    var name by rememberSaveable { mutableStateOf("") }
    var n by rememberSaveable { mutableStateOf("") }
    var e by rememberSaveable { mutableStateOf("") }
    var z by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    val sym = unit?.symbol.orEmpty()
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Field("Name", name.ifEmpty { "" }, Modifier.weight(1f), text = true, placeholder = next) { name = it }
        Field("Code", code, Modifier.weight(1f), text = true) { code = it }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Field("Northing $sym", n, Modifier.weight(1f)) { n = it }
        Field("Easting $sym", e, Modifier.weight(1f)) { e = it }
        Field("Elev (opt.)", z, Modifier.weight(1f)) { z = it }
    }
    val nn = n.toDoubleOrNull()
    val ee = e.toDoubleOrNull()
    Button(
        enabled = nn != null && ee != null && (z.isBlank() || z.toDoubleOrNull() != null),
        onClick = { vm.store(name.ifBlank { next }, Coord(nn!!, ee!!, z.toDoubleOrNull()), code, PointSource.KEYED, "Keyed in"); name = "" },
    ) { Text("Store ${name.ifBlank { next }}") }
}

@Composable
private fun Inverse(points: List<JobPoint>, unit: LengthUnit?) {
    var from by rememberSaveable { mutableStateOf("") }
    var to by rememberSaveable { mutableStateOf("") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PointPicker("From", from, points, Modifier.weight(1f)) { from = it }
        PointPicker("To", to, points, Modifier.weight(1f)) { to = it }
    }
    val a = coordOf(points, from)
    val b = coordOf(points, to)
    if (a != null && b != null) {
        val r = Cogo.inverse(a, b)
        val sym = unit?.symbol.orEmpty()
        Result(
            listOf(
                "Azimuth" to Angles.formatDms(r.azimuth, 1),
                "Bearing" to Angles.formatBearing(r.azimuth, 1),
                "Horizontal" to "${f(r.horizontalDistance)} $sym",
                "ΔN / ΔE" to "${f(r.deltaN)} / ${f(r.deltaE)}",
            ) + (r.deltaZ?.let {
                listOf(
                    "ΔZ" to "${f(it)} $sym",
                    "Slope dist" to "${f(r.slopeDistance!!)} $sym",
                    "Grade" to (r.gradePercent?.let { g -> "%.3f %%".format(Locale.US, g) } ?: "—"),
                    "Vertical angle" to (r.verticalAngle?.let { v -> Angles.formatDms(v, 1) } ?: "—"),
                )
            } ?: emptyList()),
        )
    }
}

@Composable
private fun Traverse(vm: CogoViewModel, points: List<JobPoint>, unit: LengthUnit?) {
    var from by rememberSaveable { mutableStateOf("") }
    var az by rememberSaveable { mutableStateOf("") }
    var hd by rememberSaveable { mutableStateOf("") }
    var dz by rememberSaveable { mutableStateOf("") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PointPicker("From", from, points, Modifier.weight(1f)) { from = it }
        Field("Azimuth or bearing", az, Modifier.weight(1f), text = true) { az = it }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Field("Horizontal dist", hd, Modifier.weight(1f)) { hd = it }
        Field("ΔZ (opt.)", dz, Modifier.weight(1f)) { dz = it }
    }
    val a = coordOf(points, from)
    val azimuth = parseDirection(az)
    val d = hd.toDoubleOrNull()
    if (a != null && azimuth != null && d != null) {
        val c = Cogo.bearingDistance(a, azimuth, d, dz.toDoubleOrNull())
        ResultWithStore(vm, c, unit, "Brg–dist from $from: ${Angles.formatDms(azimuth, 1)}, ${f(d)}")
    } else if (az.isNotBlank() && azimuth == null) {
        Text("Can't read that direction", color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun Intersect(vm: CogoViewModel, points: List<JobPoint>, unit: LengthUnit?) {
    var kind by rememberSaveable { mutableStateOf(IntersectKind.BB) }
    var p1 by rememberSaveable { mutableStateOf("") }
    var v1 by rememberSaveable { mutableStateOf("") }
    var p2 by rememberSaveable { mutableStateOf("") }
    var v2 by rememberSaveable { mutableStateOf("") }
    var choice by remember { mutableIntStateOf(0) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        IntersectKind.entries.forEach { k -> FilterChip(kind == k, { kind = k; choice = 0 }, { Text(k.label) }) }
    }
    val label1 = when (kind) { IntersectKind.BB, IntersectKind.BD -> "Azimuth from 1"; IntersectKind.DD -> "Distance from 1"; IntersectKind.FOUR -> "Line 1 end" }
    val label2 = when (kind) { IntersectKind.BB -> "Azimuth from 2"; IntersectKind.BD, IntersectKind.DD -> "Distance from 2"; IntersectKind.FOUR -> "Line 2 end" }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PointPicker("Point 1", p1, points, Modifier.weight(1f)) { p1 = it }
        if (kind == IntersectKind.FOUR) PointPicker(label1, v1, points, Modifier.weight(1f)) { v1 = it }
        else Field(label1, v1, Modifier.weight(1f), text = kind != IntersectKind.DD) { v1 = it }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PointPicker("Point 2", p2, points, Modifier.weight(1f)) { p2 = it }
        if (kind == IntersectKind.FOUR) PointPicker(label2, v2, points, Modifier.weight(1f)) { v2 = it }
        else Field(label2, v2, Modifier.weight(1f), text = kind == IntersectKind.BB) { v2 = it }
    }
    val a = coordOf(points, p1)
    val b = coordOf(points, p2)
    val solutions: List<Coord> = if (a == null || b == null) emptyList() else when (kind) {
        IntersectKind.BB -> {
            val az1 = parseDirection(v1); val az2 = parseDirection(v2)
            if (az1 == null || az2 == null) emptyList() else listOfNotNull(Cogo.bearingBearing(a, az1, b, az2))
        }
        IntersectKind.BD -> {
            val az1 = parseDirection(v1); val d2 = v2.toDoubleOrNull()
            if (az1 == null || d2 == null) emptyList() else Cogo.bearingDistance(a, az1, b, d2)
        }
        IntersectKind.DD -> {
            val d1 = v1.toDoubleOrNull(); val d2 = v2.toDoubleOrNull()
            if (d1 == null || d2 == null) emptyList() else Cogo.distanceDistance(a, d1, b, d2)
        }
        IntersectKind.FOUR -> {
            val a2 = coordOf(points, v1); val b2 = coordOf(points, v2)
            if (a2 == null || b2 == null) emptyList() else listOfNotNull(Cogo.fourPoint(a, a2, b, b2))
        }
    }
    val inputsComplete = a != null && b != null && v1.isNotBlank() && v2.isNotBlank()
    if (inputsComplete && solutions.isEmpty()) Text("No intersection with these values", color = MaterialTheme.colorScheme.error)
    if (solutions.size > 1) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            solutions.forEachIndexed { i, _ ->
                FilterChip(choice == i, { choice = i }, { Text(if (i == 0) "Solution 1 (left)" else "Solution 2 (right)") })
            }
        }
    }
    solutions.getOrNull(choice.coerceAtMost(solutions.size - 1))?.let { c ->
        ResultWithStore(vm, c.copy(z = null), unit, "Intersection ${kind.label} $p1 $v1 / $p2 $v2")
    }
}

@Composable
private fun Baseline(vm: CogoViewModel, points: List<JobPoint>, unit: LengthUnit?) {
    var start by rememberSaveable { mutableStateOf("") }
    var end by rememberSaveable { mutableStateOf("") }
    var along by rememberSaveable { mutableStateOf("") }
    var offset by rememberSaveable { mutableStateOf("") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PointPicker("Line start", start, points, Modifier.weight(1f)) { start = it }
        PointPicker("Line end", end, points, Modifier.weight(1f)) { end = it }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Field("Distance along", along, Modifier.weight(1f)) { along = it }
        Field("Offset, + right", offset, Modifier.weight(1f)) { offset = it }
    }
    val a = coordOf(points, start)
    val b = coordOf(points, end)
    val d = along.toDoubleOrNull()
    if (a != null && b != null && d != null && a.horizontalDistanceTo(b) > 0) {
        val c = Cogo.fromBaseline(a, b, d, offset.toDoubleOrNull() ?: 0.0, null, Cogo.BaselineFrom.START)
        ResultWithStore(vm, c.copy(z = null), unit, "From line $start-$end: ${f(d)} along, ${f(offset.toDoubleOrNull() ?: 0.0)} offset")
    }
}

@Composable
private fun Area(points: List<JobPoint>, unit: LengthUnit?) {
    var names by rememberSaveable { mutableStateOf("") }
    Field("Points in order (e.g. 1 2 3 4 or 1-4)", names, Modifier.fillMaxWidth(), text = true) { names = it }
    val list = expandNames(names)
    val coords = list.map { coordOf(points, it) }
    val missing = list.filterIndexed { i, _ -> coords[i] == null }
    if (missing.isNotEmpty()) Text("Not found: ${missing.joinToString(" ")}", color = MaterialTheme.colorScheme.error)
    else if (coords.size >= 3) {
        val r = Areas.polygon(coords.filterNotNull())
        val sym = unit?.symbol.orEmpty()
        val sq = r.area
        val big = when (unit) {
            LengthUnit.METER, null -> "%.4f ha".format(Locale.US, sq / 10_000)
            else -> "%.4f acres".format(Locale.US, sq / 43_560)
        }
        Result(
            listOf(
                "Area" to "%.3f sq %s".format(Locale.US, sq, sym),
                "" to big,
                "Perimeter" to "${f(r.perimeter)} $sym",
                "Direction" to if (r.clockwise) "clockwise" else "counter-clockwise",
                "Points" to "${coords.size}",
            ),
        )
    }
}

// --- Pieces --------------------------------------------------------------------------------

@Composable
private fun ResultWithStore(vm: CogoViewModel, c: Coord, unit: LengthUnit?, note: String) {
    val next by JobSession.nextPointName.collectAsStateWithLifecycle()
    var name by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    Result(listOf("Northing" to f(c.n), "Easting" to f(c.e)) + (c.z?.let { listOf("Elevation" to f(it)) } ?: emptyList()) +
        listOf("Unit" to (unit?.symbol ?: "job unit")))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Field("Store as", name, Modifier.weight(1f), text = true, placeholder = next) { name = it }
        Field("Code", code, Modifier.weight(1f), text = true) { code = it }
        OutlinedButton(onClick = { vm.store(name.ifBlank { next }, c, code, PointSource.COMPUTED, note); name = "" }) { Text("Store") }
    }
}

@Composable
private fun Result(rows: List<Pair<String, String>>) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            rows.forEach { (k, v) ->
                Row {
                    Text(k, modifier = Modifier.weight(0.4f), fontWeight = FontWeight.SemiBold)
                    Text(v, modifier = Modifier.weight(0.6f), fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

@Composable
private fun Field(label: String, value: String, modifier: Modifier, text: Boolean = false, placeholder: String? = null, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange, modifier, label = { Text(label) }, singleLine = true,
        placeholder = placeholder?.let { { Text(it) } },
        keyboardOptions = if (text) KeyboardOptions(capitalization = KeyboardCapitalization.Characters)
        else KeyboardOptions(keyboardType = KeyboardType.Decimal),
    )
}

private fun coordOf(points: List<JobPoint>, name: String): Coord? =
    JobSession.find(points, name)?.takeIf { it.hasGrid }?.let { Coord(it.northing!!, it.easting!!, it.elevation) }

/** An azimuth as an angle (DDD.MMSS and friends) or a quadrant bearing. */
private fun parseDirection(s: String): Double? {
    val t = s.trim()
    if (t.isEmpty()) return null
    val first = t.first().uppercaseChar()
    return if (first == 'N' || first == 'S') Angles.parseBearing(t) else Angles.parse(t)?.let { Angles.normalize(it) }
}

/** "1 2 3", "1,2,3" and ranges like "1-4" (numeric names only). */
private fun expandNames(s: String): List<String> = s.split(Regex("[\\s,]+")).filter { it.isNotBlank() }.flatMap { tok ->
    val m = Regex("^(\\d+)-(\\d+)$").matchEntire(tok)
    if (m != null) {
        val a = m.groupValues[1].toLong(); val b = m.groupValues[2].toLong()
        if (b >= a && b - a < 1000) (a..b).map { it.toString() } else if (a > b && a - b < 1000) (a downTo b).map { it.toString() } else listOf(tok)
    } else listOf(tok)
}

private fun f(v: Double) = "%.3f".format(Locale.US, v)

/** Structure corners from two shot corners and taped sides, square corners assumed. */
@Composable
private fun Taped(vm: CogoViewModel, points: List<JobPoint>, unit: LengthUnit?) {
    var a by rememberSaveable { mutableStateOf("") }
    var b by rememberSaveable { mutableStateOf("") }
    var sides by rememberSaveable { mutableStateOf("") }
    var right by rememberSaveable { mutableStateOf(true) }
    var code by rememberSaveable { mutableStateOf("BLDG") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PointPicker("Corner 1", a, points, Modifier.weight(1f)) { a = it }
        PointPicker("Corner 2", b, points, Modifier.weight(1f)) { b = it }
    }
    Field("Taped sides after corner 2 (e.g. 20.5 30 20.5)", sides, Modifier.fillMaxWidth(), text = true) { sides = it }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        FilterChip(right, { right = true }, { Text("Turn right") })
        FilterChip(!right, { right = false }, { Text("Turn left") })
        Field("Code", code, Modifier.weight(1f), text = true) { code = it }
    }
    val p1 = coordOf(points, a)
    val p2 = coordOf(points, b)
    val lengths = sides.split(Regex("[\\s,]+")).filter { it.isNotBlank() }.mapNotNull { it.toDoubleOrNull() }
    if (p1 != null && p2 != null && lengths.isNotEmpty()) {
        val r = org.opensurvey.core.cogo.Taping.rectangular(p1, p2, lengths, right)
        val new = r.corners.drop(2)
        val sym = unit?.symbol.orEmpty()
        Result(
            new.mapIndexed { i, c -> "Corner ${i + 3}" to "N ${f(c.n)}  E ${f(c.e)}" } +
                listOf("Misclosure" to if (lengths.size >= 2) "${f(r.misclosure)} $sym" else "— (tape all sides to check)"),
        )
        val next by JobSession.nextPointName.collectAsStateWithLifecycle()
        OutlinedButton(onClick = {
            var name = next
            new.forEach { c ->
                vm.store(name, c.copy(z = p1.z), code, PointSource.COMPUTED, "Taped from $a-$b")
                name = PointNames.next(name)
            }
        }) { Text("Store ${new.size} corner(s) from $next") }
    }
}

/** Cut and fill of a surface against an elevation or another surface. */
@Composable
private fun Volume(unit: LengthUnit?) {
    val design by JobSession.design.collectAsStateWithLifecycle()
    var surface by rememberSaveable { mutableStateOf("") }
    var other by rememberSaveable { mutableStateOf("") }
    var elevation by rememberSaveable { mutableStateOf("") }
    var spacing by rememberSaveable { mutableStateOf("1") }
    if (design.surfaces.isEmpty()) {
        Text("No surfaces in this job. Import a LandXML surface (Measure → Files → Import design).")
        return
    }
    val s = design.surface(surface) ?: design.surfaces.first()
    Text("Surface", fontWeight = FontWeight.SemiBold)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        design.surfaces.forEach { x -> FilterChip(x.name == s.name, { surface = x.name }, { Text(x.name) }) }
    }
    Text("Against", fontWeight = FontWeight.SemiBold)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(other.isEmpty(), { other = "" }, { Text("An elevation") })
        design.surfaces.filter { it.name != s.name }.forEach { x -> FilterChip(other == x.name, { other = x.name }, { Text(x.name) }) }
    }
    val sym = unit?.symbol.orEmpty()
    val big = if (unit == LengthUnit.METER || unit == null) "m³" else "yd³"
    fun cubic(v: Double) = if (unit == LengthUnit.METER || unit == null) v else v / 27.0
    val result = if (other.isEmpty()) {
        Field("Elevation ($sym)", elevation, Modifier.fillMaxWidth()) { elevation = it }
        elevation.toDoubleOrNull()?.let { s.volumesAgainstElevation(it) }
    } else {
        Field("Grid spacing ($sym)", spacing, Modifier.fillMaxWidth()) { spacing = it }
        val o = design.surface(other)
        val sp = spacing.toDoubleOrNull()?.takeIf { it > 0 }
        if (o != null && sp != null) remember(s, o, sp) { s.volumesAgainst(o, sp) } else null
    }
    result?.let { v ->
        Result(
            listOf(
                "Cut" to "%.2f %s".format(Locale.US, cubic(v.cut), big),
                "Fill" to "%.2f %s".format(Locale.US, cubic(v.fill), big),
                "Net (cut − fill)" to "%.2f %s".format(Locale.US, cubic(v.net), big),
                "Cut area" to "%.1f sq %s".format(Locale.US, v.cutArea, sym),
                "Fill area" to "%.1f sq %s".format(Locale.US, v.fillArea, sym),
            ),
        )
        Text(
            if (other.isEmpty()) "Exact prisms against the level plane: cut where ${s.name} is above it."
            else "Cut where ${s.name} is above $other, sampled every ${spacing} $sym where both surfaces exist.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
