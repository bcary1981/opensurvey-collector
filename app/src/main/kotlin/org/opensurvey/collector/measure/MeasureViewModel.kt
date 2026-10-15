// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.measure

import android.app.Application
import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.opensurvey.collector.session.JobSession
import org.opensurvey.collector.session.Libraries
import org.opensurvey.collector.session.Shots
import org.opensurvey.core.codes.FeatureLibrary
import org.opensurvey.core.codes.Json
import org.opensurvey.core.codes.LibraryImport
import org.opensurvey.core.geodesy.GeoidGrid
import org.opensurvey.core.io.DxfExport
import org.opensurvey.core.io.ExportData
import org.opensurvey.core.io.GeoJsonExport
import org.opensurvey.core.io.KmlExport
import org.opensurvey.core.io.LandXmlExport
import org.opensurvey.core.survey.CheckDeltas
import org.opensurvey.core.survey.ContinuousTrigger
import org.opensurvey.core.survey.AntennaSetup
import org.opensurvey.core.survey.CoordinateSystem
import org.opensurvey.core.survey.GridConverter
import org.opensurvey.core.survey.CsvExport
import org.opensurvey.core.survey.JobInfo
import org.opensurvey.core.survey.JobSettings
import org.opensurvey.core.survey.JobStore
import org.opensurvey.core.survey.LengthUnit
import org.opensurvey.core.survey.MeasureProgress
import org.opensurvey.core.survey.MeasureRequest
import org.opensurvey.core.survey.MeasureSession
import org.opensurvey.core.survey.MeasuredPoint
import org.opensurvey.core.survey.PointNames
import org.opensurvey.core.survey.StoreResult
import org.opensurvey.core.survey.SurveyPoint
import org.opensurvey.core.survey.SurveyStyle
import org.opensurvey.data.job.RoomJobLibrary
import org.opensurvey.platform.gnss.ConnectionState
import org.opensurvey.platform.gnss.GnssHub
import java.io.File
import java.util.Locale

/** What the Measure button area shows. */
sealed interface MeasureUi {
    data object Ready : MeasureUi
    data class Measuring(val progress: MeasureProgress.Collecting?) : MeasureUi
    /** Measurement finished but the name exists: ask before storing. */
    data class ConfirmDuplicate(val point: MeasuredPoint) : MeasureUi
    data class Stored(val summary: String) : MeasureUi
    /** Continuous topo running: points stored so far, and why the last epoch wasn't used. */
    data class Continuous(val stored: Int, val last: String?, val waiting: String?) : MeasureUi
    data class Problem(val message: String) : MeasureUi
}

enum class MeasureMode(val label: String) {
    TOPO("Topo"),
    /** Measure an existing point to check it; never changes it. */
    CHECK("Check"),
    /** Store a point every so many metres / seconds while walking. */
    CONTINUOUS("Continuous"),
}

data class MeasureForm(
    val pointName: String = "1",
    val code: String = "",
    /** Attribute values for the code's library attributes, as typed. */
    val attributes: Map<String, String> = emptyMap(),
    val mode: MeasureMode = MeasureMode.TOPO,
    /** Continuous: distance between points (job unit or metres) and/or seconds. */
    val continuousDistance: String = "5",
    val continuousSeconds: String = "",
    /** As typed, in [antennaUnit]. */
    val antennaHeight: String = "2.000",
    val antennaUnit: LengthUnit = LengthUnit.METER,
    val style: SurveyStyle = SurveyStyle.TOPO,
)

/** Attributes asked for by every library code in a code field ("MH VALVE" asks for both). */
fun codeAttributes(lib: FeatureLibrary, codeField: String): List<org.opensurvey.core.codes.AttributeDef> =
    org.opensurvey.core.codes.CodeParser.parse(codeField, lib).features
        .flatMap { it.feature?.attributes.orEmpty() }
        .distinctBy { it.name }

