// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.measure

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.opensurvey.core.geodesy.ProjectionCatalog
import org.opensurvey.core.geodesy.ProjectionDef
import org.opensurvey.core.geodesy.Spcs83
import org.opensurvey.core.geodesy.Utm
import org.opensurvey.core.nmea.GnssState
import org.opensurvey.core.survey.CoordinateSystem
import org.opensurvey.core.survey.LengthUnit

/**
 * Picks the job's projection, unit and geoid. Zones covering the rover's position are listed
 * first; any State Plane zone or the local UTM zone can be chosen by search.
 */
@Composable
fun CoordinateSystemDialog(
    current: CoordinateSystem?,
    gnss: GnssState,
    geoids: List<String>,
    onImportGeoid: suspend (android.net.Uri) -> String?,
    onSave: (CoordinateSystem) -> Unit,
    onDismiss: () -> Unit,
) {
    var projectionId by remember { mutableStateOf(current?.projectionId) }
    var unit by remember { mutableStateOf(current?.unit ?: LengthUnit.US_SURVEY_FOOT) }
    var geoid by remember { mutableStateOf(current?.geoidId) }
    var geoidList by remember { mutableStateOf(geoids) }
    var query by remember { mutableStateOf("") }
    var datum by remember { mutableStateOf(current?.receiverDatum ?: org.opensurvey.core.survey.ReceiverDatum.AS_IS) }
    var customOpen by remember { mutableStateOf(current?.projectionId?.contains(':') == true) }
    val customValues = current?.projectionId?.takeIf { it.contains(':') }?.substringAfter(':')?.split(',').orEmpty()
    var customKind by remember { mutableStateOf(current?.projectionId?.substringBefore(':')?.takeIf { it == "LCC" } ?: "TM") }
    var c1 by remember { mutableStateOf(customValues.getOrElse(0) { "" }) }
    var c2 by remember { mutableStateOf(customValues.getOrElse(1) { "" }) }
    var c3 by remember { mutableStateOf(customValues.getOrElse(2) { "" }) }
    var c4 by remember { mutableStateOf(customValues.getOrElse(3) { "" }) }
    var c5 by remember { mutableStateOf(customValues.getOrElse(4) { "" }) }
    var c6 by remember { mutableStateOf(customValues.getOrElse(5) { "" }) }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            onImportGeoid(uri)?.let { name ->
                geoidList = (geoidList + name).distinct().sorted()
                geoid = name
            }
        }
    }

    val lat = gnss.latitude
    val lon = gnss.longitude
    val suggested: List<ProjectionDef> = remember(lat, lon) {
        if (lat == null || lon == null) emptyList()
        else ProjectionCatalog.spcsZonesAt(lat, lon) + Utm.zone(Utm.zoneFor(lon), lat >= 0)
    }
    val searched: List<ProjectionDef> = remember(query) {
        if (query.isBlank()) emptyList()
        else Spcs83.zones.filter { it.name.contains(query.trim(), ignoreCase = true) }.take(30)
    }
    val selected = projectionId?.let { ProjectionCatalog.find(it) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Coordinate system") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(selected?.let { "Selected: ${it.name}" } ?: "No zone selected", style = MaterialTheme.typography.titleSmall)
                LazyColumn(Modifier.heightIn(max = 260.dp)) {
                    if (suggested.isNotEmpty()) {
                        item { Text("At your position", style = MaterialTheme.typography.labelLarge) }
                        items(suggested, key = { "s-" + it.id }) { z -> ZoneRow(z, z.id == projectionId) { projectionId = z.id } }
                    } else {
                        item { Text("No position yet: search for a State Plane zone.", style = MaterialTheme.typography.bodySmall) }
                    }
                    item {
                        OutlinedTextField(
                            query, { query = it }, Modifier.fillMaxWidth().padding(top = 8.dp),
                            label = { Text("Search State Plane zones") }, singleLine = true,
                        )
                    }
                    items(searched, key = { "q-" + it.id }) { z -> ZoneRow(z, z.id == projectionId) { projectionId = z.id } }
                }
                TextButton(onClick = { customOpen = !customOpen }) { Text(if (customOpen) "Hide custom projection" else "Custom projection (low-distortion, county, other grids)…") }
                if (customOpen) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(customKind == "TM", { customKind = "TM" }, { Text("Transverse Mercator") })
                        FilterChip(customKind == "LCC", { customKind = "LCC" }, { Text("Lambert (2 parallels)") })
                    }
                    val labels = if (customKind == "TM") listOf("Origin latitude°", "Central meridian°", "Scale k₀", "False easting (m)", "False northing (m)")
                    else listOf("Origin latitude°", "Central meridian°", "Std parallel 1°", "Std parallel 2°", "False easting (m)", "False northing (m)")
                    val values = listOf(c1, c2, c3, c4, c5, c6)
                    val setters = listOf<(String) -> Unit>({ c1 = it }, { c2 = it }, { c3 = it }, { c4 = it }, { c5 = it }, { c6 = it })
                    labels.forEachIndexed { i, l ->
                        OutlinedTextField(values[i], setters[i], Modifier.fillMaxWidth(), label = { Text(l) }, singleLine = true)
                    }
                    val id = customKind + ":" + values.take(labels.size).joinToString(",") { it.trim() }
                    val def = ProjectionCatalog.custom(id)
                    OutlinedButton(enabled = def != null, onClick = { projectionId = id }) { Text(if (def == null) "Enter all values" else "Use this projection") }
                    Text("GRS80 ellipsoid, NAD83 datum. Values in degrees and metres as published for the projection.", style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider()
                Text("Receiver positions are in", style = MaterialTheme.typography.labelLarge)
                org.opensurvey.core.survey.ReceiverDatum.entries.forEach { d ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = datum == d, onClick = { datum = d })
                        Text(d.label)
                    }
                }
                Text(
                    "Choose ITRF when corrections come from a PPP/RTX service or a network broadcasting ITRF; " +
                        "the app then transforms each position to NAD83(2011) at its observation date. Most state RTK networks broadcast NAD83: leave it as received.",
                    style = MaterialTheme.typography.bodySmall,
                )
                HorizontalDivider()
                Text("Units", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(LengthUnit.US_SURVEY_FOOT to "US ft", LengthUnit.INTERNATIONAL_FOOT to "Intl ft", LengthUnit.METER to "Metres")
                        .forEach { (u, label) -> FilterChip(selected = unit == u, onClick = { unit = u }, label = { Text(label) }) }
                }
                Text("Geoid model", style = MaterialTheme.typography.labelLarge)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = geoid == null, onClick = { geoid = null })
                    Text("None (ellipsoid heights)")
                }
                geoidList.forEach { g ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = geoid == g, onClick = { geoid = g })
                        Text(g)
                    }
                }
                OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }) { Text("Load geoid file (.bin)") }
                Text(
                    "Use an NGS GEOID18 grid file (for example g2018u0.bin) for elevations. Without one, " +
                        "exports carry ellipsoid heights and say so.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = projectionId != null, onClick = {
                projectionId?.let { onSave(CoordinateSystem(it, unit, geoid, receiverDatum = datum)) }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun ZoneRow(z: ProjectionDef, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onClick)
        Column {
            Text(z.name)
            Text(z.epsg?.let { "EPSG:$it" } ?: z.id, style = MaterialTheme.typography.bodySmall)
        }
    }
}
