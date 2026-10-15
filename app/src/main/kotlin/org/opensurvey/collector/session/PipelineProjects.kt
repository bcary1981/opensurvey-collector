// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.session

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.opensurvey.core.codes.AttributeDef
import org.opensurvey.core.codes.CodeParser
import org.opensurvey.core.codes.FeatureLibrary
import org.opensurvey.core.codes.Json
import org.opensurvey.core.pipeline.CoverMethod
import org.opensurvey.core.pipeline.Direction
import org.opensurvey.core.pipeline.Fix
import org.opensurvey.core.pipeline.Ledger
import org.opensurvey.core.pipeline.LedgerSettings
import org.opensurvey.core.pipeline.Links
import org.opensurvey.core.pipeline.PipePoint
import org.opensurvey.core.pipeline.Tally
import org.opensurvey.core.pipeline.TallyColumns
import org.opensurvey.core.pipeline.WeldIdDefault
import org.opensurvey.core.pipeline.WeldMap
import org.opensurvey.core.survey.JobPoint
import org.opensurvey.platform.gnss.GnssHub
import java.io.File
import java.time.Instant

/**
 * Pipe Ledger projects on the device: one folder per pipeline (tally.csv, weldmap.csv,
 * settings.json, optional manifest.csv), shared by every job that works on that line. The
 * CSVs open in any spreadsheet and travel between crews as plain files.
 */
class PipelineProjects(private val context: Context) {
    private val root: File
        get() = File(context.getExternalFilesDir(null) ?: context.filesDir, "pipelines").apply { mkdirs() }

    private fun dir(name: String) = File(root, Libraries.safe(name)).apply { mkdirs() }

    fun list(): List<String> = root.listFiles { f -> f.isDirectory }?.map { it.name }?.sorted().orEmpty()

    suspend fun load(name: String): Ledger = withContext(Dispatchers.IO) {
        val d = dir(name)
        val settings = File(d, SETTINGS).takeIf { it.exists() }?.let { parseSettings(it.readText()) } ?: Stored()
        val tally = File(d, TALLY).takeIf { it.exists() }?.let { Tally.fromCsv(it.readText(), settings.columns, settings.ledger.minPupLength).first }
        val map = File(d, MAP).takeIf { it.exists() }?.let { WeldMap.fromCsv(it.readText()) } ?: WeldMap(emptyList())
        Ledger(d.name, tally, map, settings.ledger)
    }

    /** Writes every file of the project, each through a temporary file so a crash never leaves half a tally. */
    suspend fun save(l: Ledger, alignment: String? = null) = withContext(Dispatchers.IO) {
        val d = dir(l.name)
        l.tally?.let { write(File(d, TALLY), it.toCsv()) }
        write(File(d, MAP), l.weldMap.toCsv())
        val old = File(d, SETTINGS).takeIf { it.exists() }?.let { parseSettings(it.readText()) }
        write(File(d, SETTINGS), settingsJson(l.settings, l.tally?.spec, alignment ?: old?.alignment))
    }

    suspend fun alignmentName(name: String): String? = withContext(Dispatchers.IO) {
        File(dir(name), SETTINGS).takeIf { it.exists() }?.let { parseSettings(it.readText()).alignment }
    }

    suspend fun manifest(name: String): Tally? = withContext(Dispatchers.IO) {
        File(dir(name), MANIFEST).takeIf { it.exists() }?.let { Tally.fromCsv(it.readText(), keepBlankIds = true).first }
    }

    suspend fun readText(uri: Uri): String = withContext(Dispatchers.IO) {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Could not read the file")
        require(bytes.size < 50_000_000) { "That file is too large" }
        bytes.toString(Charsets.UTF_8)
    }

    suspend fun saveManifest(name: String, text: String) = withContext(Dispatchers.IO) { write(File(dir(name), MANIFEST), text) }