/** Process-wide job library (one per app process, so job files are opened once). */
object JobLibraryHolder {
    @Volatile private var instance: RoomJobLibrary? = null
    fun get(context: Context): RoomJobLibrary =
        instance ?: synchronized(this) { instance ?: RoomJobLibrary(context).also { instance = it } }
}

@OptIn(ExperimentalCoroutinesApi::class)
class MeasureViewModel(app: Application) : AndroidViewModel(app) {
    private val library = JobLibraryHolder.get(app)
    private val prefs = app.getSharedPreferences("measure", Context.MODE_PRIVATE)

    val jobs: Flow<List<JobInfo>> = library.jobs()

    // The open job is shared with Stakeout, COGO and the map.
    private val _store = JobSession.store
    val store: StateFlow<JobStore?> = _store.asStateFlow()
    val allPoints = JobSession.points
    val featureLibrary: StateFlow<FeatureLibrary?> = JobSession.library.asStateFlow()
    private val libraries = Libraries(app)
    val points: Flow<List<SurveyPoint>> = _store.flatMapLatest { it?.points() ?: flowOf(emptyList()) }

    private val _form = MutableStateFlow(MeasureForm())

    /** Last value used for each attribute name, carried forward to the next point. */
    private var lastAttributes: Map<String, String> = emptyMap()
    val form: StateFlow<MeasureForm> = _form.asStateFlow()

    private val _ui = MutableStateFlow<MeasureUi>(MeasureUi.Ready)
    val ui: StateFlow<MeasureUi> = _ui.asStateFlow()

    private var session: MeasureSession? = null
    private var measureJob: Job? = null

    private val _coordinateSystem = JobSession.coordinateSystem
    val coordinateSystem: StateFlow<CoordinateSystem?> = _coordinateSystem.asStateFlow()

    /** Grid conversion for the open job, or null until its coordinate system is set. */
    private val _converter = JobSession.converter
    val converter: StateFlow<GridConverter?> = _converter.asStateFlow()

    private val geoidDir: File
        get() = File(getApplication<Application>().getExternalFilesDir(null) ?: getApplication<Application>().filesDir, "geoids")

    init {
        viewModelScope.launch {
            // Pick up job files copied in over USB, and repair a lost or damaged job list.
            runCatching { library.refresh() }
            // Reopen the last job after a restart or crash, right where the crew left off.
            prefs.getString(KEY_LAST_JOB, null)?.let { id -> if (_store.value == null) open(id) }
        }
        // Stakeout and COGO move the shared next name on; follow it unless the crew is mid-shot.
        viewModelScope.launch {
            JobSession.nextPointName.collect { n ->
                if (measureJob?.isActive != true && _form.value.pointName != n) _form.value = _form.value.copy(pointName = n)
            }
        }
    }

    // --- Jobs -------------------------------------------------------------------------

    fun createJob(name: String) = viewModelScope.launch {
        runCatching { library.create(name) }
            .onSuccess { open(it.id) }
            .onFailure { _ui.value = MeasureUi.Problem(it.message ?: "Could not create the job") }
    }

    fun openJob(id: String) = viewModelScope.launch { open(id) }

    fun closeJob() = viewModelScope.launch {
        cancelMeasure()
        _store.value?.let { library.close(it.job.id) }
        _store.value = null
        _coordinateSystem.value = null
        _converter.value = null
        JobSession.library.value = null
        prefs.edit().remove(KEY_LAST_JOB).apply()
    }

