// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.gnss

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import org.opensurvey.collector.session.Libraries
import org.opensurvey.core.survey.AntennaHeight
import org.opensurvey.core.survey.BaseOptions
import org.opensurvey.core.survey.BasePosition
import org.opensurvey.core.survey.CorrectionFormat
import org.opensurvey.core.survey.CorrectionLink
import org.opensurvey.core.survey.GnssStyle
import org.opensurvey.core.survey.HeightMethod
import org.opensurvey.core.survey.LoggingDevice
import org.opensurvey.core.survey.LoggingOptions
import org.opensurvey.core.survey.NetworkSolution
import org.opensurvey.core.survey.Occupation
import org.opensurvey.core.survey.OccupationRule
import org.opensurvey.core.survey.RadioProtocol
import org.opensurvey.core.survey.RadioSettings
import org.opensurvey.core.survey.SurveyStyle
import org.opensurvey.core.survey.SurveyType
import java.io.File

/** One OPUS upload, kept with the job so the solution can be matched when it arrives. */
data class OpusRecord(
    val file: String,
    val service: String,
    val antenna: String,
    val arpHeight: Double,
    val email: String,
    val sentAtMillis: Long,
    val outcome: String,
    val reply: String,
)

/**
 * Files for GNSS styles, base data and OPUS, under the app's external files folder so they can
 * be reached over USB from a computer:
 *
 * ```
 * gnss/styles.json                 your survey styles
 * gnss/settings.json               active style, OPUS email, antenna list address
 * gnss/ngs-antennas.txt            NGS antenna codes (downloaded or loaded from an .atx file)
 * gnss/<job>/raw/                  base and static data: RINEX, T02/T04, UBX logs
 * gnss/<job>/occupations.json      timed static / FastStatic / infill occupations
 * gnss/<job>/opus.json             OPUS uploads and their replies
 * gnss/<job>/opus-reports/         OPUS solution reports pasted or loaded into the job
 * ```
 */
class GnssStore(private val context: Context) {
    val root: File get() = File(context.getExternalFilesDir(null) ?: context.filesDir, "gnss").apply { mkdirs() }
    fun jobDir(job: String) = File(root, Libraries.safe(job.ifBlank { "no-job" })).apply { mkdirs() }
    fun rawDir(job: String) = File(jobDir(job), "raw").apply { mkdirs() }
    fun reportsDir(job: String) = File(jobDir(job), "opus-reports").apply { mkdirs() }
    val receiverLogs: File get() = File(context.getExternalFilesDir(null) ?: context.filesDir, "rawlogs")

    // --- Settings ----------------------------------------------------------------------------

    fun settings(): JSONObject = runCatching { JSONObject(File(root, "settings.json").readText()) }.getOrElse { JSONObject() }
    fun putSetting(key: String, value: String) {
        val s = settings().put(key, value)
        write(File(root, "settings.json"), s.toString(2))
    }

    // --- Styles ------------------------------------------------------------------------------

    fun userStyles(): List<GnssStyle> = runCatching {
        val a = JSONArray(File(root, "styles.json").readText())
        (0 until a.length()).mapNotNull { runCatching { styleFrom(a.getJSONObject(it)) }.getOrNull() }
    }.getOrElse { emptyList() }

    fun saveUserStyles(styles: List<GnssStyle>) {
        val a = JSONArray()
        styles.filter { !it.builtIn }.forEach { a.put(styleJson(it)) }
        write(File(root, "styles.json"), a.toString(2))
    }

    // --- Occupations and OPUS log ------------------------------------------------------------

