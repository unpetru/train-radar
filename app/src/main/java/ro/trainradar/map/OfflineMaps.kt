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

/**
 * Saves the map along the route on the phone so it still draws in tunnels and dead zones:
 * the whole route at low zoom, plus a ~5 km corridor at street-level zoom.
 */
object OfflineMaps {

    data class Progress(val doneRegions: Int, val totalRegions: Int, val failed: Boolean = false)

    fun downloadRoute(context: Context, train: TrainTimetable, onProgress: (Progress) -> Unit) {
        val key = "${train.number}-${train.validFrom}"
        val pts = train.points.filter { it.hasCoords }
        if (pts.size < 2) return
        val manager = OfflineManager.getInstance(context)
        val density = context.resources.displayMetrics.density

        val boxes = ArrayList<Pair<LatLngBounds, IntRange>>()
        boxes += bounds(pts.map { it.lat!! to it.lon!! }, 0.15) to (5..10)
        // corridor chunks of ~25 km
        var chunk = ArrayList<Pair<Double, Double>>()
        var chunkStartKm = pts.first().kmM
        for (p in pts) {
            chunk += p.lat!! to p.lon!!
            if (p.kmM - chunkStartKm > 25_000) {
                boxes += bounds(chunk, 0.04) to (11..13)
                chunk = arrayListOf(p.lat to p.lon)
                chunkStartKm = p.kmM
            }
        }
        if (chunk.size > 1) boxes += bounds(chunk, 0.04) to (11..13)

        manager.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
            override fun onList(offlineRegions: Array<OfflineRegion>?) {
                val existing = offlineRegions.orEmpty().filter {
                    runCatching { JSONObject(String(it.metadata)).optString("route") == key }.getOrDefault(false)
                }
                if (existing.size >= boxes.size) {
                    onProgress(Progress(boxes.size, boxes.size))
                    return
                }
                existing.forEach { it.delete(noopDelete) }
                var done = 0
                boxes.forEachIndexed { i, (b, zooms) ->
                    val def = OfflineTilePyramidRegionDefinition(
                        MAP_STYLE_URL, b, zooms.first.toDouble(), zooms.last.toDouble(), density,
                    )
                    val meta = JSONObject().put("route", key).put("chunk", i).toString().toByteArray()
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