    private suspend fun open(id: String) {
        val s = runCatching { library.open(id) }.getOrElse {
            prefs.edit().remove(KEY_LAST_JOB).apply()
            _ui.value = MeasureUi.Problem(it.message ?: "Could not open the job")
            return
        }
        _store.value = s
        prefs.edit().putString(KEY_LAST_JOB, id).apply()
        val unit = s.setting(KEY_ANTENNA_UNIT)?.let { runCatching { LengthUnit.valueOf(it) }.getOrNull() } ?: LengthUnit.METER
        val heightM = s.setting(JobSettings.ANTENNA_HEIGHT_M)?.toDoubleOrNull() ?: 2.0
        val next = s.setting(JobSettings.NEXT_POINT_NAME) ?: "1"
        JobSession.nextPointName.value = next
        JobSession.library.value = s.setting(JobSettings.FEATURE_LIBRARY)?.let { libraries.load(it) }
        val lastAttrs = s.setting(JobSettings.LAST_ATTRIBUTES)?.let { parseAttributes(it) }.orEmpty()
        lastAttributes = lastAttrs
        _form.value = MeasureForm(
            pointName = next,
            code = s.setting(JobSettings.LAST_CODE).orEmpty(),
            antennaHeight = formatHeight(unit.fromMeters(heightM)),
            antennaUnit = unit,
            style = SurveyStyle.PRESETS.firstOrNull { it.name == s.setting(JobSettings.STYLE) } ?: SurveyStyle.TOPO,
        )
        _form.value = _form.value.let { it.copy(attributes = defaultsFor(it.code)) }
        syncAntenna()
        applyCoordinateSystem(CoordinateSystem.decode(s.setting(JobSettings.COORDINATE_SYSTEM)))
        _ui.value = MeasureUi.Ready
    }

    // --- Feature library -----------------------------------------------------------------

    fun libraryIds(): List<String> = libraries.list()

    fun importLibrary(uri: Uri) = viewModelScope.launch {
        val (id, result) = runCatching { libraries.import(uri) }.getOrElse {
            return@launch problem("Library not loaded: ${it.message ?: "unreadable file"}")
        }
        useLibrary(id, result)
    }

    fun selectLibrary(id: String?) = viewModelScope.launch {
        val store = _store.value ?: return@launch
        if (id == null) {
            store.putSetting(JobSettings.FEATURE_LIBRARY, "")
            JobSession.library.value = null
            return@launch
        }
        val lib = libraries.load(id) ?: return@launch problem("Library $id can't be read")
        useLibrary(id, LibraryImport(lib, emptyList()))
    }

    private suspend fun useLibrary(id: String, result: LibraryImport) {
        _store.value?.putSetting(JobSettings.FEATURE_LIBRARY, id)
        JobSession.library.value = result.library
        _form.value = _form.value.let { it.copy(attributes = defaultsFor(it.code)) }
        val w = result.warnings
        _ui.value = MeasureUi.Stored(
            "Library \"${result.library.name}\": ${result.library.codes.size} codes" +
                if (w.isEmpty()) "" else ". ${w.size} note(s): " + w.take(3).joinToString("; ") + if (w.size > 3) "…" else "",
        )
    }

    private fun defaultsFor(code: String): Map<String, String> =
        JobSession.library.value?.defaults(code, lastAttributes).orEmpty()

    /** Sets the code; attributes switch to that code's, pre-filled with the last values used. */
    fun setCode(code: String) {
        val f = _form.value
        val lib = JobSession.library.value
        val names = lib?.let { l -> codeAttributes(l, code).map { it.name }.toSet() }.orEmpty()
        val kept = f.attributes.filterKeys { it in names }
        _form.value = f.copy(code = code, attributes = defaultsFor(code) + kept)
    }

    fun setAttribute(name: String, value: String) {
        _form.value = _form.value.let { it.copy(attributes = it.attributes + (name to value)) }
    }

    private fun parseAttributes(json: String): Map<String, String> =
        runCatching { (Json.parse(json) as Map<*, *>).entries.associate { (k, v) -> k.toString() to v.toString() } }.getOrDefault(emptyMap())

    private fun syncAntenna() {
        val f = _form.value
        f.antennaHeight.trim().toDoubleOrNull()?.let { h ->
            runCatching { AntennaSetup(f.antennaUnit.toMeters(h)) }.getOrNull()?.let { JobSession.antenna.value = it }
        }
    }

