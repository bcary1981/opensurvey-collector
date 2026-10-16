// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.gnss

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.opensurvey.collector.receiver.savedMake
import org.opensurvey.collector.session.JobSession
import org.opensurvey.core.io.gnss.AntexTypes
import org.opensurvey.core.io.gnss.OpusPlan
import org.opensurvey.core.io.gnss.OpusProcessor
import org.opensurvey.core.io.gnss.OpusReport
import org.opensurvey.core.io.gnss.OpusRules
import org.opensurvey.core.io.gnss.OpusSolution
import org.opensurvey.core.io.gnss.RawFileKind
import org.opensurvey.core.io.gnss.RinexInfo
import org.opensurvey.core.io.gnss.RinexReader
import org.opensurvey.core.io.gnss.RinexStation
import org.opensurvey.core.io.gnss.UbxRinex
import org.opensurvey.core.nmea.receivers.BaseConfig
import org.opensurvey.core.nmea.receivers.BaseSetup
import org.opensurvey.core.nmea.receivers.CommandSet
import org.opensurvey.core.nmea.receivers.SetupCommand
import org.opensurvey.core.survey.AntennaHeight
import org.opensurvey.core.survey.BasePosition
import org.opensurvey.core.survey.GnssStyle
import org.opensurvey.core.survey.Occupation
import org.opensurvey.core.survey.PointSource
import org.opensurvey.core.survey.StoreResult
import org.opensurvey.platform.gnss.ConnectionState
import org.opensurvey.platform.gnss.GnssHub
import org.opensurvey.platform.opus.OpusClient
import org.opensurvey.platform.opus.OpusReply
import org.opensurvey.platform.opus.OpusService
import org.opensurvey.platform.opus.OpusUpload
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.Locale

/** The five OPUS steps, as on the OPUS and receiver makers' upload pages. */
enum class OpusStep(val label: String) { FILE("File"), ANTENNA("Antenna"), OPTIONS("Options"), EMAIL("Email"), SUBMIT("Submit") }

data class OpusDraft(
    val step: OpusStep = OpusStep.FILE,
    val file: File? = null,
    val info: RinexInfo? = null,
    val fileProblem: String? = null,
    val pointName: String = "",
    val antenna: String = "",
    val method: org.opensurvey.core.survey.HeightMethod = org.opensurvey.core.survey.HeightMethod.ARP,
    val measured: String = "",
    val offset: String = "0",
    val radius: String = "0",
    val processor: OpusProcessor? = null,
    val projectId: String = "",
    val email: String = "",
    val sending: Boolean = false,
    val reply: OpusReply? = null,
) {
    val height: AntennaHeight?
        get() = runCatching {
            AntennaHeight(measured.trim().toDouble(), method, offset.trim().toDoubleOrNull() ?: 0.0, radius.trim().toDoubleOrNull() ?: 0.0)
        }.getOrNull()
}

/** A running static / FastStatic / infill occupation. */
data class RunningOccupation(val pointName: String, val startMillis: Long, val minSats: Int, val requiredMinutes: Double?)

class GnssViewModel(app: Application) : AndroidViewModel(app) {
    private val store = GnssStore(app)
    private val opus = OpusClient(userAgent = "OpenSurvey-Collector (Android)")

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()
    fun say(m: String?) { _message.value = m }

    // --- Styles -------------------------------------------------------------------------------

    private val _styles = MutableStateFlow(GnssStyle.PRESETS + store.userStyles())
    val styles: StateFlow<List<GnssStyle>> = _styles.asStateFlow()
    private val _active = MutableStateFlow(_styles.value.firstOrNull { it.name == store.settings().optString("activeStyle") } ?: GnssStyle.RTK_NETWORK)
    val active: StateFlow<GnssStyle> = _active.asStateFlow()
    private val _editing = MutableStateFlow<GnssStyle?>(null)
    val editing: StateFlow<GnssStyle?> = _editing.asStateFlow()

    fun activate(s: GnssStyle) {
        _active.value = s
        store.putSetting("activeStyle", s.name)
        say("Survey style: ${s.name}")
    }

