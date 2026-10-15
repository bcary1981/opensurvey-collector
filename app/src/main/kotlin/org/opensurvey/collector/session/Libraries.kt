// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.session

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.opensurvey.core.codes.FeatureLibrary
import org.opensurvey.core.codes.LibraryFiles
import org.opensurvey.core.codes.LibraryImport
import java.io.File

/**
 * Feature libraries kept on the device, one JSON file each (our own format, whatever it was
 * imported from). A job remembers which library it uses by file name.
 */
class Libraries(private val context: Context) {
    private val dir: File
        get() = File(context.getExternalFilesDir(null) ?: context.filesDir, "libraries").apply { mkdirs() }

    fun list(): List<String> =
        dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }?.map { it.nameWithoutExtension }?.sorted().orEmpty()

    /**
     * Installs the libraries that ship with the app (assets/libraries) and refreshes them when an
     * update ships a newer copy. A library the crew imported under the same name is replaced.
     */
    suspend fun installBundled() = withContext(Dispatchers.IO) {
        val assets = context.assets
        for (name in assets.list("libraries").orEmpty().filter { it.endsWith(".json") }) {
            runCatching {
                val bytes = assets.open("libraries/$name").use { it.readBytes() }
                val target = File(dir, name)
                if (!target.exists() || !target.readBytes().contentEquals(bytes)) {
                    LibraryFiles.fromJson(bytes.toString(Charsets.UTF_8)) // never install a broken file
                    File(dir, "$name.tmp").apply { writeBytes(bytes); target.delete(); renameTo(target) }
                }
            }
        }
    }

    suspend fun load(id: String): FeatureLibrary? = withContext(Dispatchers.IO) {
        runCatching { LibraryFiles.fromJson(File(dir, "$id.json").readText()) }.getOrNull()
    }

    /**
     * Reads a library file (our JSON, FXL, or a CSV code list), stores it as JSON, and returns
     * its id with any warnings. Throws with a readable message if the file can't be used.
     */
    suspend fun import(uri: Uri): Pair<String, LibraryImport> = withContext(Dispatchers.IO) {
        val display = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: "library"
        val base = display.substringBeforeLast('.')
        val ext = display.substringAfterLast('.', "").lowercase()
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Could not read the file")
        require(bytes.size < 20_000_000) { "That file is too large to be a feature library" }
        val text by lazy { bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF") }
        val result = when {
            ext == "json" || text.trimStart().startsWith("{") -> LibraryImport(LibraryFiles.fromJson(text), emptyList())
            ext == "fxl" || ext == "xml" || text.trimStart().startsWith("<") -> LibraryFiles.fromFxl(bytes.inputStream(), base)
            else -> LibraryFiles.fromCsv(text, base)
        }
        require(result.library.codes.isNotEmpty()) { "No feature codes found in $display" }
        val id = safe(result.library.name.ifBlank { base })
        File(dir, "$id.json.tmp").apply {
            writeText(LibraryFiles.toJson(result.library))
            if (!renameTo(File(dir, "$id.json"))) {
                File(dir, "$id.json").delete()
                check(renameTo(File(dir, "$id.json"))) { "Could not store the library" }
            }
        }
        id to result
    }

    companion object {
        /** The library that ships with the app (tools/feature-library). */
        const val STANDARD = "OpenSurvey_Standard"
        fun safe(name: String) = name.replace(Regex("[^A-Za-z0-9._-]+"), "_").take(60).ifBlank { "library" }
    }
}
