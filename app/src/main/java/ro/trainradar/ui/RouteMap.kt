package ro.trainradar.ui

import android.graphics.Color
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import ro.trainradar.R
import ro.trainradar.engine.TripState
import ro.trainradar.map.mapStyleUrl
import ro.trainradar.model.TrainTimetable

private const val SRC_ROUTE = "route"
private const val SRC_STOPS = "stops"
private const val SRC_TRAIN = "train"
private const val SRC_ME = "me"
private const val SRC_RAIL = "orm"
private const val LAYER_RAIL = "orm-layer"

/** True when the app is in dark mode: the map switches to the dark style. */
val LocalDarkMap = staticCompositionLocalOf { false }

/** A MapView that follows the screen's lifecycle. */
@Composable
private fun rememberLifecycleMapView(): MapView {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val mapView = remember { MapView(context).apply { onCreate(null) } }
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> {}
            }
        }
        lifecycle.addObserver(obs)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) mapView.onStart()
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) mapView.onResume()
        onDispose {
            lifecycle.removeObserver(obs)
            mapView.onPause()
            mapView.onStop()
            mapView.onDestroy()
        }
    }
    return mapView
}

/** Map state shared by the train and the car screens. */
private class MapHolder {
    var map by mutableStateOf<MapLibreMap?>(null)
    var style by mutableStateOf<Style?>(null)
    var follow by mutableStateOf(true)
}

/** Loads the light or dark style (again when the theme changes) and adds the app's layers. */
@Composable
private fun rememberStyledMap(mapView: MapView, addLayers: (Style, Boolean) -> Unit): MapHolder {
    val holder = remember { MapHolder() }
    val dark = LocalDarkMap.current
    LaunchedEffect(mapView) {
        mapView.getMapAsync { m ->
            m.uiSettings.isRotateGesturesEnabled = false
            m.uiSettings.isTiltGesturesEnabled = false
            m.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) holder.follow = false
            }
            holder.map = m
        }
    }
    LaunchedEffect(holder.map, dark) {
        val m = holder.map ?: return@LaunchedEffect
        holder.style = null
        m.setStyle(Style.Builder().fromUri(mapStyleUrl(dark))) { s ->
            addLayers(s, dark)
            holder.style = s
        }
    }
    return holder
}

@Composable
fun RouteMap(
    train: TrainTimetable,
    destIndex: Int,
    trip: TripState?,
    myLat: Double?,
    myLon: Double?,
    modifier: Modifier = Modifier,
) {
    val mapView = rememberLifecycleMapView()
    val h = rememberStyledMap(mapView) { s, dark -> addTrainLayers(s, dark) }
    var railLayer by remember { mutableStateOf(true) }

    // Route line and stations.
    LaunchedEffect(h.style, train, destIndex) {
        val s = h.style ?: return@LaunchedEffect
        val pts = train.points.filter { it.hasCoords }
        val line = LineString.fromLngLats(pts.map { Point.fromLngLat(it.lon!!, it.lat!!) })
        s.getSourceAs<GeoJsonSource>(SRC_ROUTE)?.setGeoJson(Feature.fromGeometry(line))
        val stops = train.points.withIndex().filter { (i, p) -> p.hasCoords && (p.stop || i == destIndex) }.map { (i, p) ->
            Feature.fromGeometry(Point.fromLngLat(p.lon!!, p.lat!!)).apply {
                addStringProperty("name", p.name)
                addBooleanProperty("dest", i == destIndex)
            }
        }
        s.getSourceAs<GeoJsonSource>(SRC_STOPS)?.setGeoJson(FeatureCollection.fromFeatures(stops))
        if (pts.size >= 2 && trip?.routeLat == null) {
            val b = LatLngBounds.Builder()
            pts.forEach { b.include(LatLng(it.lat!!, it.lon!!)) }
            h.map?.moveCamera(CameraUpdateFactory.newLatLngBounds(b.build(), 60))
        }
    }

    // Train (on the route) and my GPS position.
    LaunchedEffect(h.style, trip?.routeLat, trip?.routeLon, myLat, myLon) {
        val s = h.style ?: return@LaunchedEffect
        val trainPt = trip?.routeLat?.let { la -> trip.routeLon?.let { lo -> Point.fromLngLat(lo, la) } }
        s.getSourceAs<GeoJsonSource>(SRC_TRAIN)?.setGeoJson(
            FeatureCollection.fromFeatures(listOfNotNull(trainPt?.let { Feature.fromGeometry(it) }))
        )
        val me = if (myLat != null && myLon != null) Point.fromLngLat(myLon, myLat) else null
        s.getSourceAs<GeoJsonSource>(SRC_ME)?.setGeoJson(
            FeatureCollection.fromFeatures(listOfNotNull(me?.let { Feature.fromGeometry(it) }))
        )
        val target = me ?: trainPt
        if (h.follow && target != null) {
            val zoom = h.map?.cameraPosition?.zoom?.coerceIn(10.0, 14.0) ?: 12.0
            h.map?.easeCamera(CameraUpdateFactory.newLatLngZoom(LatLng(target.latitude(), target.longitude()), zoom), 800)
        }
    }

    LaunchedEffect(h.style, railLayer) {
        h.style?.getLayer(LAYER_RAIL)?.setProperties(
            PropertyFactory.visibility(if (railLayer) Property.VISIBLE else Property.NONE)
        )
    }

    Box(modifier) {
        AndroidView(factory = { mapView }, modifier = Modifier.matchParentSize())
        Column(
            Modifier.align(Alignment.TopEnd).padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = Alignment.End,
        ) {
            if (!h.follow) FilledTonalButton(onClick = { h.follow = true }) { Text(stringResource(R.string.map_follow)) }
            FilledTonalButton(onClick = { railLayer = !railLayer }) {
                Text(stringResource(if (railLayer) R.string.map_hide_rail else R.string.map_show_rail))
            }
        }
    }
}

