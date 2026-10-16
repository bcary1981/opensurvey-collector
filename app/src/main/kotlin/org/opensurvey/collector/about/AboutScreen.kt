// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.about

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

/** Where users can get the source, as the GPL requires. */
const val SOURCE_URL = "https://github.com/bcary1981/opensurvey-collector"

/** One library from the build's license report. */
data class LibraryNotice(
    val name: String,
    val coordinates: String,
    val licenses: List<String>,
    val url: String?,
)

/**
 * Reads the report the license gate bundles into the APK (every shipped Maven dependency
 * with its license), plus hand-maintained notices for anything not from Maven (native
 * libraries, data grids). Unknown fields are tolerated so a report format change can't crash.
 */
object Notices {
    const val REPORT_ASSET = "app/cash/licensee/artifacts.json"
    const val EXTRA_ASSET = "notices/third_party_extra.txt"

    fun libraries(context: Context): List<LibraryNotice> = runCatching {
        val arr = JSONArray(context.assets.open(REPORT_ASSET).bufferedReader().use { it.readText() })
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val group = o.optString("groupId")
            val artifact = o.optString("artifactId")
            val licenses = buildList {
                o.optJSONArray("spdxLicenses")?.let { a ->
                    for (j in 0 until a.length()) add(a.getJSONObject(j).optString("identifier"))
                }
                o.optJSONArray("unknownLicenses")?.let { a ->
                    for (j in 0 until a.length()) add(a.getJSONObject(j).optString("name").ifBlank { "See project" })
                }
            }
            val licenseUrl = o.optJSONArray("spdxLicenses")?.optJSONObject(0)?.optString("url")
            LibraryNotice(
                name = o.optString("name").ifBlank { artifact },
                coordinates = "$group:$artifact:${o.optString("version")}",
                licenses = licenses,
                url = o.optJSONObject("scm")?.optString("url")?.ifBlank { null } ?: licenseUrl?.ifBlank { null },
            )
        }.sortedBy { it.name.lowercase() }
    }.getOrDefault(emptyList())

    /**
     * Full license texts and notices: the Apache License 2.0 (most libraries), each MIT/BSD
     * library's own license (notices/licenses), and the LICENSE/NOTICE files that libraries ship
     * inside themselves, collected at build time (notices/extracted).
     */
    fun texts(context: Context): List<Pair<String, String>> = buildList {
        fun read(path: String) = runCatching { context.assets.open(path).bufferedReader().use { it.readText() } }.getOrNull()
        for (f in context.assets.list("notices/licenses").orEmpty().sorted()) {
            read("notices/licenses/$f")?.let { add(title(f) to it) }
        }
        for (f in context.assets.list("notices/extracted").orEmpty().filter { it != "index.txt" }.sorted()) {
            read("notices/extracted/$f")?.let { add(it.lineSequence().first() to it.substringAfter("\n").trim()) }
        }
    }

    private fun title(file: String) = when (file) {
        "Apache-2.0.txt" -> "Apache License 2.0 (applies to the libraries listed as Apache-2.0)"
        else -> file.removeSuffix(".txt").replace("__", ":")
    }

    fun extra(context: Context): String =
        runCatching { context.assets.open(EXTRA_ASSET).bufferedReader().use { it.readText() } }.getOrDefault("")
}

@Composable
fun AboutScreen() {
    val context = LocalContext.current
    val libs by produceState(emptyList<LibraryNotice>()) { value = withContext(Dispatchers.IO) { Notices.libraries(context) } }
    val extra by produceState("") { value = withContext(Dispatchers.IO) { Notices.extra(context) } }
    val texts by produceState(emptyList<Pair<String, String>>()) { value = withContext(Dispatchers.IO) { Notices.texts(context) } }
    val version = remember(context) {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("OpenSurvey Collector (working name)", style = MaterialTheme.typography.headlineSmall)
        Text("Version $version")
        Text("Copyright © 2026 Brandon Cary")
        Text(
            "Free and open-source software. Written from public specifications and the project's own " +
                "work; it contains no code, data or documentation from any survey equipment or software " +
                "vendor. Product names mentioned for compatibility belong to their owners.",
        )

        Text("License", style = MaterialTheme.typography.titleMedium)
        Text(
            "This app is free software under the GNU General Public License, version 3 or later. " +
                "Its core libraries are under the Apache License 2.0. It comes with no warranty: the " +
                "surveyor of record is responsible for checking results.",
        )
        Text(
            "Source code: $SOURCE_URL",
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.clickable { open(context, SOURCE_URL) },
        )

        Text("Open-source licenses", style = MaterialTheme.typography.titleMedium)
        if (libs.isEmpty()) Text("License report not found in this build.", color = MaterialTheme.colorScheme.error)
        libs.forEach { lib ->
            Column(
                Modifier.fillMaxWidth()
                    .clickable(enabled = lib.url != null) { lib.url?.let { open(context, it) } }
                    .padding(vertical = 6.dp),
            ) {
                Text(lib.name, fontWeight = FontWeight.SemiBold)
                Text(lib.licenses.joinToString(", ").ifBlank { "License not stated" }, style = MaterialTheme.typography.bodySmall)
                Text(lib.coordinates, style = MaterialTheme.typography.bodySmall)
            }
            HorizontalDivider()
        }
        if (extra.isNotBlank()) {
            Text("Other components", style = MaterialTheme.typography.titleMedium)
            Text(extra, style = MaterialTheme.typography.bodySmall)
        }

        Text("License texts and notices", style = MaterialTheme.typography.titleMedium)
        Text("The full license texts and copyright notices of the libraries in this app. Tap one to read it.", style = MaterialTheme.typography.bodySmall)
        if (texts.isEmpty()) Text("License texts not found in this build.", color = MaterialTheme.colorScheme.error)
        texts.forEach { (title, body) -> NoticeText(title, body) }
    }
}

@Composable
private fun NoticeText(title: String, body: String) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 6.dp)) {
        Text((if (open) "▾ " else "▸ ") + title, fontWeight = FontWeight.SemiBold)
        if (open) Text(body, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp)
    }
    HorizontalDivider()
}

private fun open(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}
