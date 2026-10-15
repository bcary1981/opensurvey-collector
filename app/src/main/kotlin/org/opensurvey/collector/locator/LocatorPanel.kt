// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.locator

import android.annotation.SuppressLint
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.opensurvey.core.io.LocatorFormat

/** Saved locator settings: which columns hold which value ("" = labelled values). */
object LocatorSettings {
    private const val PREFS = "locator"

    fun load(context: Context): LocatorFormat {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val cols = p.getString("columns", "").orEmpty()
        return parseColumns(cols) ?: LocatorFormat.Labelled
    }

    fun save(context: Context, columns: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("columns", columns).apply()
    }

    fun columnsText(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("columns", "").orEmpty()

    /** "depth,current,frequency,signal" as 1-based column numbers, blanks allowed: "2,3,,4". */
    fun parseColumns(s: String): LocatorFormat.Columns? {
        if (s.isBlank()) return null
        val f = s.split(',').map { it.trim().toIntOrNull()?.minus(1)?.takeIf { i -> i >= 0 } }
        if (f.all { it == null }) return null
        return LocatorFormat.Columns(f.getOrNull(0), f.getOrNull(1), f.getOrNull(2), f.getOrNull(3))
    }
}

/**
 * Receiver tab section for a cable and pipe locator: connect over Bluetooth, see what it sends,
 * choose how it's read. Fresh readings are attached to shots on the Measure tab.
 */
@SuppressLint("MissingPermission") // the Receiver tab only shows devices once BLUETOOTH_CONNECT is granted
@Composable
fun LocatorPanel(devices: List<Pair<String, String>>) {
    val context = LocalContext.current
    val state by LocatorLink.state.collectAsStateWithLifecycle()
    val latest by LocatorLink.latest.collectAsStateWithLifecycle()
    val raw by LocatorLink.raw.collectAsStateWithLifecycle()
    var columns by remember { mutableStateOf(LocatorSettings.columnsText(context)) }
    var labelled by remember { mutableStateOf(columns.isBlank()) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Utility locator", fontWeight = FontWeight.SemiBold)
            when (val s = state) {
                LocatorState.Idle, is LocatorState.Failed -> {
                    (s as? LocatorState.Failed)?.let { Text(it.reason, color = MaterialTheme.colorScheme.error) }
                    Text("Connect a locator that sends readings over Bluetooth to add depth, current and frequency to your shots.", style = MaterialTheme.typography.bodySmall)
                    devices.forEach { (name, address) ->
                        OutlinedButton(onClick = {
                            LocatorLink.format = LocatorSettings.load(context)
                            LocatorLink.connect(context, address, name)
                        }, modifier = Modifier.fillMaxWidth()) { Text("Connect $name") }
                    }
                }
                is LocatorState.Connecting -> Text("Connecting to ${s.name}…")
                is LocatorState.Connected -> {
                    Text("Connected: ${s.name}")
                    OutlinedButton(onClick = { LocatorLink.disconnect() }) { Text("Disconnect") }
                }
            }
            latest?.let { t ->
                val a = t.reading.attributes()
                Text(if (a.isEmpty()) "Last line had no values" else a.entries.joinToString("  ") { "${it.key} ${it.value}" }, fontFamily = FontFamily.Monospace)
            }
            if (raw.isNotEmpty()) {
                Text("What it sends:", style = MaterialTheme.typography.bodySmall)
                raw.takeLast(4).forEach { Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, maxLines = 1) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(labelled, {
                    labelled = true; columns = ""
                    LocatorSettings.save(context, ""); LocatorLink.format = LocatorFormat.Labelled
                }, { Text("Labelled values") })
                FilterChip(!labelled, { labelled = false }, { Text("Columns") })
            }
            if (!labelled) {
                OutlinedTextField(
                    columns,
                    {
                        columns = it
                        LocatorSettings.save(context, it)
                        LocatorLink.format = LocatorSettings.parseColumns(it) ?: LocatorFormat.Labelled
                    },
                    label = { Text("Columns: depth, current, frequency, signal") },
                    placeholder = { Text("e.g. 2,3,4,") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Column numbers in a comma-separated line, counting from 1; leave a place empty if it isn't sent.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