    fun occupations(job: String): List<Occupation> = runCatching {
        val a = JSONArray(File(jobDir(job), "occupations.json").readText())
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Occupation(
                o.getString("point"), o.getString("style"), o.getLong("start"), o.getLong("end"), o.getInt("minSats"),
                o.optString("antenna"), heightFrom(o.getJSONObject("height")), o.getDouble("required"), o.optString("note"),
            )
        }
    }.getOrElse { emptyList() }

    fun addOccupation(job: String, o: Occupation) {
        val a = runCatching { JSONArray(File(jobDir(job), "occupations.json").readText()) }.getOrElse { JSONArray() }
        a.put(
            JSONObject().put("point", o.pointName).put("style", o.styleName).put("start", o.startUtcMillis).put("end", o.endUtcMillis)
                .put("minSats", o.minSatellites).put("antenna", o.antennaCode).put("height", heightJson(o.height))
                .put("required", o.requiredMinutes).put("note", o.note),
        )
        write(File(jobDir(job), "occupations.json"), a.toString(2))
    }

    fun opusLog(job: String): List<OpusRecord> = runCatching {
        val a = JSONArray(File(jobDir(job), "opus.json").readText())
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            OpusRecord(o.getString("file"), o.getString("service"), o.getString("antenna"), o.getDouble("height"), o.getString("email"), o.getLong("sent"), o.getString("outcome"), o.optString("reply"))
        }
    }.getOrElse { emptyList() }

    fun addOpusRecord(job: String, r: OpusRecord) {
        val a = runCatching { JSONArray(File(jobDir(job), "opus.json").readText()) }.getOrElse { JSONArray() }
        a.put(
            JSONObject().put("file", r.file).put("service", r.service).put("antenna", r.antenna).put("height", r.arpHeight)
                .put("email", r.email).put("sent", r.sentAtMillis).put("outcome", r.outcome).put("reply", r.reply),
        )
        write(File(jobDir(job), "opus.json"), a.toString(2))
    }

    // --- Raw files -----------------------------------------------------------------------------

    fun rawFiles(job: String): List<File> = rawDir(job).listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() }.orEmpty()

    /** Copies a picked file into the job's raw folder, keeping its name. Returns the copy. */
    fun importRaw(job: String, uri: Uri): File {
        val name = displayName(uri) ?: "import-${System.currentTimeMillis()}"
        val target = uniqueFile(rawDir(job), safeFileName(name))
        context.contentResolver.openInputStream(uri).use { input ->
            requireNotNull(input) { "Can't open the file" }
            target.outputStream().use { input.copyTo(it) }
        }
        return target
    }

    fun readUri(uri: Uri): ByteArray = context.contentResolver.openInputStream(uri).use { requireNotNull(it) { "Can't open the file" }.readBytes() }

    fun displayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')

    fun antennaCodes(): List<String> = runCatching { File(root, "ngs-antennas.txt").readLines().filter { it.isNotBlank() } }.getOrElse { emptyList() }
    fun saveAntennaCodes(codes: List<String>) = write(File(root, "ngs-antennas.txt"), codes.joinToString("\n"))

    fun write(f: File, text: String) = write(f, text.toByteArray())

    fun write(f: File, bytes: ByteArray) {
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(f)) { f.delete(); check(tmp.renameTo(f)) { "Could not save ${f.name}" } }
    }

    companion object {
        fun safeFileName(name: String) = name.replace(Regex("[^A-Za-z0-9._-]+"), "_").take(80).ifBlank { "file" }

        fun uniqueFile(dir: File, name: String): File {
            var f = File(dir, name)
            var n = 1
            while (f.exists()) {
                val dot = name.lastIndexOf('.')
                f = File(dir, if (dot > 0) name.substring(0, dot) + "-$n" + name.substring(dot) else "$name-$n")
                n++
            }
            return f
        }

        // --- JSON for styles (kept here so the core library stays free of a JSON dependency) ---

        fun styleJson(s: GnssStyle): JSONObject = JSONObject()
            .put("name", s.name).put("type", s.type.name).put("link", s.link.name).put("network", s.network.name)
            .put("antenna", s.antennaCode)
            .apply {
                s.point?.let { put("point", it.name) }
                s.base?.let { b ->
                    val pos = when (val p = b.position) {
                        is BasePosition.KnownPoint -> JSONObject().put("kind", "known").put("point", p.pointName)
                        is BasePosition.AverageHere -> JSONObject().put("kind", "average").put("seconds", p.seconds)
                        is BasePosition.SurveyIn -> JSONObject().put("kind", "surveyin").put("seconds", p.seconds).put("accuracy", p.accuracyMeters)
                    }
                    put("base", JSONObject().put("position", pos).put("format", b.format.name).put("stationId", b.stationId)
                        .put("rate", b.rateHz).put("slow", b.slowSeconds).put("port", b.outputPort).put("logRaw", b.logRawData))
                }
                s.radio?.let { r ->
                    put("radio", JSONObject().put("protocol", r.protocol.name).put("frequency", r.frequencyMHz ?: JSONObject.NULL)
                        .put("spacing", r.channelSpacingKHz).put("airLink", r.airLinkBps).put("power", r.transmitPowerWatts)
                        .put("fec", r.forwardErrorCorrection).put("scrambling", r.scrambling).put("baud", r.receiverBaud)
                        .put("stationId", r.stationId).put("callSign", r.callSign))
                }
                s.logging?.let { l -> put("logging", JSONObject().put("interval", l.intervalSeconds).put("mask", l.elevationMaskDegrees).put("device", l.device.name)) }
                s.occupation?.let { o ->
                    val m = JSONObject(); o.minutesBySatellites.forEach { (k, v) -> m.put(k.toString(), v) }
                    put("occupation", JSONObject().put("bySats", m).put("minimum", o.minimumMinutes))
                }
            }

        fun styleFrom(o: JSONObject): GnssStyle {
            val base = o.optJSONObject("base")?.let { b ->
                val p = b.getJSONObject("position")
                val pos = when (p.getString("kind")) {
                    "average" -> BasePosition.AverageHere(p.getInt("seconds"))
                    "surveyin" -> BasePosition.SurveyIn(p.getInt("seconds"), p.getDouble("accuracy"))
                    else -> BasePosition.KnownPoint(p.optString("point"))
                }
                BaseOptions(pos, CorrectionFormat.valueOf(b.getString("format")), b.getInt("stationId"), b.getInt("rate"), b.getInt("slow"), b.getString("port"), b.optBoolean("logRaw"))
            }
            val radio = o.optJSONObject("radio")?.let { r ->
                RadioSettings(
                    RadioProtocol.valueOf(r.getString("protocol")), if (r.isNull("frequency")) null else r.getDouble("frequency"),
                    r.getDouble("spacing"), r.getInt("airLink"), r.getDouble("power"), r.getBoolean("fec"), r.getBoolean("scrambling"),
                    r.getInt("baud"), r.getInt("stationId"), r.optString("callSign"),
                )
            }
            val logging = o.optJSONObject("logging")?.let { l -> LoggingOptions(l.getDouble("interval"), l.getDouble("mask"), LoggingDevice.valueOf(l.getString("device"))) }
            val occupation = o.optJSONObject("occupation")?.let { r ->
                val m = r.getJSONObject("bySats")
                OccupationRule(m.keys().asSequence().associate { it.toInt() to m.getDouble(it) }, r.getDouble("minimum"))
            }
            return GnssStyle(
                name = o.getString("name"), type = SurveyType.valueOf(o.getString("type")), link = CorrectionLink.valueOf(o.getString("link")),
                network = NetworkSolution.valueOf(o.getString("network")),
                point = o.optString("point").takeIf { it.isNotEmpty() }?.let { n -> SurveyStyle.PRESETS.firstOrNull { it.name == n } ?: SurveyStyle.TOPO },
                base = base, radio = radio, logging = logging, occupation = occupation, antennaCode = o.optString("antenna"),
            )
        }

        fun heightJson(h: AntennaHeight): JSONObject = JSONObject().put("measured", h.measuredMeters).put("method", h.method.name)
            .put("offset", h.offsetToArpMeters).put("radius", h.radiusMeters)

        fun heightFrom(o: JSONObject) = AntennaHeight(o.getDouble("measured"), HeightMethod.valueOf(o.getString("method")), o.getDouble("offset"), o.getDouble("radius"))
    }
}
