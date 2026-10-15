// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.stakeout

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.opensurvey.collector.session.JobSession
import org.opensurvey.collector.ui.PointPicker
import org.opensurvey.core.cogo.Angles
import org.opensurvey.core.cogo.StakeDeltas
import org.opensurvey.core.survey.LengthUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

private val OnTarget = Color(0xFF1B7F3B)
private val OffTarget = Color(0xFFB26A00)

@Composable
fun StakeoutScreen(vm: StakeoutViewModel) {
    val setup by vm.setup.collectAsStateWithLifecycle()
    val view by vm.view.collectAsStateWithLifecycle()
    val shot by vm.shot.collectAsStateWithLifecycle()
    val points by vm.points.collectAsStateWithLifecycle()
    val conv by JobSession.converter.collectAsStateWithLifecycle()
    val unit = conv?.system?.unit
    val sym = unit?.symbol ?: ""

    // Staking means walking with the phone in hand: keep the screen on.
    val v = LocalView.current
    DisposableEffect(Unit) {
        v.keepScreenOn = true
        onDispose { v.keepScreenOn = false }
    }
    // A buzz when the rod comes within tolerance, so the crew needn't stare at the screen.
    val haptics = LocalHapticFeedback.current
    val onTarget = (view as? StakeView.ToPoint)?.onTarget ?: (view as? StakeView.ToLine)?.onTarget ?: false
    LaunchedEffect(onTarget) { if (onTarget) haptics.performHapticFeedback(HapticFeedbackType.LongPress) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val design by vm.design.collectAsStateWithLifecycle()
        Text("Stakeout", style = MaterialTheme.typography.headlineSmall)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            StakeMode.entries.forEach { m -> FilterChip(setup.mode == m, { vm.update(setup.copy(mode = m)) }, { Text(m.label) }) }
        }

        when (setup.mode) {
            StakeMode.POINT -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                PointPicker("Point to stake", setup.target, points, Modifier.weight(1f)) { vm.update(setup.copy(target = it)) }
                OutlinedButton(onClick = vm::nextTarget) { Text("Next") }
            }
            StakeMode.ALIGNMENT -> {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    design.alignments.forEachIndexed { i, a ->
                        val selected = setup.alignment == a.name || (setup.alignment.isBlank() && i == 0)
                        FilterChip(selected, { vm.update(setup.copy(alignment = a.name)) }, { Text(a.name) })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberField("Station to stake", setup.station, Modifier.weight(1f)) { vm.update(setup.copy(station = it)) }
                    NumberField("Offset, + right", setup.offset, Modifier.weight(1f)) { vm.update(setup.copy(offset = it)) }
                }
            }
            StakeMode.SURFACE -> Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                design.surfaces.forEachIndexed { i, sf ->
                    val selected = setup.surface == sf.name || (setup.surface.isBlank() && i == 0)
                    FilterChip(selected, { vm.update(setup.copy(surface = sf.name)) }, { Text(sf.name) })
                }
            }
            StakeMode.LINE -> {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PointPicker("Start", setup.lineStart, points, Modifier.weight(1f)) { vm.update(setup.copy(lineStart = it)) }
                    PointPicker("End", setup.lineEnd, points, Modifier.weight(1f)) { vm.update(setup.copy(lineEnd = it)) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberField("Station ($sym)", setup.station, Modifier.weight(1f)) { vm.update(setup.copy(station = it)) }
                    NumberField("Offset, + right", setup.offset, Modifier.weight(1f)) { vm.update(setup.copy(offset = it)) }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            NumberField(
                "Tolerance ($sym)", setup.tolerance, Modifier.weight(1f),
                placeholder = "%.3f".format(Locale.US, StakeoutViewModel.defaultTolerance(unit)),
            ) { vm.update(setup.copy(tolerance = it)) }
            FilterChip(setup.reference == StakeReference.TRAVEL, { vm.update(setup.copy(reference = StakeReference.TRAVEL)) }, { Text("Walking") })
            FilterChip(setup.reference == StakeReference.NORTH, { vm.update(setup.copy(reference = StakeReference.NORTH)) }, { Text("North up") })
        }

        when (val s = view) {
            is StakeView.Message -> Card(Modifier.fillMaxWidth()) { Text(s.text, Modifier.padding(16.dp)) }
            is StakeView.ToPoint -> {
                Directions(s.d, s.onTarget, sym, setup.reference)
                Bullseye(s.d, s.onTarget, vm.tolerance(unit), unit)
                Readout(
                    listOf(
                        "Design" to "N ${f3(s.target.northing)}  E ${f3(s.target.easting)}  Z ${f3(s.target.elevation)}",
                        "Rod" to "N ${f3(s.rover.northing)}  E ${f3(s.rover.easting)}  Z ${f3(s.rover.elevation)}",
                        "Azimuth to point" to Angles.formatDms(s.d.azimuthToTarget, 0),
                        "Fix" to s.rover.fix.label + (s.rover.horizontalSigma?.let { "  H ${"%.3f".format(Locale.US, it)} m" } ?: ""),
                    ),
                )
            }
            is StakeView.ToLine -> {
                val d = s.d
                Card(
                    Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = if (s.onTarget) OnTarget.copy(alpha = 0.15f) else MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Big(if (d.goRightToLine >= 0) "Go right ${f3(abs(d.goRightToLine))} $sym" else "Go left ${f3(abs(d.goRightToLine))} $sym", s.onTarget)
                        Text("Station ${f3(d.station)}   Offset ${f3(d.offset)} $sym", fontFamily = FontFamily.Monospace, fontSize = 18.sp)
                        d.cutFill?.let { Text(cutFill(it, sym), fontFamily = FontFamily.Monospace, fontSize = 18.sp) }
                        if (d.outsideItem) Text("Beyond the end of the line", color = MaterialTheme.colorScheme.error)
                        else Text("${f3(d.distanceToEnd)} $sym to the end", style = MaterialTheme.typography.bodySmall)
                    }
                }
                s.toTarget?.let {
                    Directions(it, s.onTarget, sym, setup.reference)
                    Bullseye(it, s.onTarget, vm.tolerance(unit), unit)
                }
            }
            else -> Unit // alignment and surface views follow
        }

        (view as? StakeView.ToAlignment)?.let { s ->
            val metric = unit == LengthUnit.METER
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = if (s.onTarget) OnTarget.copy(alpha = 0.15f) else MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Big("Sta " + org.opensurvey.core.design.Alignment.formatStation(s.station, metric), s.onTarget)
                    Big((if (s.offset >= 0) "Right " else "Left ") + "${f3(abs(s.offset))} $sym", s.onTarget)
                    s.cutFill?.let { Big(cutFill(it, sym), s.onTarget) } ?: Text("No profile at this station", style = MaterialTheme.typography.bodySmall)
                    s.designElevation?.let { Text("Design elevation ${f3(it)} (centreline grade)", style = MaterialTheme.typography.bodySmall) }
                    if (!s.onAlignment) Text("Beyond the ends of ${s.name}", color = MaterialTheme.colorScheme.error)
                }
            }
            s.toTarget?.let {
                Directions(it, s.onTarget, sym, setup.reference)
                Bullseye(it, s.onTarget, vm.tolerance(unit), unit)
            }
        }
        (view as? StakeView.OnSurface)?.let { s ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (s.cutFill == null) Text("The rod is outside surface ${s.name}", color = MaterialTheme.colorScheme.error)
                    else {
                        Big(cutFill(s.cutFill, sym), false)
                        Text("Surface ${s.name}: ${f3(s.designElevation)}   Rod: ${f3(s.rover.elevation)}", fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }

        when (val sh = shot) {
            is StakeShot.Measuring -> Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Measuring as-staked: ${sh.accepted} / ${sh.required}", fontWeight = FontWeight.SemiBold)
                    sh.waiting?.let { Text("Waiting: $it", color = MaterialTheme.colorScheme.error) }
                    OutlinedButton(onClick = vm::cancelShot) { Text("Cancel") }
                }
            }
            else -> {
                val next by JobSession.nextPointName.collectAsStateWithLifecycle()
                Button(
                    onClick = vm::storeAsStaked,
                    enabled = view !is StakeView.Message,
                    modifier = Modifier.fillMaxWidth().height(60.dp),
                ) { Text("Measure as-staked ($next)", fontSize = 18.sp) }
            }
        }
        (shot as? StakeShot.Done)?.let { d ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(d.text, color = if (d.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                TextButton(onClick = vm::dismissShot) { Text("OK") }
            }
        }
        Text(
            "Grid distances in the job's coordinate system. The as-staked point is stored with the design point, the deltas and cut/fill as attributes.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun Directions(d: StakeDeltas, onTarget: Boolean, sym: String, ref: StakeReference) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = if (onTarget) OnTarget.copy(alpha = 0.15f) else MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (onTarget) Big("On point · ${f3(d.horizontalDistance)} $sym", true)
            val fwd = d.goForward
            val right = d.goRight
            if (ref == StakeReference.TRAVEL && fwd != null && right != null) {
                Big((if (fwd >= 0) "Forward " else "Back ") + "${f3(abs(fwd))} $sym", onTarget)
                Big((if (right >= 0) "Right " else "Left ") + "${f3(abs(right))} $sym", onTarget)
            } else {
                Big((if (d.goNorth >= 0) "North " else "South ") + "${f3(abs(d.goNorth))} $sym", onTarget)
                Big((if (d.goEast >= 0) "East " else "West ") + "${f3(abs(d.goEast))} $sym", onTarget)
                if (ref == StakeReference.TRAVEL) Text("Walk a few steps to get forward/right directions", style = MaterialTheme.typography.bodySmall)
            }
            d.cutFill?.let { Big(cutFill(it, sym), onTarget) }
            if (!onTarget) Text("Distance ${f3(d.horizontalDistance)} $sym", fontFamily = FontFamily.Monospace)
        }
    }
}