/** Car trip: road route, destination and my position. [route]: lat, lon. */
@Composable
fun CarMap(
    route: List<Pair<Double, Double>>,
    dest: Pair<Double, Double>,
    myLat: Double?,
    myLon: Double?,
    modifier: Modifier = Modifier,
) {
    val mapView = rememberLifecycleMapView()
    val h = rememberStyledMap(mapView) { s, dark -> addCarLayers(s, dark) }

    LaunchedEffect(h.style, route, dest) {
        val s = h.style ?: return@LaunchedEffect
        if (route.size >= 2) {
            s.getSourceAs<GeoJsonSource>(SRC_ROUTE)?.setGeoJson(
                Feature.fromGeometry(LineString.fromLngLats(route.map { Point.fromLngLat(it.second, it.first) }))
            )
        }
        s.getSourceAs<GeoJsonSource>(SRC_STOPS)?.setGeoJson(
            FeatureCollection.fromFeatures(listOf(Feature.fromGeometry(Point.fromLngLat(dest.second, dest.first)).apply {
                addBooleanProperty("dest", true)
                addStringProperty("name", "")
            }))
        )
        if (myLat == null) {
            val b = LatLngBounds.Builder().include(LatLng(dest.first, dest.second))
            route.forEach { b.include(LatLng(it.first, it.second)) }
            if (route.size >= 2) h.map?.moveCamera(CameraUpdateFactory.newLatLngBounds(b.build(), 60))
            else h.map?.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(dest.first, dest.second), 12.0))
        }
    }

    LaunchedEffect(h.style, myLat, myLon) {
        val s = h.style ?: return@LaunchedEffect
        val me = if (myLat != null && myLon != null) Point.fromLngLat(myLon, myLat) else null
        s.getSourceAs<GeoJsonSource>(SRC_ME)?.setGeoJson(
            FeatureCollection.fromFeatures(listOfNotNull(me?.let { Feature.fromGeometry(it) }))
        )
        if (h.follow && me != null) {
            val zoom = h.map?.cameraPosition?.zoom?.coerceIn(11.0, 16.0) ?: 14.0
            h.map?.easeCamera(CameraUpdateFactory.newLatLngZoom(LatLng(me.latitude(), me.longitude()), zoom), 800)
        }
    }

    Box(modifier) {
        AndroidView(factory = { mapView }, modifier = Modifier.matchParentSize())
        if (!h.follow) FilledTonalButton(
            onClick = { h.follow = true },
            modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
        ) { Text(stringResource(R.string.map_follow)) }
    }
}

