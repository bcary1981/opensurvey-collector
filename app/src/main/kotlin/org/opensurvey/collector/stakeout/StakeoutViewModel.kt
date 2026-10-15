// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.stakeout

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.opensurvey.collector.session.JobSession
import org.opensurvey.collector.session.Rover
import org.opensurvey.collector.session.Shots
import org.opensurvey.core.cogo.Coord
import org.opensurvey.core.cogo.LineSegment
import org.opensurvey.core.cogo.LineStakeDeltas
import org.opensurvey.core.cogo.Polyline
import org.opensurvey.core.cogo.StakeDeltas
import org.opensurvey.core.cogo.Stakeout
import org.opensurvey.core.survey.JobPoint
import org.opensurvey.core.survey.JobSettings
import org.opensurvey.core.survey.LengthUnit
import org.opensurvey.core.survey.MeasureProgress
import org.opensurvey.core.survey.MeasureRequest
import org.opensurvey.core.survey.MeasureSession
import org.opensurvey.core.survey.PointNames
import org.opensurvey.core.survey.StoreResult
import org.opensurvey.core.survey.SurveyStyle
import java.util.Locale

enum class StakeMode(val label: String) { POINT("Point"), LINE("Line"), ALIGNMENT("Alignment"), SURFACE("Surface") }

/** Which way "up" is on the bullseye and how deltas are worded. */
enum class StakeReference { TRAVEL, NORTH }

data class StakeSetup(
    val mode: StakeMode = StakeMode.POINT,
    val target: String = "",
    val lineStart: String = "",
    val lineEnd: String = "",
    /** Horizontal tolerance in the job unit, as typed. */
    val tolerance: String = "",
    val reference: StakeReference = StakeReference.TRAVEL,
    /** Station and offset to stake along the line; blank = just show where the rod is. */
    val station: String = "",
    val offset: String = "",
    val alignment: String = "",
    val surface: String = "",
)

sealed interface StakeView {
    data class Message(val text: String) : StakeView
    data class ToPoint(val target: JobPoint, val d: StakeDeltas, val rover: Rover, val onTarget: Boolean) : StakeView
    data class ToLine(val d: LineStakeDeltas, val rover: Rover, val toTarget: StakeDeltas?, val onTarget: Boolean) : StakeView
    /** Rod relative to an alignment; cut/fill against the profile at its station (centreline grade). */
    data class ToAlignment(
        val name: String,
        val station: Double,
        val offset: Double,
        val onAlignment: Boolean,
        val designElevation: Double?,
        val cutFill: Double?,
        val rover: Rover,
        val toTarget: StakeDeltas?,
        val onTarget: Boolean,
    ) : StakeView
    /** Cut/fill against a surface under the rod. */
    data class OnSurface(val name: String, val designElevation: Double?, val cutFill: Double?, val rover: Rover) : StakeView
}

sealed interface StakeShot {
    data object Idle : StakeShot
    data class Measuring(val accepted: Int, val required: Int, val waiting: String?) : StakeShot
    data class Done(val text: String, val ok: Boolean) : StakeShot
}

class StakeoutViewModel(app: Application) : AndroidViewModel(app) {
    private val _setup = MutableStateFlow(StakeSetup())
    val setup: StateFlow<StakeSetup> = _setup.asStateFlow()

    private val _shot = MutableStateFlow<StakeShot>(StakeShot.Idle)
    val shot: StateFlow<StakeShot> = _shot.asStateFlow()
    private var shotJob: Job? = null

    /** Recent rover positions for the direction of travel. */
    private val trail = ArrayDeque<Coord>()

    val points: StateFlow<List<JobPoint>> = JobSession.points

    val design: StateFlow<org.opensurvey.collector.session.Design> = JobSession.design

    val view: StateFlow<StakeView> = combine(_setup, JobSession.points, JobSession.rover, JobSession.converter, JobSession.design) { s, pts, rover, conv, design ->
        compute(s, pts, rover, conv?.system?.unit, design)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StakeView.Message("Pick a point to stake"))

    init {
        // A point picked on the map arrives here.
        viewModelScope.launch {
            JobSession.stakeTarget.collect { t ->
                if (t != null) {
                    _setup.value = _setup.value.copy(mode = StakeMode.POINT, target = t)
                    JobSession.stakeTarget.value = null
                }
            }
        }
    }

    fun update(s: StakeSetup) {
        _setup.value = s
    }

