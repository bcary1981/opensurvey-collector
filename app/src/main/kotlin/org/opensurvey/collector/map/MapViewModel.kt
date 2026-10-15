// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.map

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import org.opensurvey.collector.session.JobSession
import kotlinx.coroutines.flow.map
import org.opensurvey.core.nmea.FixQuality
import org.opensurvey.platform.gnss.GnssHub
import org.opensurvey.core.io.ExportData
import org.opensurvey.core.io.LineGeometry
import org.opensurvey.core.survey.PointSource

/** Background maps. All free to use without a key; each carries its required attribution. */
enum class Basemap(val label: String, val attribution: String, val maxZoom: Int) {
    STREETS("Streets", "© OpenFreeMap © OpenMapTiles · Data © OpenStreetMap contributors", 14),
    IMAGERY("Imagery (US)", "USGS The National Map: Orthoimagery", 16),
    TOPO("Topo (US)", "USGS The National Map", 16),
    NONE("Plain", "", 0),
}

data class MapRover(val latitude: Double, val longitude: Double, val fix: FixQuality)

/** What the map draws: job points, linework and the rover, as GeoJSON for MapLibre. */
data class MapLayers(val points: FeatureCollection, val lines: FeatureCollection, val count: Int, val bounds: DoubleArray?)

class MapViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("map", Context.MODE_PRIVATE)

    private val _basemap = MutableStateFlow(
        runCatching { Basemap.valueOf(prefs.getString("basemap", null) ?: "") }.getOrDefault(Basemap.STREETS),
    )
    val basemap: StateFlow<Basemap> = _basemap.asStateFlow()

    fun setBasemap(b: Basemap) {
        _basemap.value = b
        prefs.edit().putString("basemap", b.name).apply()
    }

    private val _follow = MutableStateFlow(true)
    val follow: StateFlow<Boolean> = _follow.asStateFlow()
    fun setFollow(on: Boolean) { _follow.value = on }

    val layers: StateFlow<MapLayers> = combine(JobSession.points, JobSession.library, JobSession.converter, JobSession.design) { pts, lib, conv, design ->
        val features = pts.mapNotNull { p ->
            val lat = p.latitude ?: return@mapNotNull null
            val lon = p.longitude ?: return@mapNotNull null
            Feature.fromGeometry(Point.fromLngLat(lon, lat)).apply {
                addStringProperty("name", p.name)
                addStringProperty("code", p.code)
                addStringProperty("kind", if (p.source == PointSource.GNSS) "measured" else "keyed")
            }
        }
        val lines = if (lib == null || conv == null) emptyList() else {
            val data = ExportData.build("", pts, lib, conv.system.unit, null) { n, e -> conv.toGeodetic(n, e, null).let { it.latitude to it.longitude } }
            data.linework.mapNotNull { l ->
                val coords = LineGeometry.densify(LineGeometry.path(l), LineGeometry.isClosed(l))
                if (coords.size < 2) return@mapNotNull null
                val ll = coords.map { c -> conv.toGeodetic(c.n, c.e, null).let { g -> Point.fromLngLat(g.longitude, g.latitude) } }
                Feature.fromGeometry(LineString.fromLngLats(ll)).apply { addStringProperty("code", l.code) }
            }
        }
        // Alignments, sampled finely enough for the curves to look right at street zoom.
        val designLines = if (conv == null) emptyList() else design.alignments.mapNotNull { a ->
            val h = a.horizontal
            val steps = (h.length / 2.0).toInt().coerceIn(20, 2000)
            val ll = (0..steps).map { i ->
                val c = h.pointAt(h.startStation + h.length * i / steps)
                conv.toGeodetic(c.n, c.e, null).let { g -> Point.fromLngLat(g.longitude, g.latitude) }
            }
            Feature.fromGeometry(LineString.fromLngLats(ll)).apply {
                addStringProperty("code", a.name)
                addStringProperty("kind", "design")
            }
        }
        val bounds = if (features.isEmpty()) null else {
            val lats = pts.mapNotNull { it.latitude }
            val lons = pts.mapNotNull { it.longitude }
            doubleArrayOf(lats.min(), lons.min(), lats.max(), lons.max())
        }
        MapLayers(FeatureCollection.fromFeatures(features), FeatureCollection.fromFeatures(lines + designLines), features.size, bounds)
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MapLayers(FeatureCollection.fromFeatures(emptyList()), FeatureCollection.fromFeatures(emptyList()), 0, null))

    /** Rover from the receiver; shown even without a coordinate system (lat/lon is enough). */
    val rover: StateFlow<MapRover?> = GnssHub.gnss.map { s ->
        val lat = s.latitude
        val lon = s.longitude
        if (lat == null || lon == null || s.fixQuality == FixQuality.INVALID) null else MapRover(lat, lon, s.fixQuality)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val offline = OfflineMaps(app)

    fun stake(name: String) {
        JobSession.stakeTarget.value = name
    }
}