    // --- Coordinate system ----------------------------------------------------------------

    /** Geoid grids imported on this device, by file name without extension. */
    fun availableGeoids(): List<String> =
        geoidDir.listFiles { f -> f.isFile && f.name.endsWith(".bin") }?.map { it.nameWithoutExtension }?.sorted().orEmpty()

    fun setCoordinateSystem(cs: CoordinateSystem) = viewModelScope.launch {
        val store = _store.value ?: return@launch
        store.putSetting(JobSettings.COORDINATE_SYSTEM, cs.encode())
        applyCoordinateSystem(cs)
    }

    private suspend fun applyCoordinateSystem(cs: CoordinateSystem?) {
        _coordinateSystem.value = cs
        if (cs == null) {
            _converter.value = null
            return
        }
        val geoid = cs.geoidId?.let { id ->
            withContext(Dispatchers.IO) { runCatching { GeoidGrid.open(File(geoidDir, "$id.bin"), id) }.getOrNull() }
                ?: run {
                    _ui.value = MeasureUi.Problem("Geoid \"$id\" isn't on this device. Elevations are ellipsoid heights until it's loaded again.")
                    null
                }
        }
        _converter.value = runCatching { GridConverter(cs, geoid) }.getOrNull()
    }

    /**
     * Copies an NGS geoid grid (.bin) into app storage after checking it really is one.
     * Returns the stored name, or null with a message if the file was rejected.
     */
    suspend fun importGeoid(uri: Uri): String? = withContext(Dispatchers.IO) {
        val app = getApplication<Application>()
        val display = runCatching {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: "geoid.bin"
        val name = display.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9._-]+"), "_").take(40).ifBlank { "geoid" }
        geoidDir.mkdirs()
        val tmp = File(geoidDir, "$name.importing")
        try {
            app.contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                ?: error("Could not read the file")
            GeoidGrid.open(tmp, name) // throws if it isn't an NGS geoid grid
            val dest = File(geoidDir, "$name.bin")
            if (!tmp.renameTo(dest)) error("Could not store the geoid file")
            name
        } catch (e: Exception) {
            tmp.delete()
            _ui.value = MeasureUi.Problem("Not loaded: ${e.message ?: "unreadable geoid file"}")
            null
        }
    }

    // --- Form ---------------------------------------------------------------------------

    fun updateForm(f: MeasureForm) {
        _form.value = f
        syncAntenna()
    }

    /** Cycles m → ift → sft, converting the typed height so the physical height is unchanged. */
    fun cycleAntennaUnit() {
        val f = _form.value
        val next = LengthUnit.entries[(f.antennaUnit.ordinal + 1) % LengthUnit.entries.size]
        val meters = f.antennaHeight.toDoubleOrNull()?.let(f.antennaUnit::toMeters)
        _form.value = f.copy(
            antennaUnit = next,
            antennaHeight = meters?.let { formatHeight(next.fromMeters(it)) } ?: f.antennaHeight,
        )
        syncAntenna()
    }

    // --- Measuring ----------------------------------------------------------------------

