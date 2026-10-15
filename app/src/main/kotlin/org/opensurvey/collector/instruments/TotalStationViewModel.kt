// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.instruments

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.opensurvey.collector.session.JobSession
import org.opensurvey.collector.session.Shots
import org.opensurvey.core.cogo.Angles
import org.opensurvey.core.cogo.BacksightCheck
import org.opensurvey.core.cogo.Conventional
import org.opensurvey.core.cogo.Coord
import org.opensurvey.core.cogo.ResectionResult
import org.opensurvey.core.cogo.StakeDeltas
import org.opensurvey.core.cogo.Stakeout
import org.opensurvey.core.cogo.StationSetup
import org.opensurvey.core.cogo.TsReading
import org.opensurvey.core.geodesy.ScaleFactors
import org.opensurvey.core.instruments.GeoCom
import org.opensurvey.core.instruments.GeoComLink
import org.opensurvey.core.instruments.TpsMeasurement
import org.opensurvey.core.survey.JobPoint
import org.opensurvey.core.survey.JobSettings
import org.opensurvey.core.survey.PointNames
import org.opensurvey.core.survey.PointSource
import org.opensurvey.core.survey.StoreResult
import java.util.Locale

/** The total station link, one per app process. */
object TotalStation {
    val link = SerialLink()
    val geoCom = GeoCom(GeoComLink { request, timeout -> link.exchange(request, timeout) })
}

/** A station setup as used, with where it came from. */
data class ActiveSetup(val stationName: String, val setup: StationSetup, val how: String)

/** Deltas from the measured prism to the stake point, also in instrument terms. */
data class TsStake(
    val target: JobPoint,
    val deltas: StakeDeltas,
    /** Positive: move away from the instrument. */
    val goOut: Double,
    /** Positive: move right as seen from the instrument. */
    val goRight: Double,
)

class TotalStationViewModel(app: Application) : AndroidViewModel(app) {
    private val _setup = MutableStateFlow<ActiveSetup?>(null)
    val setup: StateFlow<ActiveSetup?> = _setup.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _message = MutableStateFlow<Pair<String, Boolean>?>(null)
    val message: StateFlow<Pair<String, Boolean>?> = _message.asStateFlow()

    private val _backsight = MutableStateFlow<BacksightCheck?>(null)
    val backsight: StateFlow<BacksightCheck?> = _backsight.asStateFlow()

    /** Readings collected for a resection: point name, reading. */
    private val _resectionReadings = MutableStateFlow<List<Pair<String, TsReading>>>(emptyList())
    val resectionReadings: StateFlow<List<Pair<String, TsReading>>> = _resectionReadings.asStateFlow()

    private val _resection = MutableStateFlow<ResectionResult?>(null)
    val resection: StateFlow<ResectionResult?> = _resection.asStateFlow()

    private val _stake = MutableStateFlow<TsStake?>(null)
    val stake: StateFlow<TsStake?> = _stake.asStateFlow()

    private val _last = MutableStateFlow<TpsMeasurement?>(null)
    val last: StateFlow<TpsMeasurement?> = _last.asStateFlow()

    private var loadedFor: String? = null

    fun load() = viewModelScope.launch {
        val store = JobSession.store.value ?: return@launch
        if (loadedFor == store.job.id) return@launch
        loadedFor = store.job.id
        _setup.value = decode(store.setting(KEY_SETUP))
    }

    private fun points() = JobSession.points.value

    private fun coord(name: String): Coord? =
        JobSession.find(points(), name)?.takeIf { it.hasGrid }?.let { Coord(it.northing!!, it.easting!!, it.elevation) }

    /** Combined scale factor at a grid point: ground distances times this give grid distances. */
    fun combinedFactorAt(name: String): Double? {
        val c = coord(name) ?: return null
        val conv = JobSession.converter.value ?: return null
        val g = conv.toGeodetic(c.n, c.e, c.z)
        return ScaleFactors.combinedFactor(conv.projectionDef.create(), g.latitude, g.longitude, g.ellipsoidHeight ?: 0.0)
    }