private fun addRouteLine(s: Style) {
    s.addSource(GeoJsonSource(SRC_ROUTE))
    s.addLayer(
        LineLayer("route-casing", SRC_ROUTE).withProperties(
            PropertyFactory.lineColor(Color.WHITE),
            PropertyFactory.lineWidth(7f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        )
    )
    s.addLayer(
        LineLayer("route-line", SRC_ROUTE).withProperties(
            PropertyFactory.lineColor(Color.parseColor("#1B5E9E")),
            PropertyFactory.lineWidth(4f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        )
    )
}

private fun addStops(s: Style, dark: Boolean) {
    s.addSource(GeoJsonSource(SRC_STOPS))
    s.addLayer(
        CircleLayer("stops-dot", SRC_STOPS).withProperties(
            PropertyFactory.circleRadius(Expression.switchCase(Expression.get("dest"), Expression.literal(8f), Expression.literal(4.5f))),
            PropertyFactory.circleColor(
                Expression.switchCase(Expression.get("dest"), Expression.color(Color.parseColor("#D32F2F")), Expression.color(Color.WHITE))
            ),
            PropertyFactory.circleStrokeColor(Color.parseColor("#1B5E9E")),
            PropertyFactory.circleStrokeWidth(2f),
        )
    )
    s.addLayer(
        SymbolLayer("stops-label", SRC_STOPS).withProperties(
            PropertyFactory.textField(Expression.get("name")),
            // OpenFreeMap only serves Noto Sans glyphs; the MapLibre default font 404s.
            PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
            PropertyFactory.textSize(12f),
            PropertyFactory.textOffset(arrayOf(0f, 1.2f)),
            PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
            PropertyFactory.textColor(if (dark) Color.parseColor("#E8EEF4") else Color.parseColor("#102030")),
            PropertyFactory.textHaloColor(if (dark) Color.parseColor("#101418") else Color.WHITE),
            PropertyFactory.textHaloWidth(1.5f),
            PropertyFactory.textOptional(true),
        ).apply { minZoom = 8f }
    )
}

private fun addMe(s: Style) {
    s.addSource(GeoJsonSource(SRC_ME))
    s.addLayer(
        CircleLayer("me-halo", SRC_ME).withProperties(
            PropertyFactory.circleRadius(16f),
            PropertyFactory.circleColor(Color.parseColor("#331E88E5")),
        )
    )
    s.addLayer(
        CircleLayer("me-dot", SRC_ME).withProperties(
            PropertyFactory.circleRadius(6f),
            PropertyFactory.circleColor(Color.parseColor("#1E88E5")),
            PropertyFactory.circleStrokeColor(Color.WHITE),
            PropertyFactory.circleStrokeWidth(2f),
        )
    )
}

private fun addTrainLayers(s: Style, dark: Boolean) {
    // OpenRailwayMap overlay (online only; tracks, signals, max speeds).
    s.addSource(
        RasterSource(
            SRC_RAIL,
            TileSet("2.2.0", "https://tiles.openrailwaymap.org/standard/{z}/{x}/{y}.png").apply { maxZoom = 19f },
            256,
        )
    )
    s.addLayer(RasterLayer(LAYER_RAIL, SRC_RAIL).withProperties(PropertyFactory.rasterOpacity(if (dark) 0.6f else 0.75f)))
    addRouteLine(s)
    addStops(s, dark)
    s.addSource(GeoJsonSource(SRC_TRAIN))
    s.addLayer(
        CircleLayer("train-dot", SRC_TRAIN).withProperties(
            PropertyFactory.circleRadius(9f),
            PropertyFactory.circleColor(Color.parseColor("#FF8F00")),
            PropertyFactory.circleStrokeColor(Color.WHITE),
            PropertyFactory.circleStrokeWidth(3f),
        )
    )
    addMe(s)
}

private fun addCarLayers(s: Style, dark: Boolean) {
    addRouteLine(s)
    addStops(s, dark)
    addMe(s)
}