    fun measure() {
        if (measureJob?.isActive == true) return
        val store = _store.value ?: return problem("Open a job first")
        val manager = GnssHub.manager.value
        if (manager == null || manager.connection.value !is ConnectionState.Connected) {
            return problem("Connect the receiver first")
        }
        val f = _form.value
        val lib = JobSession.library.value
        val attrs = lib?.let { l -> codeAttributes(l, f.code).mapNotNull { a -> f.attributes[a.name]?.trim()?.takeIf { it.isNotEmpty() }?.let { a.name to it } }.toMap() }.orEmpty()
        lib?.validate(f.code, attrs)?.takeIf { it.isNotEmpty() }?.let { problems ->
            return problem(problems.values.joinToString("; "))
        }
        if (f.mode == MeasureMode.CONTINUOUS) return startContinuous(store, manager, f, attrs)
        val request = try {
            val height = f.antennaHeight.trim().toDoubleOrNull() ?: error("Enter the antenna height")
            MeasureRequest(
                pointName = f.pointName.trim(),
                code = f.code.trim(),
                attributes = attrs,
                antenna = AntennaSetup(f.antennaUnit.toMeters(height)),
                style = f.style,
            )
        } catch (e: IllegalArgumentException) {
            return problem(e.message ?: "Check the inputs")
        } catch (e: IllegalStateException) {
            return problem(e.message ?: "Check the inputs")
        }

        val s = MeasureSession(request)
        session = s
        _ui.value = MeasureUi.Measuring(null)
        measureJob = viewModelScope.launch {
            // A receiver dropout ends the measurement rather than leaving it hanging.
            val watchdog = launch {
                manager.connection.first { it !is ConnectionState.Connected }
                if (!s.isFinished) {
                    s.cancel()
                    _ui.value = MeasureUi.Problem("Receiver link lost during the measurement")
                    measureJob?.cancel()
                }
            }
            manager.epochs
                .takeWhile { !s.isFinished }
                .collect { epoch ->
                    when (val p = s.onEpoch(epoch)) {
                        is MeasureProgress.Collecting -> _ui.value = MeasureUi.Measuring(p)
                        is MeasureProgress.Failed -> _ui.value = MeasureUi.Problem(p.reason)
                        is MeasureProgress.Completed -> {
                            watchdog.cancel() // the shot is in hand; storing doesn't need the link
                            if (f.mode == MeasureMode.CHECK) saveCheck(store, p.point)
                            else save(store, p.point, addToExisting = false)
                        }
                    }
                }
            watchdog.cancel()
        }
    }

    fun cancelMeasure() {
        session?.cancel()
        measureJob?.cancel()
        if (_ui.value is MeasureUi.Measuring || _ui.value is MeasureUi.Continuous) _ui.value = MeasureUi.Ready
    }

    /** Check shot: stored as a check observation, compared with the point's coordinates. */
    private suspend fun saveCheck(store: JobStore, point: MeasuredPoint) {
        val name = point.request.pointName
        val existing = JobSession.find(allPoints.value, name)
        if (existing == null) return problem("There is no point $name to check. Nothing stored.")
        runCatching { store.storeCheck(point) }.getOrElse { return problem("NOT STORED: ${it.message}") }
        Shots.beep()
        val conv = _converter.value
        val d = conv?.let { CheckDeltas.of(existing, it.convert(point.latitude, point.longitude, point.groundEllipsoidHeight)) }
        val u = conv?.system?.unit?.symbol.orEmpty()
        _ui.value = MeasureUi.Stored(
            if (d == null) "Check on $name stored (no grid comparison without a coordinate system)"
            else "Check $name: ΔN %.3f ΔE %.3f%s · horizontal %.3f %s".format(
                Locale.US, d.dNorth, d.dEast, d.dElevation?.let { " ΔZ %.3f".format(Locale.US, it) } ?: "", d.horizontal, u,
            ),
        )
    }