    /** Built-in styles are copied before editing, so they always stay available as shipped. */
    fun edit(s: GnssStyle) {
        _editing.value = if (s.builtIn) s.copy(name = uniqueName(s.name + " (mine)"), builtIn = false) else s
    }

    fun updateDraft(s: GnssStyle) { _editing.value = s }
    fun cancelEdit() { _editing.value = null }

    fun saveDraft(originalName: String?) {
        val d = _editing.value ?: return
        if (d.name.isBlank()) return say("Give the style a name.")
        val others = _styles.value.filter { it.name != originalName }
        if (others.any { it.name.equals(d.name, true) }) return say("A style called ${d.name} already exists.")
        val list = (others.filter { !it.builtIn } + d).sortedBy { it.name.lowercase() }
        store.saveUserStyles(list)
        _styles.value = GnssStyle.PRESETS + list
        _editing.value = null
        if (_active.value.name == originalName || _active.value.name == d.name) activate(d)
        say("Saved ${d.name}.")
    }

    fun delete(s: GnssStyle) {
        if (s.builtIn) return say("Built-in styles can't be deleted.")
        val list = _styles.value.filter { !it.builtIn && it.name != s.name }
        store.saveUserStyles(list)
        _styles.value = GnssStyle.PRESETS + list
        if (_active.value.name == s.name) activate(GnssStyle.RTK_NETWORK)
        say("Deleted ${s.name}.")
    }

    private fun uniqueName(base: String): String {
        var n = base; var i = 2
        while (_styles.value.any { it.name.equals(n, true) }) n = "$base $i".also { i++ }
        return n
    }

    // --- Base ---------------------------------------------------------------------------------

    private val _baseLog = MutableStateFlow<List<String>>(emptyList())
    val baseLog: StateFlow<List<String>> = _baseLog.asStateFlow()

    /** The command set the base will be set up with: what the receiver showed, else the chosen make. */
    suspend fun baseCommandSet(): CommandSet? {
        val detected = GnssHub.receiver.first().commands
        return detected ?: savedMake(getApplication<Application>()).commands.takeIf { it != CommandSet.NONE }
    }

    /** Sets the connected receiver up as a base with the active style's base options. */
    fun startBase(height: AntennaHeight, antennaCode: String) = viewModelScope.launch {
        val style = _active.value
        val opts = style.base ?: return@launch say("${style.name} has no base options. Pick or edit a style with your own base.")
        if (GnssHub.connection.first() !is ConnectionState.Connected) return@launch say("Connect to the base receiver first (Receiver tab).")
        val set = baseCommandSet() ?: return@launch say("The receiver's make isn't known. Pick it on the Receiver tab, or set the base up in the maker's software (see the setup sheet).")
        if (!BaseSetup.supports(set)) return@launch say("${set.label}: the maker hasn't published base commands. Use the setup sheet below in the maker's software.")
        val config = runCatching { baseConfig(opts.position, height, antennaCode, opts) }.getOrElse { return@launch say(it.message) }
        val port = GnssHub.receiver.first().septentrioPort
        val commands = runCatching { BaseSetup.commands(set, config, port) }.getOrElse { return@launch say(it.message) }
        send(commands, "Base: ")
        say("Base commands sent (${set.label}). Check the receiver's replies below and that RTCM leaves on ${config.port}.")
    }

