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
import org.opensurvey.core.geodesy.GeoidGrid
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
    data class Problem(val message: String) : MeasureUi
}

data class MeasureForm(
    val pointName: String = "1",
    val code: String = "",
    /** As typed, in [antennaUnit]. */
    val antennaHeight: String = "2.000",
    val antennaUnit: LengthUnit = LengthUnit.METER,
    val style: SurveyStyle = SurveyStyle.TOPO,
)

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

    private val _store = MutableStateFlow<JobStore?>(null)
    val store: StateFlow<JobStore?> = _store.asStateFlow()
    val points: Flow<List<SurveyPoint>> = _store.flatMapLatest { it?.points() ?: flowOf(emptyList()) }

    private val _form = MutableStateFlow(MeasureForm())
    val form: StateFlow<MeasureForm> = _form.asStateFlow()

    private val _ui = MutableStateFlow<MeasureUi>(MeasureUi.Ready)
    val ui: StateFlow<MeasureUi> = _ui.asStateFlow()

    private var session: MeasureSession? = null
    private var measureJob: Job? = null

    private val _coordinateSystem = MutableStateFlow<CoordinateSystem?>(null)
    val coordinateSystem: StateFlow<CoordinateSystem?> = _coordinateSystem.asStateFlow()

    /** Grid conversion for the open job, or null until its coordinate system is set. */
    private val _converter = MutableStateFlow<GridConverter?>(null)
    val converter: StateFlow<GridConverter?> = _converter.asStateFlow()

    private val geoidDir: File
        get() = File(getApplication<Application>().getExternalFilesDir(null) ?: getApplication<Application>().filesDir, "geoids")

    init {
        viewModelScope.launch {
            // Pick up job files copied in over USB, and repair a lost or damaged job list.
            runCatching { library.refresh() }
            // Reopen the last job after a restart or crash, right where the crew left off.
            prefs.getString(KEY_LAST_JOB, null)?.let { id -> open(id) }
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
        _form.value = MeasureForm(
            pointName = s.setting(JobSettings.NEXT_POINT_NAME) ?: "1",
            code = s.setting(JobSettings.LAST_CODE).orEmpty(),
            antennaHeight = formatHeight(unit.fromMeters(heightM)),
            antennaUnit = unit,
            style = SurveyStyle.PRESETS.firstOrNull { it.name == s.setting(JobSettings.STYLE) } ?: SurveyStyle.TOPO,
        )
        applyCoordinateSystem(CoordinateSystem.decode(s.setting(JobSettings.COORDINATE_SYSTEM)))
        _ui.value = MeasureUi.Ready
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
        val request = try {
            val height = f.antennaHeight.trim().toDoubleOrNull() ?: error("Enter the antenna height")
            MeasureRequest(
                pointName = f.pointName.trim(),
                code = f.code.trim(),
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
                            save(store, p.point, addToExisting = false)
                        }
                    }
                }
            watchdog.cancel()
        }
    }

    fun cancelMeasure() {
        session?.cancel()
        measureJob?.cancel()
        if (_ui.value is MeasureUi.Measuring) _ui.value = MeasureUi.Ready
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
                store.putSetting(JobSettings.LAST_CODE, req.code)
                store.putSetting(JobSettings.ANTENNA_HEIGHT_M, req.antenna.heightToArpMeters.toString())
                store.putSetting(JobSettings.STYLE, req.style.name)
                store.putSetting(KEY_ANTENNA_UNIT, _form.value.antennaUnit.name)
                _form.value = _form.value.copy(pointName = next)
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

    enum class ExportFormat(val label: String, val extension: String) {
        PNEZD("PNEZD (Point, Northing, Easting, Elevation, Attribute)", "csv"),
        GEODETIC("Latitude / longitude / ellipsoid height", "csv"),
    }

    /** PNEZD needs grid coordinates, so it requires the job's coordinate system. */
    fun canExport(format: ExportFormat): Boolean = format != ExportFormat.PNEZD || _converter.value != null

    fun exportCsv(uri: Uri, format: ExportFormat) = viewModelScope.launch {
        val store = _store.value ?: return@launch
        val points = store.points().first()
        val (text, note) = when (format) {
            ExportFormat.PNEZD -> {
                val conv = _converter.value ?: return@launch problem("Set the job's coordinate system before exporting PNEZD")
                val out = CsvExport.pnezd(points, conv)
                val heights = if (out.ellipsoidHeightPoints.isEmpty()) "" else
                    " ${out.ellipsoidHeightPoints.size} point(s) have ellipsoid heights, not elevations (no geoid coverage)."
                out.text to "Exported ${points.size} points as PNEZD in ${unitName(conv.system.unit)}.$heights"
            }
            ExportFormat.GEODETIC -> CsvExport.geodetic(points) to "Exported ${points.size} points as latitude/longitude"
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
