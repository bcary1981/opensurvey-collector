// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.map

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.maplibre.android.MapLibre
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition
import java.io.File
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

/** One saved map area. */
data class OfflineArea(
    val id: Long,
    val name: String,
    val basemap: String,
    val completed: Long,
    val required: Long,
    val bytes: Long,
    val done: Boolean,
    val error: String? = null,
)

/**
 * Map areas saved for use without a signal: MapLibre's offline regions, downloaded for the
 * visible area of the chosen basemap. Tiles stay in MapLibre's cache database on the device.
 */
class OfflineMaps(private val context: Context) {
    private val _areas = MutableStateFlow<List<OfflineArea>>(emptyList())
    val areas: StateFlow<List<OfflineArea>> = _areas.asStateFlow()

    private val manager: OfflineManager by lazy {
        MapLibre.getInstance(context)
        OfflineManager.getInstance(context)
    }
    private val regions = HashMap<Long, OfflineRegion>()

    fun refresh() {
        manager.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
            override fun onList(offlineRegions: Array<OfflineRegion>?) {
                offlineRegions.orEmpty().forEach { r ->
                    regions[r.id] = r
                    watch(r, startDownload = false)
                    r.getStatus(object : OfflineRegion.OfflineRegionStatusCallback {
                        override fun onStatus(status: OfflineRegionStatus?) { status?.let { update(r, it, null) } }
                        override fun onError(error: String?) { update(r, null, error) }
                    })
                }
                if (offlineRegions.isNullOrEmpty()) _areas.value = emptyList()
            }

            override fun onError(error: String) {
                _areas.value = emptyList()
            }
        })
    }

    /**
     * Saves [bounds] of [basemap] from [minZoom] to the basemap's own maximum detail. Returns a
     * reason when the area is too large instead of starting a download that would be cut off.
     */
    fun save(name: String, basemap: Basemap, bounds: LatLngBounds, minZoom: Double): String? {
        if (basemap == Basemap.NONE) return "The plain background already works offline"
        val maxZoom = basemap.maxZoom.toDouble()
        val min = floor(minZoom).coerceIn(0.0, maxZoom)
        val tiles = tileCount(bounds, min.toInt(), maxZoom.toInt())
        if (tiles > MAX_TILES) return "That area needs about $tiles tiles; the limit is $MAX_TILES. Zoom in and save a smaller area."
        val def = OfflineTilePyramidRegionDefinition(
            styleUri(context, basemap), bounds, min, maxZoom, context.resources.displayMetrics.density,
        )
        val meta = "${basemap.name}\n$name".toByteArray(Charsets.UTF_8)
        manager.createOfflineRegion(def, meta, object : OfflineManager.CreateOfflineRegionCallback {
            override fun onCreate(offlineRegion: OfflineRegion) {
                regions[offlineRegion.id] = offlineRegion
                watch(offlineRegion, startDownload = true)
            }

            override fun onError(error: String) {
                _areas.value = _areas.value + OfflineArea(-1, name, basemap.label, 0, 0, 0, false, error)
            }
        })
        return null
    }

    fun delete(id: Long) {
        val r = regions[id] ?: return
        r.setDownloadState(OfflineRegion.STATE_INACTIVE)
        r.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
            override fun onDelete() {
                regions.remove(id)
                _areas.value = _areas.value.filter { it.id != id }
            }

            override fun onError(error: String) {
                _areas.value = _areas.value.map { if (it.id == id) it.copy(error = error) else it }
            }
        })
    }

    private fun watch(r: OfflineRegion, startDownload: Boolean) {
        r.setObserver(object : OfflineRegion.OfflineRegionObserver {
            override fun onStatusChanged(status: OfflineRegionStatus) {
                update(r, status, null)
                if (status.isComplete) r.setDownloadState(OfflineRegion.STATE_INACTIVE)
            }

            override fun onError(error: OfflineRegionError) {
                update(r, null, error.message)
            }

            override fun mapboxTileCountLimitExceeded(limit: Long) {
                update(r, null, "Tile limit of $limit reached; save a smaller area")
                r.setDownloadState(OfflineRegion.STATE_INACTIVE)
            }
        })
        if (startDownload) r.setDownloadState(OfflineRegion.STATE_ACTIVE)
    }

    private fun update(r: OfflineRegion, s: OfflineRegionStatus?, error: String?) {
        val meta = r.metadata.toString(Charsets.UTF_8).split('\n', limit = 2)
        val basemap = runCatching { Basemap.valueOf(meta[0]) }.getOrNull()?.label ?: meta[0]
        val old = _areas.value.firstOrNull { it.id == r.id }
        val a = OfflineArea(
            id = r.id,
            name = meta.getOrElse(1) { "Area" },
            basemap = basemap,
            completed = s?.completedResourceCount ?: old?.completed ?: 0,
            required = s?.requiredResourceCount ?: old?.required ?: 0,
            bytes = s?.completedResourceSize ?: old?.bytes ?: 0,
            done = s?.isComplete ?: old?.done ?: false,
            error = error,
        )
        _areas.value = (_areas.value.filter { it.id != r.id } + a).sortedBy { it.id }
    }

    companion object {
        const val MAX_TILES = 5_500

        /** Web-Mercator tiles covering [b] from [minZ] to [maxZ]. */
        fun tileCount(b: LatLngBounds, minZ: Int, maxZ: Int): Long {
            fun x(lon: Double, z: Int) = floor((lon + 180) / 360 * (1 shl z)).toLong()
            fun y(lat: Double, z: Int): Long {
                val r = Math.toRadians(lat.coerceIn(-85.05, 85.05))
                return floor((1 - ln(tan(r) + 1 / kotlin.math.cos(r)) / PI) / 2 * (1 shl z)).toLong()
            }
            var total = 0L
            for (z in minZ..maxZ) {
                val nx = x(b.longitudeEast, z) - x(b.longitudeWest, z) + 1
                val ny = y(b.latitudeSouth, z) - y(b.latitudeNorth, z) + 1
                total += nx * ny
            }
            return total
        }

        /**
         * The style URI for a basemap. Streets come from OpenFreeMap; the others are written as
         * local style files, so online and offline use the same definition.
         */
        fun styleUri(context: Context, basemap: Basemap): String {
            if (basemap == Basemap.STREETS) return STREETS_URL
            val dir = File(context.filesDir, "styles").apply { mkdirs() }
            val f = File(dir, basemap.name.lowercase() + ".json")
            val json = when (basemap) {
                Basemap.IMAGERY -> rasterStyle("https://basemap.nationalmap.gov/arcgis/rest/services/USGSImageryOnly/MapServer/tile/{z}/{y}/{x}", basemap)
                Basemap.TOPO -> rasterStyle("https://basemap.nationalmap.gov/arcgis/rest/services/USGSTopo/MapServer/tile/{z}/{y}/{x}", basemap)
                else -> """{"version":8,"glyphs":"$GLYPHS","sources":{},"layers":[{"id":"bg","type":"background","paint":{"background-color":"#F4F1EA"}}]}"""
            }
            if (!f.exists() || f.readText() != json) f.writeText(json)
            return "file://" + f.absolutePath
        }

        const val STREETS_URL = "https://tiles.openfreemap.org/styles/liberty"
        const val GLYPHS = "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf"

        private fun rasterStyle(tiles: String, b: Basemap): String =
            """{"version":8,"glyphs":"$GLYPHS","sources":{"base":{"type":"raster","tiles":["$tiles"],"tileSize":256,"maxzoom":${b.maxZoom},"attribution":"${b.attribution}"}},""" +
                """"layers":[{"id":"bg","type":"background","paint":{"background-color":"#DDDDDD"}},{"id":"base","type":"raster","source":"base"}]}"""
    }
}