    fun tolerance(unit: LengthUnit?): Double =
        _setup.value.tolerance.toDoubleOrNull()?.takeIf { it > 0 } ?: defaultTolerance(unit)

    private fun compute(s: StakeSetup, pts: List<JobPoint>, rover: Rover?, unit: LengthUnit?, design: org.opensurvey.collector.session.Design): StakeView {
        if (JobSession.store.value == null) return StakeView.Message("Open a job on the Measure tab first")
        if (unit == null) return StakeView.Message("Set the job's coordinate system on the Measure tab")
        if (rover == null) return StakeView.Message("Waiting for a position from the receiver")
        val here = rover.coord
        if (trail.isEmpty() || trail.last().horizontalDistanceTo(here) > 0.05) {
            trail.addLast(here)
            while (trail.size > 20) trail.removeFirst()
        }
        val travel = if (s.reference == StakeReference.TRAVEL) Stakeout.travelAzimuth(trail.toList(), minMove = unit.fromMeters(0.3)) else null
        val tol = s.tolerance.toDoubleOrNull()?.takeIf { it > 0 } ?: defaultTolerance(unit)
        return when (s.mode) {
            StakeMode.POINT -> {
                val t = JobSession.find(pts, s.target) ?: return StakeView.Message(if (s.target.isBlank()) "Pick a point to stake" else "No point ${s.target}")
                if (!t.hasGrid) return StakeView.Message("${t.name} has no grid coordinates")
                val d = Stakeout.toPoint(here, Coord(t.northing!!, t.easting!!, t.elevation), travel)
                StakeView.ToPoint(t, d, rover, d.isOnTarget(tol))
            }
            StakeMode.LINE -> {
                val a = JobSession.find(pts, s.lineStart)
                val b = JobSession.find(pts, s.lineEnd)
                if (a == null || b == null || !a.hasGrid || !b.hasGrid) return StakeView.Message("Pick the line's start and end points")
                if (a.name == b.name) return StakeView.Message("Start and end must be different points")
                val line = Polyline(listOf(LineSegment(Coord(a.northing!!, a.easting!!, a.elevation), Coord(b.northing!!, b.easting!!, b.elevation))))
                val d = Stakeout.toItem(here, line)
                val sta = s.station.toDoubleOrNull()
                val target = sta?.let { Stakeout.stationOffsetTarget(line, it, s.offset.toDoubleOrNull() ?: 0.0) }
                val toTarget = target?.let { Stakeout.toPoint(here, it, travel) }
                val on = toTarget?.isOnTarget(tol) ?: (kotlin.math.abs(d.offset) <= tol && !d.outsideItem)
                StakeView.ToLine(d, rover, toTarget, on)
            }
            StakeMode.ALIGNMENT -> {
                val a = design.alignment(s.alignment) ?: design.alignments.firstOrNull()
                    ?: return StakeView.Message("No alignments in this job: Measure → Files → Import design")
                val so = a.horizontal.locate(here)
                val z = a.elevationAt(so.station)
                val sta = s.station.toDoubleOrNull()
                val target = sta?.let { a.pointAt(it, s.offset.toDoubleOrNull() ?: 0.0) }
                val toTarget = target?.let { Stakeout.toPoint(here, it, travel) }
                val on = toTarget?.isOnTarget(tol) ?: false
                StakeView.ToAlignment(a.name, so.station, so.offset, so.onAlignment, z, z?.let { rover.elevation - it }, rover, toTarget, on)
            }
            StakeMode.SURFACE -> {
                val sf = design.surface(s.surface) ?: design.surfaces.firstOrNull()
                    ?: return StakeView.Message("No surfaces in this job: Measure → Files → Import design")
                val z = sf.elevationAt(rover.northing, rover.easting)
                StakeView.OnSurface(sf.name, z, z?.let { rover.elevation - it }, rover)
            }
        }
    }

