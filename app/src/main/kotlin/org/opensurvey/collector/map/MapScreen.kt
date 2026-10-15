// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.map

import android.graphics.RectF
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import org.opensurvey.core.nmea.FixQuality

private const val SRC_POINTS = "os-points"
private const val SRC_LINES = "os-lines"
private const val SRC_ROVER = "os-rover"
private const val LYR_POINTS = "os-points-circle"
private const val LYR_LABELS = "os-points-label"
private const val LYR_LINES = "os-lines-line"
private const val LYR_ROVER = "os-rover-circle"
private const val FONT = "Noto Sans Regular"

/** The live map objects, created by the MapView and kept for the life of this screen. */
private class MapHolder {
    var map: MapLibreMap? = null
    var style: Style? = null
    var framed = false
}

@Composable
fun MapScreen(vm: MapViewModel, onStake: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val layers by vm.layers.collectAsStateWithLifecycle()
    val rover by vm.rover.collectAsStateWithLifecycle()
    val basemap by vm.basemap.collectAsStateWithLifecycle()
    val follow by vm.follow.collectAsStateWithLifecycle()
    var selected by remember { mutableStateOf<String?>(null) }
    var offlineOpen by remember { mutableStateOf(false) }
    val offlineAreas by vm.offline.areas.collectAsStateWithLifecycle()
    // Bumped whenever a style finishes loading, so the data effects run again on the new style.
    var styleVersion by remember { mutableIntStateOf(0) }
    val holder = remember { MapHolder() }

    val mapView = remember {
        MapLibre.getInstance(context)
        MapView(context).also { it.onCreate(null) }
    }

    DisposableEffect(lifecycle, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        // Adding the observer replays ON_START / ON_RESUME up to the current state.
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) mapView.onPause()
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) mapView.onStop()
            mapView.onDestroy()
            holder.map = null
            holder.style = null
        }
    }

    LaunchedEffect(mapView) {
        mapView.getMapAsync { map ->
            holder.map = map
            map.uiSettings.isRotateGesturesEnabled = false
            map.uiSettings.isTiltGesturesEnabled = false
            map.cameraPosition = CameraPosition.Builder().target(LatLng(39.0, -98.0)).zoom(3.5).build()
            map.addOnMapClickListener { ll ->
                val p = map.projection.toScreenLocation(ll)
                val r = 28f
                val hit = map.queryRenderedFeatures(RectF(p.x - r, p.y - r, p.x + r, p.y + r), LYR_POINTS).firstOrNull()
                selected = hit?.getStringProperty("name")
                hit != null
            }
            map.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) vm.setFollow(false)
            }
            loadStyle(context, map, vm.basemap.value) { style -> holder.style = style; styleVersion++ }
        }
    }

    LaunchedEffect(basemap) {
        val map = holder.map ?: return@LaunchedEffect
        holder.style = null
        loadStyle(context, map, basemap) { style -> holder.style = style; styleVersion++ }
    }

    LaunchedEffect(layers, styleVersion) {
        val style = holder.style ?: return@LaunchedEffect
        (style.getSource(SRC_POINTS) as? GeoJsonSource)?.setGeoJson(layers.points)
        (style.getSource(SRC_LINES) as? GeoJsonSource)?.setGeoJson(layers.lines)
        val map = holder.map ?: return@LaunchedEffect
        val b = layers.bounds
        if (!holder.framed && b != null && rover == null) {
            holder.framed = true
            if (b[0] == b[2] && b[1] == b[3]) map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(b[0], b[1]), 18.0))
            else map.moveCamera(CameraUpdateFactory.newLatLngBounds(LatLngBounds.from(b[2], b[3], b[0], b[1]), 80))
        }
    }

    LaunchedEffect(rover, styleVersion, follow) {
        val style = holder.style ?: return@LaunchedEffect
        val r = rover
        val src = style.getSource(SRC_ROVER) as? GeoJsonSource
        if (r == null) {
            src?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
            return@LaunchedEffect
        }
        src?.setGeoJson(Feature.fromGeometry(Point.fromLngLat(r.longitude, r.latitude)))
        style.getLayer(LYR_ROVER)?.setProperties(PropertyFactory.circleColor(fixColor(r.fix)))
        val map = holder.map ?: return@LaunchedEffect
        if (follow) {
            holder.framed = true
            val zoom = map.cameraPosition.zoom.coerceAtLeast(17.0)
            map.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(r.latitude, r.longitude), zoom), 500)
        }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())

        Column(Modifier.align(Alignment.TopStart).padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Basemap.entries.forEach { b ->
                    FilterChip(basemap == b, { vm.setBasemap(b) }, { Text(b.label) })
                }
            }
        }

        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(follow, { vm.setFollow(!follow) }, { Text(if (rover == null) "Follow (no position)" else "Follow rover") })
                OutlinedButton(onClick = {
                    vm.setFollow(false)
                    val map = holder.map
                    val b = layers.bounds
                    if (map != null && b != null) {
                        if (b[0] == b[2] && b[1] == b[3]) map.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(b[0], b[1]), 18.0))
                        else map.animateCamera(CameraUpdateFactory.newLatLngBounds(LatLngBounds.from(b[2], b[3], b[0], b[1]), 80))
                    }
                }) { Text("Whole job (${layers.count})") }
                OutlinedButton(onClick = { vm.offline.refresh(); offlineOpen = true }) { Text("Offline") }
            }
            selected?.let { name ->
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(name, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Button(onClick = { vm.stake(name); onStake(name); selected = null }) { Text("Stake") }
                        TextButton(onClick = { selected = null }) { Text("Close") }
                    }
                }
            }
            if (offlineOpen) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Offline areas", fontWeight = FontWeight.SemiBold)
                        if (offlineAreas.isEmpty()) Text("None saved yet.", style = MaterialTheme.typography.bodySmall)
                        offlineAreas.forEach { a ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                val pct = if (a.required > 0) (100 * a.completed / a.required) else 0
                                Text(
                                    "${a.name} · ${a.basemap} · " + when {
                                        a.error != null -> a.error
                                        a.done -> "%.1f MB".format(java.util.Locale.US, a.bytes / 1e6)
                                        else -> "$pct %"
                                    },
                                    modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                                )
                                if (a.id >= 0) TextButton(onClick = { vm.offline.delete(a.id) }) { Text("Delete") }
                            }
                        }
                        var note by remember { mutableStateOf<String?>(null) }
                        note?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                val map = holder.map
                                if (map != null) {
                                    val name = java.time.LocalDate.now().toString() + " " + (offlineAreas.size + 1)
                                    note = vm.offline.save(name, basemap, map.projection.visibleRegion.latLngBounds, map.cameraPosition.zoom - 2)
                                }
                            }) { Text("Save this view (${basemap.label})") }
                            TextButton(onClick = { offlineOpen = false }) { Text("Close") }
                        }
                        Text("Saves the visible area down to full detail. Job points and linework are always on the device.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (basemap.attribution.isNotEmpty()) {
                Text(basemap.attribution, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

private fun fixColor(f: FixQuality): String = when (f) {
    FixQuality.RTK_FIXED -> "#1B7F3B"
    FixQuality.RTK_FLOAT -> "#B26A00"
    else -> "#B3261E"
}

/**
 * Sets the basemap, then adds the job layers on top. Called again for every basemap change.
 * The same style URI is used for offline areas, so saved tiles are found again.
 */
private fun loadStyle(context: android.content.Context, map: MapLibreMap, basemap: Basemap, onLoaded: (Style) -> Unit) {
    map.setStyle(Style.Builder().fromUri(OfflineMaps.styleUri(context, basemap))) { style ->
        addJobLayers(style)
        onLoaded(style)
    }
}

private fun addJobLayers(style: Style) {
    val empty = FeatureCollection.fromFeatures(emptyList())
    style.addSource(GeoJsonSource(SRC_LINES, empty))
    style.addSource(GeoJsonSource(SRC_POINTS, empty))
    style.addSource(GeoJsonSource(SRC_ROVER, empty))
    style.addLayer(
        LineLayer(LYR_LINES, SRC_LINES).withProperties(
            PropertyFactory.lineColor(
                Expression.match(
                    Expression.get("kind"),
                    Expression.color(android.graphics.Color.parseColor("#FF6D00")),
                    Expression.stop("design", Expression.color(android.graphics.Color.parseColor("#2962FF"))),
                ),
            ),
            PropertyFactory.lineWidth(2.5f),
        ),
    )
    style.addLayer(
        CircleLayer(LYR_POINTS, SRC_POINTS).withProperties(
            PropertyFactory.circleRadius(5f),
            PropertyFactory.circleColor(
                Expression.match(
                    Expression.get("kind"),
                    Expression.color(android.graphics.Color.parseColor("#1565C0")),
                    Expression.stop("keyed", Expression.color(android.graphics.Color.parseColor("#7B1FA2"))),
                ),
            ),
            PropertyFactory.circleStrokeColor("#FFFFFF"),
            PropertyFactory.circleStrokeWidth(1.5f),
        ),
    )
    style.addLayer(
        SymbolLayer(LYR_LABELS, SRC_POINTS).withProperties(
            PropertyFactory.textField(Expression.get("name")),
            PropertyFactory.textFont(arrayOf(FONT)),
            PropertyFactory.textSize(12f),
            PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
            PropertyFactory.textOffset(arrayOf(0f, 0.6f)),
            PropertyFactory.textColor("#111111"),
            PropertyFactory.textHaloColor("#FFFFFF"),
            PropertyFactory.textHaloWidth(1.5f),
            PropertyFactory.textOptional(true),
        ),
    )
    style.addLayer(
        CircleLayer(LYR_ROVER, SRC_ROVER).withProperties(
            PropertyFactory.circleRadius(8f),
            PropertyFactory.circleColor("#B3261E"),
            PropertyFactory.circleStrokeColor("#FFFFFF"),
            PropertyFactory.circleStrokeWidth(3f),
        ),
    )
}