@Composable
private fun Big(text: String, onTarget: Boolean) {
    Text(text, fontSize = 26.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = if (onTarget) OnTarget else MaterialTheme.colorScheme.onSurface)
}

/**
 * Target fixed in the centre, the rod as a dot. "Up" is the direction of travel (or north).
 * The scale adapts so the rod stays on the plot; the inner ring is the tolerance.
 */
@Composable
private fun Bullseye(d: StakeDeltas, onTarget: Boolean, tolerance: Double, unit: LengthUnit?) {
    val ring = MaterialTheme.colorScheme.outline
    val dot = if (onTarget) OnTarget else OffTarget
    val ref = d.referenceAzimuth
    // Rod relative to target = minus the "go" vector, in screen axes (x right, y up).
    val (x, y) = if (ref != null && d.goForward != null && d.goRight != null) -d.goRight!! to -d.goForward!! else -d.goEast to -d.goNorth
    val extent = niceCeil(max(d.horizontalDistance * 1.25, tolerance * 4))
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        Canvas(Modifier.fillMaxWidth(0.8f).aspectRatio(1f)) {
            val c = Offset(size.width / 2, size.height / 2)
            val r = min(size.width, size.height) / 2
            val px = r / extent.toFloat()
            for (k in 1..4) drawCircle(ring, radius = r * k / 4, center = c, style = Stroke(1.dp.toPx()))
            drawCircle(OnTarget, radius = (tolerance * px).toFloat().coerceAtLeast(2.dp.toPx()), center = c, style = Stroke(2.dp.toPx()))
            val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 8f))
            drawLine(ring, Offset(c.x, 0f), Offset(c.x, size.height), pathEffect = dash)
            drawLine(ring, Offset(0f, c.y), Offset(size.width, c.y), pathEffect = dash)
            val p = Offset(c.x + (x * px).toFloat(), c.y - (y * px).toFloat())
            drawLine(dot, p, c, strokeWidth = 2.dp.toPx())
            drawCircle(dot, radius = 9.dp.toPx(), center = p)
        }
        Text(
            "Rings every ${trim(extent / 4)} ${unit?.symbol ?: ""} · up is " + if (ref != null) "your direction of travel" else "grid north",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun Readout(rows: List<Pair<String, String>>) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        rows.forEach { (k, v) ->
            Row {
                Text(k, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.35f))
                Text(v, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(0.65f))
            }
        }
    }
}

@Composable
private fun NumberField(label: String, value: String, modifier: Modifier, placeholder: String? = null, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange, modifier, label = { Text(label) }, singleLine = true,
        placeholder = placeholder?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, capitalization = KeyboardCapitalization.None),
    )
}

private fun cutFill(v: Double, sym: String) = (if (v >= 0) "Cut " else "Fill ") + "${f3(abs(v))} $sym"

private fun f3(v: Double?) = v?.let { "%.3f".format(Locale.US, it) } ?: "—"

private fun trim(v: Double) = if (v >= 1) "%.0f".format(Locale.US, v) else "%.2f".format(Locale.US, v)

/** 1, 2 or 5 times a power of ten, at least [v]. */
private fun niceCeil(v: Double): Double {
    if (v <= 0) return 1.0
    val p = 10.0.pow(kotlin.math.floor(log10(v)))
    val m = v / p
    val nice = when {
        m <= 1 -> 1.0
        m <= 2 -> 2.0
        m <= 5 -> 5.0
        else -> 10.0
    }
    return nice * p
}
