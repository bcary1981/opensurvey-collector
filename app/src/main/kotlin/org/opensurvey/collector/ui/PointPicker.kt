// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import org.opensurvey.collector.session.JobSession
import org.opensurvey.core.survey.JobPoint
import java.util.Locale

/**
 * A point-name field. Shows the matched point's coordinates underneath, or suggestions
 * (names starting with what was typed) as chips to tap.
 */
@Composable
fun PointPicker(label: String, value: String, points: List<JobPoint>, modifier: Modifier = Modifier, onChange: (String) -> Unit) {
    val match = remember(value, points) { JobSession.find(points, value) }
    val suggestions = remember(value, points) {
        val q = value.trim()
        if (q.isEmpty() || match != null) emptyList()
        else points.asSequence().filter { it.name.startsWith(q, ignoreCase = true) }.map { it.name }.sorted().take(12).toList()
    }
    Column(modifier) {
        OutlinedTextField(
            value, onChange,
            label = { Text(label) },
            singleLine = true,
            isError = value.isNotBlank() && match == null && suggestions.isEmpty(),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
            supportingText = {
                when {
                    match != null && match.hasGrid -> Text(
                        "N %.3f E %.3f%s".format(Locale.US, match.northing, match.easting, match.elevation?.let { " Z %.3f".format(Locale.US, it) } ?: ""),
                        maxLines = 1,
                    )
                    match != null -> Text("No grid coordinates", color = MaterialTheme.colorScheme.error)
                    value.isNotBlank() && suggestions.isEmpty() -> Text("No such point")
                    else -> Unit
                }
            },
        )
        if (suggestions.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                suggestions.forEach { n -> SuggestionChip(onClick = { onChange(n) }, label = { Text(n) }) }
            }
        }
    }
}