    private suspend fun baseConfig(position: BasePosition, height: AntennaHeight, antennaCode: String, opts: org.opensurvey.core.survey.BaseOptions): BaseConfig {
        val common = BaseConfig(
            messages = opts.format.rtcmMessages.ifEmpty { throw IllegalArgumentException("${opts.format.label} can't be set by the app; choose an RTCM 3 format or use the maker's software.") },
            rateHz = opts.rateHz, slowSeconds = opts.slowSeconds, port = opts.outputPort, stationId = opts.stationId, antennaCode = antennaCode,
        )
        return when (position) {
            is BasePosition.KnownPoint -> {
                val p = JobSession.find(JobSession.points.value, position.pointName) ?: throw IllegalArgumentException("Point ${position.pointName} isn't in the open job.")
                val lat = p.latitude; val lon = p.longitude; val h = p.ellipsoidHeight
                if (lat == null || lon == null || h == null) throw IllegalArgumentException("Point ${p.name} has no geodetic position (key it in with a coordinate system set).")
                common.copy(latitude = lat, longitude = lon, ellipsoidHeight = h + height.arpHeightMeters)
            }
            is BasePosition.SurveyIn -> common.copy(surveyInSeconds = position.seconds, surveyInAccuracyMeters = position.accuracyMeters)
            is BasePosition.AverageHere -> {
                say("Averaging the receiver's position for ${position.seconds} s…")
                val sum = DoubleArray(3); var n = 0
                val end = System.currentTimeMillis() + position.seconds * 1000L
                while (System.currentTimeMillis() < end) {
                    val s = GnssHub.gnss.first()
                    if (s.latitude != null && s.longitude != null && s.ellipsoidHeight != null) { sum[0] += s.latitude!!; sum[1] += s.longitude!!; sum[2] += s.ellipsoidHeight!!; n++ }
                    delay(1000)
                }
                if (n < 5) throw IllegalArgumentException("Too few positions to average ($n).")
                // The receiver reports the ARP when its antenna height is 0, which the app's setup requires.
                common.copy(latitude = sum[0] / n, longitude = sum[1] / n, ellipsoidHeight = sum[2] / n)
            }
        }
    }

    /** u-blox: switch on raw measurements so the app's receiver log can be turned into RINEX. */
    fun startRawOutput() = viewModelScope.launch {
        val set = baseCommandSet()
        if (set == null || !BaseSetup.supportsRawOutput(set)) return@launch say("Raw output can be switched on from the app for u-blox receivers. For others, start logging on the receiver (its own app, front panel or web page).")
        val interval = _active.value.logging?.intervalSeconds ?: 1.0
        send(listOf(BaseSetup.ubxRawOutput("current", interval)), "Raw: ")
        say("Raw data on every ${interval} s. The app is saving it; convert it to RINEX in Files & OPUS when the session ends.")
    }

    private suspend fun send(commands: List<SetupCommand>, prefix: String) {
        val m = GnssHub.manager.value ?: return say("Not connected.")
        for (c in commands) {
            val ok = m.sendToReceiver(c.bytes)
            _baseLog.value = (_baseLog.value + (prefix + c.label + if (ok) "" else "  (not sent)")).takeLast(40)
            delay(c.pauseMillis)
        }
    }

    // --- Occupations --------------------------------------------------------------------------

    private val _occupying = MutableStateFlow<RunningOccupation?>(null)
    val occupying: StateFlow<RunningOccupation?> = _occupying.asStateFlow()
    private var occupyJob: Job? = null
    private val _occupations = MutableStateFlow<List<Occupation>>(emptyList())
    val occupations: StateFlow<List<Occupation>> = _occupations.asStateFlow()

    fun jobName(): String = JobSession.store.value?.job?.name.orEmpty()

    fun refreshJob() {
        val job = jobName()
        _occupations.value = store.occupations(job)
        _files.value = store.rawFiles(job)
        _opusLog.value = store.opusLog(job)
    }

    fun startOccupation(pointName: String) {
        if (pointName.isBlank()) return say("Name the point first.")
        if (jobName().isBlank()) return say("Open a job first (Measure tab).")
        val rule = _active.value.occupation
        _occupying.value = RunningOccupation(pointName.trim(), System.currentTimeMillis(), Int.MAX_VALUE, null)
        occupyJob?.cancel()
        occupyJob = viewModelScope.launch {
            while (isActive) {
                val sats = GnssHub.gnss.first().satellitesUsed ?: 0
                _occupying.value = _occupying.value?.let { o ->
                    val min = minOf(o.minSats, sats)
                    o.copy(minSats = min, requiredMinutes = rule?.requiredMinutes(min))
                }
                delay(1000)
            }
        }
    }