    /** Continuous topo: one-epoch points at a set spacing until stopped. */
    private fun startContinuous(store: JobStore, manager: org.opensurvey.platform.gnss.GnssConnectionManager, f: MeasureForm, attrs: Map<String, String>) {
        val unit = _converter.value?.system?.unit ?: LengthUnit.METER
        val trigger = try {
            ContinuousTrigger(
                distanceMeters = f.continuousDistance.trim().toDoubleOrNull()?.let(unit::toMeters),
                interval = f.continuousSeconds.trim().toDoubleOrNull()?.let { java.time.Duration.ofMillis((it * 1000).toLong()) },
            )
        } catch (e: IllegalArgumentException) {
            return problem(e.message ?: "Check the continuous settings")
        }
        val height = f.antennaHeight.trim().toDoubleOrNull() ?: return problem("Enter the antenna height")
        val antenna = runCatching { AntennaSetup(f.antennaUnit.toMeters(height)) }.getOrElse { return problem(it.message ?: "Check the antenna height") }
        var count = 0
        var lastName: String? = null
        _ui.value = MeasureUi.Continuous(0, null, null)
        measureJob = viewModelScope.launch {
            val watchdog = launch {
                manager.connection.first { it !is ConnectionState.Connected }
                _ui.value = MeasureUi.Problem("Receiver link lost: continuous topo stopped after $count point(s)")
                measureJob?.cancel()
            }
            manager.epochs.collect { e ->
                val lat = e.latitude ?: return@collect
                val lon = e.longitude ?: return@collect
                val now = java.time.Instant.now()
                if (!trigger.isDue(lat, lon, now)) return@collect
                val name = JobSession.nextPointName.value
                val req = runCatching {
                    MeasureRequest(name, f.code.trim(), attrs, antenna, ContinuousTrigger.STYLE)
                }.getOrElse { _ui.value = MeasureUi.Problem(it.message ?: "Bad point name"); measureJob?.cancel(); return@collect }
                when (val p = MeasureSession(req).onEpoch(e)) {
                    is MeasureProgress.Completed -> {
                        val r = runCatching { store.store(p.point) }.getOrNull()
                        if (r is StoreResult.Stored) {
                            trigger.stored(lat, lon, now)
                            count++
                            lastName = name
                            val next = PointNames.nextFree(name, store.pointNames())
                            store.putSetting(JobSettings.NEXT_POINT_NAME, next)
                            JobSession.nextPointName.value = next
                            _ui.value = MeasureUi.Continuous(count, lastName, null)
                        } else {
                            // Name taken: move on to a free one and try at the next epoch.
                            JobSession.nextPointName.value = PointNames.nextFree(name, store.pointNames())
                        }
                    }
                    is MeasureProgress.Collecting -> _ui.value = MeasureUi.Continuous(count, lastName, p.lastRejection?.message)
                    is MeasureProgress.Failed -> _ui.value = MeasureUi.Continuous(count, lastName, p.reason)
                }
            }
            watchdog.cancel()
        }
    }

    /** Duplicate name answered: store as another observation of the same point. */
    fun storeAsAnotherObservation() {
        val pending = (_ui.value as? MeasureUi.ConfirmDuplicate)?.point ?: return
        val store = _store.value ?: return
        viewModelScope.launch { save(store, pending, addToExisting = true) }
    }

    /** Duplicate name answered: store under the next free name instead. */
    fun storeUnderNewName() {
        val pending = (_ui.value as? MeasureUi.ConfirmDuplicate)?.point ?: return
        val store = _store.value ?: return
        viewModelScope.launch {
            val newName = PointNames.nextFree(pending.request.pointName, store.pointNames())
            save(store, pending.copy(request = pending.request.copy(pointName = newName)), addToExisting = false)
        }
    }

    fun discardPending() {
        _ui.value = MeasureUi.Problem("Measurement discarded, not stored")
    }

    private suspend fun save(store: JobStore, point: MeasuredPoint, addToExisting: Boolean) {
        val result = try {
            store.store(point, addToExisting)
        } catch (e: Exception) {
            // Nothing was committed: the transaction rolled back. Say so plainly.
            _ui.value = MeasureUi.Problem("NOT STORED: ${e.message ?: e.javaClass.simpleName}")
            return
        }
        when (result) {
            is StoreResult.NameExists -> _ui.value = MeasureUi.ConfirmDuplicate(point)
            is StoreResult.Stored -> {
                // Confirm only now, after the commit returned.
                beep()
                val req = point.request
                val next = PointNames.nextFree(result.pointName, store.pointNames())
                store.putSetting(JobSettings.NEXT_POINT_NAME, next)
                JobSession.nextPointName.value = next
                store.putSetting(JobSettings.LAST_CODE, req.code)
                if (req.attributes.isNotEmpty()) {
                    lastAttributes = lastAttributes + req.attributes
                    store.putSetting(JobSettings.LAST_ATTRIBUTES, Json.write(lastAttributes, indent = ""))
                }
                store.putSetting(JobSettings.ANTENNA_HEIGHT_M, req.antenna.heightToArpMeters.toString())
                store.putSetting(JobSettings.STYLE, req.style.name)
                store.putSetting(KEY_ANTENNA_UNIT, _form.value.antennaUnit.name)
                _form.value = _form.value.let { it.copy(pointName = next, attributes = defaultsFor(it.code)) }
                _ui.value = MeasureUi.Stored(summary(result.pointName, point, result.isNewPoint))
            }
        }
    }