    /**
     * Measures the as-staked point and stores it under the next point name, with the design
     * point, the deltas and cut/fill as attributes.
     */
    fun storeAsStaked() {
        if (shotJob?.isActive == true) return
        val store = JobSession.store.value ?: return done("Open a job first", false)
        val manager = Shots.connectedManager() ?: return done("Connect the receiver first", false)
        val conv = JobSession.converter.value ?: return done("Set the coordinate system first", false)
        val v = view.value
        val name = JobSession.nextPointName.value
        val (code, design) = when (v) {
            is StakeView.ToPoint -> "STAKE ${v.target.name}" to v.target
            is StakeView.ToLine -> "STAKE LINE" to null
            is StakeView.ToAlignment -> "STAKE ${v.name}" to null
            is StakeView.OnSurface -> "STAKE ${v.name}" to null
            is StakeView.Message -> return done(v.text, false)
        }
        val request = try {
            MeasureRequest(pointName = name, code = code, antenna = JobSession.antenna.value, style = SurveyStyle.TOPO)
        } catch (e: IllegalArgumentException) {
            return done(e.message ?: "Check the point name", false)
        }
        val session = MeasureSession(request)
        _shot.value = StakeShot.Measuring(0, request.style.epochs, null)
        shotJob = viewModelScope.launch {
            val result = Shots.collect(manager, session) { p ->
                _shot.value = StakeShot.Measuring(p.accepted, request.style.epochs, p.lastRejection?.message)
            }
            when (result) {
                is MeasureProgress.Failed -> done(result.reason, false)
                is MeasureProgress.Collecting -> done("Measurement did not finish", false)
                is MeasureProgress.Completed -> {
                    val m = result.point
                    val g = conv.convert(m.latitude, m.longitude, m.groundEllipsoidHeight)
                    val f = { x: Double -> "%.3f".format(Locale.US, x) }
                    val attrs = buildMap {
                        if (design != null && design.hasGrid) {
                            put("stake_point", design.name)
                            put("dN", f(g.northing - design.northing!!))
                            put("dE", f(g.easting - design.easting!!))
                            design.elevation?.let { put("cut_fill", f(g.elevation - it)) }
                        }
                        (v as? StakeView.ToLine)?.let {
                            val s = _setup.value
                            put("stake_line", "${s.lineStart}-${s.lineEnd}")
                            put("station", f(it.d.station))
                            put("offset", f(it.d.offset))
                            it.d.cutFill?.let { cf -> put("cut_fill", f(cf)) }
                        }
                        (v as? StakeView.ToAlignment)?.let {
                            // Station, offset and cut/fill of the stored shot itself, not of the moment before.
                            val a = JobSession.design.value.alignment(it.name)
                            val so = a?.horizontal?.locate(org.opensurvey.core.cogo.Coord(g.northing, g.easting))
                            put("stake_line", it.name)
                            so?.let { x -> put("station", f(x.station)); put("offset", f(x.offset)) }
                            so?.let { x -> a?.elevationAt(x.station) }?.let { z -> put("design_z", f(z)); put("cut_fill", f(g.elevation - z)) }
                        }
                        (v as? StakeView.OnSurface)?.let {
                            put("stake_surface", it.name)
                            JobSession.design.value.surface(it.name)?.elevationAt(g.northing, g.easting)?.let { z ->
                                put("design_z", f(z)); put("cut_fill", f(g.elevation - z))
                            }
                        }
                    }
                    val point = m.copy(request = m.request.copy(attributes = attrs))
                    val r = runCatching { store.store(point) }.getOrElse { return@launch done("NOT STORED: ${it.message}", false) }
                    when (r) {
                        is StoreResult.NameExists -> done("$name is already used; change the next point name on Measure", false)
                        is StoreResult.Stored -> {
                            Shots.beep()
                            val next = PointNames.nextFree(name, store.pointNames())
                            store.putSetting(JobSettings.NEXT_POINT_NAME, next)
                            JobSession.nextPointName.value = next
                            done("Stored $name" + (attrs["dN"]?.let { " · dN $it dE ${attrs["dE"]}" } ?: "") +
                                (attrs["cut_fill"]?.let { " · cut/fill $it" } ?: ""), true)
                        }
                    }
                }
            }
        }
    }

    fun cancelShot() {
        shotJob?.cancel()
        _shot.value = StakeShot.Idle
    }

    fun dismissShot() {
        if (_shot.value is StakeShot.Done) _shot.value = StakeShot.Idle
    }

    private fun done(text: String, ok: Boolean) {
        _shot.value = StakeShot.Done(text, ok)
    }

    /** Stakes the next point by name ("101" after "100"), keeping the crew moving. */
    fun nextTarget() {
        val s = _setup.value
        val names = points.value.map { it.name }.toSet()
        var candidate = s.target
        repeat(500) {
            candidate = PointNames.next(candidate)
            if (candidate in names) {
                _setup.value = s.copy(target = candidate)
                return
            }
        }
    }

    companion object {
        fun defaultTolerance(unit: LengthUnit?): Double = when (unit) {
            LengthUnit.METER, null -> 0.02
            else -> 0.07
        }
    }
}