    fun stopOccupation(height: AntennaHeight, antennaCode: String) {
        val o = _occupying.value ?: return
        occupyJob?.cancel()
        _occupying.value = null
        val end = System.currentTimeMillis()
        val rec = Occupation(o.pointName, _active.value.name, o.startMillis, end, if (o.minSats == Int.MAX_VALUE) 0 else o.minSats, antennaCode, height, o.requiredMinutes ?: 0.0)
        store.addOccupation(jobName(), rec)
        refreshJob()
        say(if (rec.longEnough) "Occupation of ${rec.pointName} stored (${"%.1f".format(Locale.US, rec.minutes)} min)." else "Stored, but ${rec.pointName} was occupied ${"%.1f".format(Locale.US, rec.minutes)} min of the ${"%.0f".format(Locale.US, rec.requiredMinutes)} needed.")
    }

    // --- Files --------------------------------------------------------------------------------

    private val _files = MutableStateFlow<List<File>>(emptyList())
    val files: StateFlow<List<File>> = _files.asStateFlow()

    fun importRaw(uri: Uri) = viewModelScope.launch {
        if (jobName().isBlank()) return@launch say("Open a job first, so the file goes in its folder.")
        val f = runCatching { withContext(Dispatchers.IO) { store.importRaw(jobName(), uri) } }.getOrElse { return@launch say("Not imported: ${it.message}") }
        refreshJob()
        say("Added ${f.name} to the job's raw folder.")
    }

    fun deleteRaw(f: File) {
        if (f.parentFile != store.rawDir(jobName())) return
        f.delete(); refreshJob(); say("Removed ${f.name}.")
    }

    /** The receiver logs the app kept (every byte from the receiver), newest first. */
    fun receiverLogs(): List<File> = store.receiverLogs.listFiles { f -> f.name.startsWith("raw-") }?.sortedByDescending { it.name }.orEmpty()

    /** Converts the u-blox raw data in the app's receiver logs to a RINEX file in the job's raw folder. */
    fun convertLogs(logs: List<File>, marker: String, antenna: String, height: AntennaHeight) = viewModelScope.launch {
        if (jobName().isBlank()) return@launch say("Open a job first.")
        if (logs.isEmpty()) return@launch say("Choose the receiver logs to convert.")
        say("Converting…")
        val result = runCatching {
            withContext(Dispatchers.IO) {
                val bytes = logs.sortedBy { it.name }.fold(ByteArray(0)) { acc, f -> acc + f.readBytes() }
                val interval = _active.value.logging?.intervalSeconds
                val conv = UbxRinex.convert(bytes, RinexStation(markerName = marker.ifBlank { "BASE" }, antennaType = antenna, antennaHeight = height.arpHeightMeters), intervalSeconds = interval)
                require(conv.epochs > 0) { "No u-blox raw measurements (UBX-RXM-RAWX) in those logs. Switch raw output on first." }
                val t = conv.first!!
                val name = "%s%03d0.%02do".format(Locale.US, marker.ifBlank { "BASE" }.uppercase(Locale.US).replace(Regex("[^A-Z0-9]"), "").take(4).padEnd(4, 'X'), t.dayOfYear, t.year % 100)
                val f = GnssStore.uniqueFile(store.rawDir(jobName()), name)
                store.write(f, conv.text)
                f to conv
            }
        }.getOrElse { return@launch say("Not converted: ${it.message}") }
        refreshJob()
        say("Wrote ${result.first.name}: ${result.second.epochs} epochs, ${result.second.obsTypes.joinToString(" ")}.")
    }

    // --- OPUS ---------------------------------------------------------------------------------

    private val _draft = MutableStateFlow(OpusDraft(email = store.settings().optString("opusEmail")))
    val draft: StateFlow<OpusDraft> = _draft.asStateFlow()
    private val _opusLog = MutableStateFlow<List<OpusRecord>>(emptyList())
    val opusLog: StateFlow<List<OpusRecord>> = _opusLog.asStateFlow()
    private val _antennas = MutableStateFlow(store.antennaCodes())
    val antennas: StateFlow<List<String>> = _antennas.asStateFlow()

    fun updateDraft(d: OpusDraft) { _draft.value = d }