    // --- Points -------------------------------------------------------------------------

    fun deletePoint(name: String, reason: String) = viewModelScope.launch {
        val store = _store.value ?: return@launch
        if (store.deletePoint(name, reason.ifBlank { "Deleted in the field" })) {
            _ui.value = MeasureUi.Stored("Deleted $name (kept in the job history)")
        }
    }

    enum class ExportFormat(val label: String, val extension: String, val mime: String, val suffix: String, val needsGrid: Boolean) {
        PNEZD("PNEZD (Point, Northing, Easting, Elevation, Attribute)", "csv", "text/csv", "_PNEZD", true),
        DXF("DXF drawing (points, linework, arcs)", "dxf", "application/dxf", "", true),
        LANDXML("LandXML 1.2 (points and linework)", "xml", "application/xml", "", true),
        KML("KML for Google Earth", "kml", "application/vnd.google-earth.kml+xml", "", true),
        GEOJSON("GeoJSON (GIS)", "geojson", "application/geo+json", "", true),
        GEODETIC("Latitude / longitude / ellipsoid height (CSV)", "csv", "text/csv", "_geodetic", false),
    }

    /** Grid formats need the job's coordinate system. */
    fun canExport(format: ExportFormat): Boolean = !format.needsGrid || _converter.value != null