    suspend fun writeTo(uri: Uri, text: String) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) } ?: error("Could not open the destination")
    }

    private fun write(f: File, text: String) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) { f.delete(); check(tmp.renameTo(f)) { "Could not write ${f.name}" } }
    }

    private data class Stored(val ledger: LedgerSettings = LedgerSettings(), val columns: TallyColumns? = null, val alignment: String? = null)

    private fun settingsJson(s: LedgerSettings, c: TallyColumns?, alignment: String?): String = Json.write(
        linkedMapOf(
            "idColumn" to c?.idColumn, "pipeNumberColumn" to c?.pipeNumberColumn, "lengthColumn" to c?.lengthColumn, "heatColumn" to c?.heatColumn,
            "direction" to s.direction.name, "weldIdDefault" to s.weldIdDefault.name, "nextJointFromTally" to s.nextJointFromTally,
            "warnJointNotInTally" to s.warnJointNotInTally, "jointLengthTolerance" to s.jointLengthTolerance, "minPupLength" to s.minPupLength,
            "coverMethod" to s.coverMethod.name, "groundCode" to s.groundCode, "maxGroundDistance" to s.maxGroundDistance,
            "minimumCover" to s.minimumCover, "minimumCoverByStation" to s.minimumCoverByStation.map { listOf(it.first, it.second) },
            "corridorLeft" to s.corridorLeft, "corridorRight" to s.corridorRight, "shotsToTopOfPipe" to s.shotsToTopOfPipe,
            "alignment" to alignment,
        ),
    ) + "\n"

    private fun parseSettings(text: String): Stored {
        val m = runCatching { Json.parse(text) as Map<*, *> }.getOrNull() ?: return Stored()
        fun s(k: String) = m[k] as? String
        fun d(k: String) = (m[k] as? Double)
        fun b(k: String, def: Boolean) = (m[k] as? Boolean) ?: def
        val def = LedgerSettings()
        val ledger = LedgerSettings(
            direction = s("direction")?.let { runCatching { Direction.valueOf(it) }.getOrNull() } ?: def.direction,
            weldIdDefault = s("weldIdDefault")?.let { runCatching { WeldIdDefault.valueOf(it) }.getOrNull() } ?: def.weldIdDefault,
            nextJointFromTally = b("nextJointFromTally", def.nextJointFromTally),
            warnJointNotInTally = b("warnJointNotInTally", def.warnJointNotInTally),
            jointLengthTolerance = d("jointLengthTolerance") ?: def.jointLengthTolerance,
            minPupLength = d("minPupLength") ?: def.minPupLength,
            coverMethod = s("coverMethod")?.let { runCatching { CoverMethod.valueOf(it) }.getOrNull() } ?: def.coverMethod,
            groundCode = s("groundCode") ?: def.groundCode,
            maxGroundDistance = d("maxGroundDistance") ?: def.maxGroundDistance,
            minimumCover = d("minimumCover"),
            minimumCoverByStation = (m["minimumCoverByStation"] as? List<*>).orEmpty().mapNotNull { e ->
                (e as? List<*>)?.let { (it.getOrNull(0) as? Double)?.let { a -> (it.getOrNull(1) as? Double)?.let { b -> a to b } } }
            }.sortedBy { it.first },
            corridorLeft = d("corridorLeft"), corridorRight = d("corridorRight"),
            shotsToTopOfPipe = d("shotsToTopOfPipe") ?: 0.0,
        )
        val columns = s("idColumn")?.let { TallyColumns(it, s("pipeNumberColumn"), s("lengthColumn"), s("heatColumn")) }
        return Stored(ledger, columns, s("alignment"))
    }

    companion object {
        const val TALLY = "tally.csv"
        const val MAP = "weldmap.csv"
        const val SETTINGS = "settings.json"
        const val MANIFEST = "manifest.csv"
        /** Job setting: the pipeline project the job works on. */
        const val KEY_PROJECT = "pipeline_project"
    }
}

/**
 * The pipeline project open with the job, shared by Measure and the Pipe Ledger screen. Each
 * change is saved straight away by the screen that made it.
 */
object PipelineSession {
    val ledger = MutableStateFlow<Ledger?>(null)

    /** Alignment used for stations, offsets, corridor and profile cover. */
    val alignmentName = MutableStateFlow<String?>(null)

    /** Links for the attributes of every code in a code field. */
    fun links(lib: FeatureLibrary?, codeField: String): Links {
        val names = lib?.let { l -> CodeParser.parse(codeField, l).features.flatMap { it.feature?.attributes.orEmpty() }.map { it.name } }.orEmpty()
        return Links.detect(names)
    }

    /** Attribute definitions a library gives the tally screen (the TALLY code), by normalised name. */
    fun tallyAttributes(lib: FeatureLibrary?): Map<String, AttributeDef> =
        (lib?.find("TALLY") ?: lib?.codes?.firstOrNull { it.code.equals("TALLY", true) })?.attributes.orEmpty()
            .associateBy { it.name.lowercase().filter(Char::isLetterOrDigit) }

    /** Weld-map fields: the WELD code's attributes that aren't joint links, computed values or photos. */
    fun weldFields(lib: FeatureLibrary?): List<AttributeDef> {
        val weld = lib?.codes?.firstOrNull { it.code.equals("WELD", true) } ?: lib?.codes?.firstOrNull { c -> Links.detect(c.attributes.map { it.name }).weldId.isNotEmpty() }
        val attrs = weld?.attributes.orEmpty()
        val l = Links.detect(attrs.map { it.name })
        val skip = l.weldId + l.jointBack + l.jointAhead + l.heatBack + l.heatAhead + l.station + l.offset + l.cover
        return attrs.filter { it.name !in skip && it !is AttributeDef.Photo }
    }

    fun pipePoints(points: List<JobPoint>): List<PipePoint> =
        points.filter { it.hasGrid }.sortedBy { it.storedAt }.map { PipePoint(it.name, it.code, it.northing!!, it.easting!!, it.elevation, it.attributes) }

    /** Station and offset on the chosen alignment (the job's first one when none is chosen). */
    fun stationOffset(): ((Double, Double) -> Pair<Double, Double>?)? {
        val d = JobSession.design.value
        val a = alignmentName.value?.let { d.alignment(it) } ?: d.alignments.firstOrNull() ?: return null
        return { n, e -> a.horizontal.locate(org.opensurvey.core.cogo.Coord(n, e)).let { it.station to it.offset } }
    }

    fun profileElevation(): ((Double) -> Double?)? {
        val d = JobSession.design.value
        val a = alignmentName.value?.let { d.alignment(it) } ?: d.alignments.firstOrNull() ?: return null
        return { s -> a.elevationAt(s) }
    }

    fun surfaceElevation(): ((Double, Double) -> Double?)? {
        val s = JobSession.design.value.surfaces.firstOrNull() ?: return null
        return { n, e -> s.elevationAt(n, e) }
    }

    /** Where the receiver is now, as a tally or weld-map fix (time only without a position). */
    fun currentFix(): Fix {
        val s = GnssHub.manager.value?.gnss?.value ?: return Fix(Instant.now())
        val lat = s.latitude
        val lon = s.longitude
        val h = s.ellipsoidHeight
        val g = if (lat != null && lon != null && h != null) JobSession.converter.value?.convert(lat, lon, JobSession.antenna.value.groundHeight(h)) else null
        val sta = g?.let { stationOffset()?.invoke(it.northing, it.easting)?.first }
        return Fix(Instant.now(), lat, lon, h, g?.northing, g?.easting, g?.elevation, sta)
    }
}