    fun chooseFile(f: File) = viewModelScope.launch {
        val head = withContext(Dispatchers.IO) { f.inputStream().use { val b = ByteArray(4000); val n = it.read(b); b.copyOf(maxOf(n, 0)) } }
        when (RinexReader.kind(f.name, head)) {
            RawFileKind.TRIMBLE_NATIVE -> return@launch _draft.run {
                value = value.copy(file = f, info = null, fileProblem = TRIMBLE_HELP)
            }
            RawFileKind.UBX -> return@launch _draft.run {
                value = value.copy(file = f, info = null, fileProblem = "This is a u-blox raw log. Convert it to RINEX first (Convert receiver logs, above), then send the RINEX file.")
            }
            RawFileKind.RINEX_NAV -> return@launch _draft.run {
                value = value.copy(file = f, info = null, fileProblem = "This is a navigation file. OPUS needs the observation file (.o, .d, _MO.rnx).")
            }
            else -> Unit
        }
        val info = runCatching { withContext(Dispatchers.IO) { RinexReader.inspect(f.name, f.readBytes()) } }
        info.onSuccess { i ->
            val d = _draft.value
            _draft.value = d.copy(
                file = f, info = i, fileProblem = null, step = OpusStep.ANTENNA,
                pointName = i.markerName.ifBlank { d.pointName },
                antenna = i.antennaType.ifBlank { d.antenna },
                measured = i.antennaHeight?.let { "%.4f".format(Locale.US, it) } ?: d.measured,
                method = org.opensurvey.core.survey.HeightMethod.ARP,
            )
        }.onFailure { e ->
            if (e.message?.contains(".Z") == true) _draft.value = _draft.value.copy(file = f, info = null, fileProblem = null, step = OpusStep.ANTENNA)
            else _draft.value = _draft.value.copy(file = f, info = null, fileProblem = e.message)
        }
    }

    fun plan(): OpusPlan? {
        val d = _draft.value
        val info = d.info ?: return null
        return OpusRules.check(info, d.antenna, d.height?.arpHeightMeters, d.email, _antennas.value.takeIf { it.isNotEmpty() }?.toSet())
    }

    fun submit() = viewModelScope.launch {
        val d = _draft.value
        val f = d.file ?: return@launch say("Choose a file.")
        val height = d.height ?: return@launch say("Enter the antenna height.")
        val p = plan()
        if (p != null && p.errors.isNotEmpty()) return@launch say(p.errors.first())
        val processor = d.processor ?: p?.processor ?: OpusProcessor.STATIC
        store.putSetting("opusEmail", d.email.trim())
        _draft.value = d.copy(sending = true, reply = null)
        val upload = OpusUpload(
            f.name, withContext(Dispatchers.IO) { f.readBytes() }, d.email.trim(), d.antenna, height.arpHeightMeters,
            if (processor == OpusProcessor.RAPID_STATIC) OpusService.RAPID_STATIC else OpusService.STATIC, d.projectId,
        )
        val reply = withContext(Dispatchers.IO) { opus.submit(upload) }
        _draft.value = _draft.value.copy(sending = false, reply = reply)
        if (reply !is OpusReply.Failed) {
            store.addOpusRecord(
                jobName(),
                OpusRecord(f.name, upload.service.name, upload.antenna, upload.arpHeightMeters, upload.email, System.currentTimeMillis(), reply.javaClass.simpleName, reply.message.take(2000)),
            )
            refreshJob()
        }
    }

    fun restartOpus() { _draft.value = OpusDraft(email = _draft.value.email) }