    fun exportCsv(uri: Uri, format: ExportFormat) = viewModelScope.launch {
        val store = _store.value ?: return@launch
        val points = store.points().first()
        val conv = _converter.value
        val all = org.opensurvey.core.survey.JobPoints.combine(points, store.keyedPoints().first(), conv)
        fun data(): ExportData = ExportData.build(
            store.job.name, all, JobSession.library.value, conv?.system?.unit, conv?.outputEpsg,
            conv?.let { c -> { n: Double, e: Double -> c.toGeodetic(n, e, null).let { g -> g.latitude to g.longitude } } },
        )
        val (text, note) = when (format) {
            ExportFormat.PNEZD -> {
                val c = conv ?: return@launch problem("Set the job's coordinate system before exporting PNEZD")
                val out = CsvExport.pnezdAll(all)
                val heights = if (out.ellipsoidHeightPoints.isEmpty()) "" else
                    " ${out.ellipsoidHeightPoints.size} point(s) have ellipsoid heights, not elevations (no geoid coverage)."
                out.text to "Exported ${all.count { it.hasGrid }} points as PNEZD in ${unitName(c.system.unit)}.$heights"
            }
            ExportFormat.GEODETIC -> CsvExport.geodetic(points) to "Exported ${points.size} measured points as latitude/longitude"
            ExportFormat.DXF -> data().let { d -> DxfExport.write(d) to "Exported ${d.gridPoints.size} points and ${d.linework.size} lines to DXF" }
            ExportFormat.LANDXML -> data().let { d -> LandXmlExport.write(d) to "Exported ${d.gridPoints.size} points and ${d.linework.size} lines to LandXML" }
            ExportFormat.KML -> data().let { d -> KmlExport.write(d) to "Exported ${d.points.size} points and ${d.linework.size} lines to KML" }
            ExportFormat.GEOJSON -> data().let { d -> GeoJsonExport.write(d) to "Exported ${d.points.size} points and ${d.linework.size} lines to GeoJSON" }
        }
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                getApplication<Application>().contentResolver.openOutputStream(uri, "wt")?.use {
                    it.write(text.toByteArray(Charsets.UTF_8))
                } ?: error("Could not open the destination")
            }
        }
        _ui.value = ok.fold(
            onSuccess = { MeasureUi.Stored(note) },
            onFailure = { MeasureUi.Problem("Export failed: ${it.message}") },
        )
    }

    /**
     * Imports design points from a CSV file as keyed points in the job's grid. Names already in
     * the job are skipped and reported, never overwritten.
     */
    fun importPoints(uri: Uri, order: org.opensurvey.core.io.CsvImport.Order) = viewModelScope.launch {
        _store.value ?: return@launch problem("Open a job first")
        val app = getApplication<Application>()
        val text = withContext(Dispatchers.IO) {
            runCatching { app.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull()
        } ?: return@launch problem("Could not read the file")
        val fileName = runCatching {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: "file"
        val parsed = withContext(Dispatchers.Default) { org.opensurvey.core.io.CsvImport.parse(text, order) }
        var stored = 0
        val skipped = ArrayList<String>()
        for (p in parsed.points) {
            val r = runCatching {
                JobSession.storeKeyed(p.name, p.northing, p.easting, p.elevation, p.code, org.opensurvey.core.survey.PointSource.IMPORTED, "Imported from $fileName")
            }.getOrNull()
            if (r is StoreResult.Stored) stored++ else skipped += p.name
        }
        val notes = buildList {
            if (skipped.isNotEmpty()) add("${skipped.size} name(s) already in the job, skipped: " + skipped.take(5).joinToString(" ") + if (skipped.size > 5) "…" else "")
            if (parsed.problems.isNotEmpty()) add("${parsed.problems.size} line(s) not read: " + parsed.problems.take(3).joinToString("; ") + if (parsed.problems.size > 3) "…" else "")
            if (_converter.value == null) add("No coordinate system yet: the points are kept as typed in the file")
        }
        _ui.value = MeasureUi.Stored("Imported $stored point(s) from $fileName" + if (notes.isEmpty()) "" else ". " + notes.joinToString(". "))
    }

    fun dismissMessage() {
        if (_ui.value is MeasureUi.Stored || _ui.value is MeasureUi.Problem) _ui.value = MeasureUi.Ready
    }

    private fun problem(message: String) {
        _ui.value = MeasureUi.Problem(message)
    }

    private fun summary(name: String, p: MeasuredPoint, isNew: Boolean): String {
        val h = p.horizontalSigma?.let { "H %.3f".format(Locale.US, it) } ?: "H —"
        val v = p.verticalSigma?.let { "V %.3f".format(Locale.US, it) } ?: "V —"
        val what = if (isNew) "Stored $name" else "Added observation to $name"
        return "$what · $h $v m · ${p.epochs.size} epochs" + if (p.restarts > 0) " · ${p.restarts} restart(s)" else ""
    }

    private fun beep() {
        runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 90)
            tone.startTone(ToneGenerator.TONE_PROP_ACK, 200)
            viewModelScope.launch {
                kotlinx.coroutines.delay(400)
                tone.release()
            }
        }
    }

    override fun onCleared() {
        session?.cancel()
    }

    companion object {
        fun unitName(u: LengthUnit): String = when (u) {
            LengthUnit.US_SURVEY_FOOT -> "US survey feet"
            LengthUnit.INTERNATIONAL_FOOT -> "international feet"
            LengthUnit.METER -> "metres"
        }

        private const val KEY_LAST_JOB = "last_job_id"
        private const val KEY_ANTENNA_UNIT = "antenna_unit"

        fun formatHeight(v: Double): String = "%.3f".format(Locale.US, v)
    }
}
