// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.session

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.opensurvey.core.design.Alignment
import org.opensurvey.core.design.DesignImport
import org.opensurvey.core.design.LandXmlDesign
import org.opensurvey.core.design.Surface
import java.io.File

/** Design data for the open job: alignments and surfaces from LandXML files. */
data class Design(val alignments: List<Alignment> = emptyList(), val surfaces: List<Surface> = emptyList(), val files: List<String> = emptyList()) {
    fun alignment(name: String): Alignment? = alignments.firstOrNull { it.name == name }
    fun surface(name: String): Surface? = surfaces.firstOrNull { it.name == name }
}

/**
 * Design files kept with each job (Android/data/<app>/files/design/<job>/), as imported, so
 * they can be checked or replaced in the office. Everything in the folder is loaded on open.
 */
class Designs(private val context: Context) {
    private fun dir(jobName: String) =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "design/" + jobName.replace(Regex("[^A-Za-z0-9._-]+"), "_")).apply { mkdirs() }

    suspend fun load(jobName: String): Pair<Design, List<String>> = withContext(Dispatchers.IO) {
        val warnings = ArrayList<String>()
        val alignments = ArrayList<Alignment>()
        val surfaces = ArrayList<Surface>()
        val files = dir(jobName).listFiles { f -> f.isFile && f.name.endsWith(".xml", true) }.orEmpty().sortedBy { it.name }
        for (f in files) {
            val result = runCatching { f.inputStream().use { LandXmlDesign.read(it) } }
            val r = result.getOrNull()
            if (r == null) {
                warnings += "${f.name}: ${result.exceptionOrNull()?.message}"
                continue
            }
            alignments += r.alignments
            surfaces += r.surfaces
            warnings += r.warnings.map { "${f.name}: $it" }
        }
        Design(alignments, surfaces, files.map { it.name }) to warnings
    }

    /** Copies a LandXML file into the job and reads it. Throws if it holds nothing usable. */
    suspend fun import(jobName: String, uri: Uri): DesignImport = withContext(Dispatchers.IO) {
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: "design.xml"
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Could not read the file")
        val parsed = LandXmlDesign.read(bytes.inputStream())
        require(parsed.alignments.isNotEmpty() || parsed.surfaces.isNotEmpty()) { parsed.warnings.firstOrNull() ?: "No alignments or surfaces in $name" }
        val safe = name.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9._-]+"), "_").take(60).ifBlank { "design" } + ".xml"
        File(dir(jobName), safe).writeBytes(bytes)
        parsed
    }

    fun remove(jobName: String, file: String) {
        File(dir(jobName), file).takeIf { it.parentFile == dir(jobName) }?.delete()
    }
}
