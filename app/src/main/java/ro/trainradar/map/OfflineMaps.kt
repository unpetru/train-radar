package ro.trainradar.map

import android.content.Context
import org.json.JSONObject
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition
import ro.trainradar.model.TrainTimetable
import kotlin.math.max
import kotlin.math.min

const val MAP_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"
const val MAP_STYLE_DARK_URL = "https://tiles.openfreemap.org/styles/dark"

fun mapStyleUrl(dark: Boolean) = if (dark) MAP_STYLE_DARK_URL else MAP_STYLE_URL

/**
 * Saves the map along the route on the phone so it still draws in tunnels and dead zones:
 * the whole route at low zoom, plus a ~5 km corridor at street-level zoom.
 */
object OfflineMaps {

    /** Routes kept besides the current one; older ones are deleted so the map cache does not grow forever. */
    const val KEEP_ROUTES = 6

    /** Which saved routes to delete: other versions, and all but the [keep] newest besides [current]. */
    fun routesToDelete(saved: Map<String, Long>, current: String, keep: Int = KEEP_ROUTES): Set<String> {
        val others = saved.filterKeys { it != current }
        val stale = others.keys.filterNot { it.startsWith("v2-") }.toSet()
        val newest = others.filterKeys { it !in stale }.entries.sortedByDescending { it.value }.take(keep).map { it.key }
        return others.keys - newest.toSet()
    }

    data class Progress(val doneRegions: Int, val totalRegions: Int, val failed: Boolean = false)

    fun downloadRoute(context: Context, train: TrainTimetable, onProgress: (Progress) -> Unit) {
        val pts = train.points.filter { it.hasCoords }
        if (pts.size < 2) return
        download(context, "${train.number}-${train.validFrom}", pts.map { Triple(it.lat!!, it.lon!!, it.kmM.toDouble()) }, onProgress)
    }

    /** Same for a car route ([line]: lat, lon points along the road). */
    fun downloadLine(context: Context, key: String, line: List<Pair<Double, Double>>, onProgress: (Progress) -> Unit) {
        if (line.size < 2) return
        var acc = 0.0
        val pts = line.mapIndexed { i, p ->
            if (i > 0) acc += ro.trainradar.data.TransitousParse.haversine(line[i - 1], p)
            Triple(p.first, p.second, acc)
        }
        download(context, key, pts, onProgress)
    }

    /** [pts]: lat, lon, metres from the start. */
    private fun download(context: Context, routeKey: String, pts: List<Triple<Double, Double, Double>>, onProgress: (Progress) -> Unit) {
        // v2: both the light and the dark map style (tiles are shared, only the style files differ).
        val key = "v2-$routeKey"
        val manager = OfflineManager.getInstance(context)
        val density = context.resources.displayMetrics.density

        val shapes = ArrayList<Pair<LatLngBounds, IntRange>>()
        shapes += bounds(pts.map { it.first to it.second }, 0.15) to (5..10)
        // corridor chunks of ~25 km
        var chunk = ArrayList<Pair<Double, Double>>()
        var chunkStart = pts.first().third
        for (p in pts) {
            chunk += p.first to p.second
            if (p.third - chunkStart > 25_000) {
                shapes += bounds(chunk, 0.04) to (11..13)
                chunk = arrayListOf(p.first to p.second)
                chunkStart = p.third
            }
        }
        if (chunk.size > 1) shapes += bounds(chunk, 0.04) to (11..13)
        val boxes = listOf(MAP_STYLE_URL, MAP_STYLE_DARK_URL).flatMap { style -> shapes.map { Triple(style, it.first, it.second) } }

        manager.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
            override fun onList(offlineRegions: Array<OfflineRegion>?) {
                val all = offlineRegions.orEmpty().map { r ->
                    val meta = runCatching { JSONObject(String(r.metadata)) }.getOrNull()
                    Triple(r, meta?.optString("route").orEmpty(), meta?.optLong("at", 0L) ?: 0L)
                }
                val savedAt = HashMap<String, Long>()
                for ((_, route, at) in all) savedAt[route] = maxOf(savedAt[route] ?: 0L, at)
                val drop = routesToDelete(savedAt, key)
                all.filter { it.second in drop }.forEach { it.first.delete(noopDelete) }
                val existing = all.filter { it.second == key }.map { it.first }
                if (existing.size >= boxes.size) {
                    onProgress(Progress(boxes.size, boxes.size))
                    return
                }
                existing.forEach { it.delete(noopDelete) }
                var done = 0
                val now = System.currentTimeMillis()
                boxes.forEachIndexed { i, (style, b, zooms) ->
                    val def = OfflineTilePyramidRegionDefinition(
                        style, b, zooms.first.toDouble(), zooms.last.toDouble(), density,
                    )
                    val meta = JSONObject().put("route", key).put("chunk", i).put("at", now).toString().toByteArray()
                    manager.createOfflineRegion(def, meta, object : OfflineManager.CreateOfflineRegionCallback {
                        override fun onCreate(offlineRegion: OfflineRegion) {
                            offlineRegion.setObserver(object : OfflineRegion.OfflineRegionObserver {
                                override fun onStatusChanged(status: OfflineRegionStatus) {
                                    if (status.isComplete) {
                                        offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                                        done++
                                        onProgress(Progress(done, boxes.size))
                                    }
                                }

                                override fun onError(error: OfflineRegionError) {}
                                override fun mapboxTileCountLimitExceeded(limit: Long) {
                                    onProgress(Progress(done, boxes.size, failed = true))
                                }
                            })
                            offlineRegion.setDownloadState(OfflineRegion.STATE_ACTIVE)
                        }

                        override fun onError(error: String) {
                            onProgress(Progress(done, boxes.size, failed = true))
                        }
                    })
                }
            }

            override fun onError(error: String) {
                onProgress(Progress(0, boxes.size, failed = true))
            }
        })
    }

    private val noopDelete = object : OfflineRegion.OfflineRegionDeleteCallback {
        override fun onDelete() {}
        override fun onError(error: String) {}
    }

    private fun bounds(points: List<Pair<Double, Double>>, pad: Double): LatLngBounds {
        var s = 90.0; var n = -90.0; var w = 180.0; var e = -180.0
        for ((la, lo) in points) {
            s = min(s, la); n = max(n, la); w = min(w, lo); e = max(e, lo)
        }
        return LatLngBounds.Builder()
            .include(LatLng(n + pad, e + pad))
            .include(LatLng(s - pad, w - pad))
            .build()
    }
}