    /** Downloads NGS's antenna calibration list (ANTEX) and keeps the antenna codes. */
    fun downloadAntennas() = viewModelScope.launch {
        say("Downloading the NGS antenna list…")
        val urls = listOf(
            store.settings().optString("antexUrl").ifBlank { "https://geodesy.noaa.gov/ANTCAL/LoadFile?file=ngs20.atx" },
            "https://geodesy.noaa.gov/ANTCAL/LoadFile?file=ngs14.atx",
        )
        for (u in urls) {
            val codes = runCatching {
                withContext(Dispatchers.IO) {
                    val c = URI(u).toURL().openConnection() as HttpURLConnection
                    c.connectTimeout = 15_000; c.readTimeout = 60_000
                    try { AntexTypes.parse(c.inputStream.use { String(it.readBytes(), Charsets.ISO_8859_1) }) } finally { c.disconnect() }
                }
            }.getOrNull()
            if (!codes.isNullOrEmpty()) {
                store.saveAntennaCodes(codes); _antennas.value = codes
                return@launch say("${codes.size} NGS antenna codes loaded.")
            }
        }
        say("Couldn't download the antenna list. Load an .atx file instead (from geodesy.noaa.gov/ANTCAL), or type the code.")
    }

    fun loadAntex(uri: Uri) = viewModelScope.launch {
        val codes = runCatching { withContext(Dispatchers.IO) { AntexTypes.parse(String(store.readUri(uri), Charsets.ISO_8859_1)) } }.getOrElse { return@launch say(it.message) }
        if (codes.isEmpty()) return@launch say("No antenna codes in that file. Pick an ANTEX (.atx) file.")
        store.saveAntennaCodes(codes); _antennas.value = codes
        say("${codes.size} antenna codes loaded.")
    }

    // --- OPUS solutions -----------------------------------------------------------------------

    private val _solution = MutableStateFlow<OpusSolution?>(null)
    val solution: StateFlow<OpusSolution?> = _solution.asStateFlow()

    fun readReport(text: String) {
        _solution.value = runCatching { OpusReport.parse(text) }.getOrElse { say(it.message); null }
        if (_solution.value != null && jobName().isNotBlank()) {
            val name = (_solution.value?.rinexFile ?: "opus") + "-" + System.currentTimeMillis() + ".txt"
            runCatching { store.write(File(store.reportsDir(jobName()), GnssStore.safeFileName(name)), text) }
        }
    }

    fun readReport(uri: Uri) = viewModelScope.launch {
        val text = runCatching { withContext(Dispatchers.IO) { String(store.readUri(uri)) } }.getOrElse { return@launch say(it.message) }
        readReport(text)
    }

    /**
     * Stores the OPUS position as a control point in the job. With a job set up for ITRF
     * receiver positions the ITRF column is used (the job transforms it); otherwise NAD 83.
     */
    fun storeSolution(name: String, code: String) = viewModelScope.launch {
        val s = _solution.value ?: return@launch
        val conv = JobSession.converter.value ?: return@launch say("Set the job's coordinate system first (Measure tab).")
        if (name.isBlank()) return@launch say("Name the point.")
        val useItrf = conv.system.receiverDatum != org.opensurvey.core.survey.ReceiverDatum.AS_IS && s.itrf != null
        val pos = if (useItrf) s.itrf!! else s.primary
        val epoch = Regex("""EPOCH:([\d.]+)""").find(pos.frame)?.groupValues?.get(1)?.toDoubleOrNull()
        val g = conv.convert(pos.latitude, pos.longitude, pos.ellipsoidHeight, epoch)
        val note = "OPUS ${pos.frame}, ${s.rinexFile.orEmpty()}, obs ${s.obsUsedPercent ?: "?"}%, amb ${s.fixedAmbiguityPercent ?: "?"}%, RMS ${s.rmsMeters ?: "?"} m"
        val r = runCatching { JobSession.storeKeyed(name, g.northing, g.easting, g.elevation, code, PointSource.IMPORTED, note) }.getOrElse { return@launch say(it.message) }
        say(if (r is StoreResult.Stored) "Stored $name from OPUS (${pos.frame})." else "Not stored: $r")
    }

    companion object {
        const val TRIMBLE_HELP = "This is a Trimble native file (.T01/.T02/.T04/.dat). Its format isn't public, and OPUS only takes RINEX, so OpenSurvey can't read or send it. " +
            "Convert it to RINEX with Trimble's free Convert to RINEX utility (Windows), or with Trimble's own online GNSS processor, then load the RINEX file here. " +
            "Many Trimble base receivers can also log or export RINEX directly from their web page."
    }
}
