// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.cogo

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.opensurvey.collector.session.JobSession
import org.opensurvey.collector.ui.PointPicker
import org.opensurvey.core.survey.CalibrationOutcome
import org.opensurvey.core.survey.CalibrationPair
import org.opensurvey.core.survey.CalibrationParams
import org.opensurvey.core.survey.Calibrations
import org.opensurvey.core.survey.JobSettings
import java.util.Locale

/** Site calibration: pairs of measured and local points, solved and applied to the job. */
class CalibrationViewModel(app: Application) : AndroidViewModel(app) {
    private val _pairs = MutableStateFlow<List<CalibrationPair>>(emptyList())
    val pairs: StateFlow<List<CalibrationPair>> = _pairs.asStateFlow()

    private val _outcome = MutableStateFlow<CalibrationOutcome?>(null)
    val outcome: StateFlow<CalibrationOutcome?> = _outcome.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private var loadedFor: String? = null

    /** Loads the job's saved pairs once per job. */
    fun load() = viewModelScope.launch {
        val store = JobSession.store.value ?: return@launch
        if (loadedFor == store.job.id) return@launch
        loadedFor = store.job.id
        _pairs.value = Calibrations.decode(store.setting(KEY_PAIRS)).ifEmpty { listOf(CalibrationPair("", "")) }
        _outcome.value = null
    }

    fun update(i: Int, p: CalibrationPair) {
        _pairs.value = _pairs.value.toMutableList().also { it[i] = p }
        _outcome.value = null
    }

    fun add() {
        _pairs.value = _pairs.value + CalibrationPair("", "")
    }

    fun remove(i: Int) {
        _pairs.value = _pairs.value.toMutableList().also { it.removeAt(i) }
        _outcome.value = null
    }

    fun solve() = viewModelScope.launch {
        val conv = JobSession.converter.value ?: run { _message.value = "Set the job's coordinate system first"; return@launch }
        val pairs = _pairs.value.filter { it.measured.isNotBlank() && it.local.isNotBlank() }
        JobSession.store.value?.putSetting(KEY_PAIRS, Calibrations.encode(pairs))
        _outcome.value = Calibrations.solve(pairs, JobSession.points.value, conv.withoutCalibration())
    }

    /** Applies the solved calibration: every grid value in the job now goes through it. */
    fun apply() = viewModelScope.launch {
        val solved = _outcome.value as? CalibrationOutcome.Solved ?: return@launch
        setCalibration(CalibrationParams.of(solved.calibration))
        _message.value = "Calibration applied to the job"
    }

    fun removeCalibration() = viewModelScope.launch {
        setCalibration(null)
        _message.value = "Calibration removed: grid is the plain projection again"
    }

    private suspend fun setCalibration(params: CalibrationParams?) {
        val store = JobSession.store.value ?: return
        val conv = JobSession.converter.value ?: return
        val next = conv.withCalibration(params)
        store.putSetting(JobSettings.COORDINATE_SYSTEM, next.system.encode())
        JobSession.coordinateSystem.value = next.system
        JobSession.converter.value = next
    }

    fun dismiss() {
        _message.value = null
    }

    companion object {
        const val KEY_PAIRS = "calibration_pairs"
    }
}

@Composable
fun CalibrationPanel() {
    val vm: CalibrationViewModel = viewModel()
    val pairs by vm.pairs.collectAsStateWithLifecycle()
    val outcome by vm.outcome.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val points by JobSession.points.collectAsStateWithLifecycle()
    val conv by JobSession.converter.collectAsStateWithLifecycle()
    val store by JobSession.store.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(store) { vm.load() }
    val unit = conv?.system?.unit?.symbol.orEmpty()

    val active = conv?.system?.calibration
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(if (active == null) "No calibration in use" else "Calibration in use", fontWeight = FontWeight.SemiBold)
            Text(
                if (active == null) "Pair each GNSS-measured control point with the keyed or imported point holding its local coordinates."
                else "${active.horizontalPoints} horizontal, ${active.verticalPoints} vertical point(s). Every grid value in the job goes through it.",
                style = MaterialTheme.typography.bodySmall,
            )
            if (active != null) TextButton(onClick = vm::removeCalibration) { Text("Remove calibration") }
        }
    }

    pairs.forEachIndexed { i, p ->
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PointPicker("Measured (GNSS)", p.measured, points, Modifier.weight(1f)) { vm.update(i, p.copy(measured = it)) }
                PointPicker("Local (keyed)", p.local, points, Modifier.weight(1f)) { vm.update(i, p.copy(local = it)) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(p.horizontal, { vm.update(i, p.copy(horizontal = !p.horizontal)) }, { Text("Horizontal") })
                FilterChip(p.vertical, { vm.update(i, p.copy(vertical = !p.vertical)) }, { Text("Vertical") })
                TextButton(onClick = { vm.remove(i) }) { Text("Remove") }
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = vm::add) { Text("Add pair") }
        Button(onClick = vm::solve, enabled = conv != null) { Text("Solve") }
    }

    when (val o = outcome) {
        is CalibrationOutcome.Problem -> Text(o.message, color = MaterialTheme.colorScheme.error)
        is CalibrationOutcome.Solved -> {
            val c = o.calibration
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Line("Scale", "%.8f  (%+.1f ppm)".format(Locale.US, c.scale, c.scalePpm))
                    Line("Rotation", "%.6f°".format(Locale.US, c.rotationDeg))
                    Line("Vertical shift", "%.3f %s".format(Locale.US, c.verticalShift, unit))
                    Line("Slope N / E", "%.1f / %.1f ppm".format(Locale.US, c.slopeNorth * 1e6, c.slopeEast * 1e6))
                    Text("Residuals (local − calibrated, $unit)", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
                    c.residuals.forEach { r ->
                        Text(
                            "%-8s H %s  V %s".format(
                                Locale.US, r.name,
                                r.horizontal?.let { "%.3f".format(Locale.US, it) } ?: "  —  ",
                                r.dHeight?.let { "%+.3f".format(Locale.US, it) } ?: "  —  ",
                            ),
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    c.maxHorizontalResidual?.let { Line("Max horizontal", "%.3f %s".format(Locale.US, it, unit)) }
                    c.maxVerticalResidual?.let { Line("Max vertical", "%.3f %s".format(Locale.US, it, unit)) }
                    o.warnings.forEach { Text("• $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            }
            Button(onClick = vm::apply, modifier = Modifier.fillMaxWidth()) { Text("Apply to job") }
        }
        null -> Unit
    }
    message?.let {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(it, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
            TextButton(onClick = vm::dismiss) { Text("OK") }
        }
    }
    Text(
        "Use 3 or more horizontal and 4 or more vertical points spread around the site, measured with the same geoid you will work with. " +
            "Check the residuals before applying; a bad pair shows up as one large residual.",
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun Line(k: String, v: String) {
    Row {
        Text(k, modifier = Modifier.weight(0.4f))
        Text(v, modifier = Modifier.weight(0.6f), fontFamily = FontFamily.Monospace)
    }
}