    private suspend fun read(targetHeight: Double): TsReading? {
        val m = runCatching { withContext(Dispatchers.IO) { TotalStation.geoCom.measure() } }.getOrElse {
            fail(it.message ?: "Measurement failed"); return null
        }
        _last.value = m
        if (m.slopeDistance == null) { fail("No distance: aim at the prism and measure again"); return null }
        if (m.warningCode != null) _message.value = "Instrument warning ${m.warningCode}: reading may be less accurate" to false
        // The instrument reports metres; the job works in its own unit.
        val unit = JobSession.converter.value?.system?.unit ?: org.opensurvey.core.survey.LengthUnit.METER
        return TsReading(m.hz, m.zenith, unit.fromMeters(m.slopeDistance), targetHeight)
    }

    // --- Setup ------------------------------------------------------------------------------

    fun measureBacksight(station: String, hi: Double, backsight: String, ht: Double, scale: Double) = work {
        val st = coord(station) ?: return@work fail("No grid point $station")
        val bs = coord(backsight) ?: return@work fail("No grid point $backsight")
        val r = read(ht) ?: return@work
        val chk = Conventional.backsight(st, hi, bs, r, scale)
        _backsight.value = chk
        pendingSetup = ActiveSetup(station, StationSetup(st, hi, chk.orientation, scale), "backsight $backsight")
    }

    private var pendingSetup: ActiveSetup? = null

    fun acceptBacksight() = viewModelScope.launch {
        pendingSetup?.let { use(it) }
        _backsight.value = null
    }

    fun measureResectionPoint(name: String, ht: Double) = work {
        coord(name) ?: return@work fail("No grid point $name")
        val r = read(ht) ?: return@work
        _resectionReadings.value = _resectionReadings.value.filter { it.first != name } + (name to r)
        _resection.value = null
    }

    fun removeResectionPoint(name: String) {
        _resectionReadings.value = _resectionReadings.value.filter { it.first != name }
        _resection.value = null
    }

    fun solveResection(hi: Double, scale: Double) {
        val rs = _resectionReadings.value
        val known = rs.mapNotNull { (n, _) -> coord(n)?.let { n to it } }
        if (known.size != rs.size) return fail("A resection point has no grid coordinates")
        _resection.value = runCatching { Conventional.resection(known, rs.map { it.second }, hi, scale) }.getOrElse { return fail(it.message ?: "Resection failed") }
    }

    /** Uses the resection; stores the station as a computed point when [stationName] is given. */
    fun acceptResection(stationName: String) = viewModelScope.launch {
        val r = _resection.value ?: return@launch
        val name = stationName.ifBlank { JobSession.nextPointName.value }
        val stored = runCatching {
            JobSession.storeKeyed(name, r.setup.station.n, r.setup.station.e, r.setup.station.z, "STN", PointSource.COMPUTED,
                "Resection from " + _resectionReadings.value.joinToString(" ") { it.first })
        }.getOrNull()
        if (stored !is StoreResult.Stored) return@launch fail("Could not store station $name (name in use?)")
        advanceName(name)
        use(ActiveSetup(name, r.setup, "resection"))
        _resectionReadings.value = emptyList()
        _resection.value = null
    }

    private suspend fun use(a: ActiveSetup) {
        _setup.value = a
        JobSession.store.value?.putSetting(KEY_SETUP, encode(a))
        _message.value = "Station ${a.stationName} set up (${a.how})" to true
    }

    // --- Measure and stake ------------------------------------------------------------------

    fun measureAndStore(code: String, ht: Double) = work {
        val a = _setup.value ?: return@work fail("Set up the station first")
        val r = read(ht) ?: return@work
        val p = a.setup.reduce(r) ?: return@work fail("No distance")
        val name = JobSession.nextPointName.value
        val f = { v: Double -> "%.5f".format(Locale.US, v) }
        val res = JobSession.storeKeyed(
            name, p.n, p.e, p.z, code, PointSource.COMPUTED, "Total station from ${a.stationName}",
            attributes = mapOf(
                "ts_station" to a.stationName, "hz" to f(r.hz), "zenith" to f(r.zenith),
                "sd" to "%.4f".format(Locale.US, r.slopeDistance), "ht" to "%.3f".format(Locale.US, ht),
                "hi" to "%.3f".format(Locale.US, a.setup.instrumentHeight),
            ),
        )
        if (res is StoreResult.Stored) {
            Shots.beep()
            advanceName(name)
            _message.value = "Stored $name  N %.3f E %.3f%s".format(Locale.US, p.n, p.e, p.z?.let { " Z %.3f".format(Locale.US, it) } ?: "") to true
        } else fail("$name is already used")
    }

    fun turnTo(targetName: String, ht: Double) = work {
        val a = _setup.value ?: return@work fail("Set up the station first")
        val t = coord(targetName) ?: return@work fail("No grid point $targetName")
        val hz = a.setup.hzTo(t)
        val z = a.setup.zenithTo(t, ht) ?: 90.0
        runCatching { withContext(Dispatchers.IO) { TotalStation.geoCom.turnTo(hz, z) } }
            .onSuccess { _message.value = "Turned to $targetName (Hz %.4f°)".format(Locale.US, hz) to true }
            .onFailure { fail("Could not turn: ${it.message}. Turn by hand to Hz %.4f°".format(Locale.US, hz)) }
    }

    fun measureStake(targetName: String, ht: Double) = work {
        val a = _setup.value ?: return@work fail("Set up the station first")
        val target = JobSession.find(points(), targetName)?.takeIf { it.hasGrid } ?: return@work fail("No grid point $targetName")
        val r = read(ht) ?: return@work
        val p = a.setup.reduce(r) ?: return@work
        val tc = Coord(target.northing!!, target.easting!!, target.elevation)
        val d = Stakeout.toPoint(p, tc, Angles.azimuth(a.setup.station, tc))
        _stake.value = TsStake(target, d, goOut = d.goForward ?: 0.0, goRight = d.goRight ?: 0.0)
    }

    private fun advanceName(used: String) = viewModelScope.launch {
        val store = JobSession.store.value ?: return@launch
        if (used == JobSession.nextPointName.value) {
            val next = PointNames.nextFree(used, store.pointNames())
            store.putSetting(JobSettings.NEXT_POINT_NAME, next)
            JobSession.nextPointName.value = next
        }
    }

    private fun work(block: suspend () -> Unit) {
        if (_busy.value) return
        _busy.value = true
        viewModelScope.launch {
            try { block() } finally { _busy.value = false }
        }
    }

    private fun fail(msg: String) {
        _message.value = msg to false
    }

    fun dismiss() {
        _message.value = null
    }

    companion object {
        private const val KEY_SETUP = "ts_setup"
        private fun encode(a: ActiveSetup) = listOf(
            a.stationName, a.setup.station.n, a.setup.station.e, a.setup.station.z ?: "", a.setup.instrumentHeight,
            a.setup.orientation, a.setup.scale, a.how,
        ).joinToString("|")

        private fun decode(s: String?): ActiveSetup? {
            val f = s?.split('|') ?: return null
            if (f.size != 8) return null
            val n = f[1].toDoubleOrNull() ?: return null
            val e = f[2].toDoubleOrNull() ?: return null
            val hi = f[4].toDoubleOrNull() ?: return null
            val o = f[5].toDoubleOrNull() ?: return null
            val k = f[6].toDoubleOrNull() ?: return null
            return ActiveSetup(f[0], StationSetup(Coord(n, e, f[3].toDoubleOrNull()), hi, o, k), f[7])
        }
    }
}
