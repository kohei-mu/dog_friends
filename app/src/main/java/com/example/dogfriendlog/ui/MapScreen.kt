@file:Suppress("DEPRECATION")

package com.example.dogfriendlog.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavHostController
import com.example.dogfriendlog.BuildConfig
import com.example.dogfriendlog.data.Encounter
import kotlinx.coroutines.delay
import org.maplibre.android.MapLibre
import org.maplibre.android.annotations.Marker
import org.maplibre.android.annotations.MarkerOptions
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import java.net.URI

internal data class MapProviderConfig(val styleUrl: String, val attribution: String, val attributionUrl: String) {
    val host get() = httpsHost(styleUrl)
    val ready get() = host != null && attribution.isNotBlank() && httpsHost(attributionUrl) != null

    private fun httpsHost(value: String) = runCatching {
        val url = URI(value)
        url.host.takeIf { url.scheme == "https" && url.userInfo == null }
    }.getOrNull()
}

internal val mapProvider = MapProviderConfig(BuildConfig.MAP_STYLE_URL, BuildConfig.MAP_ATTRIBUTION, BuildConfig.MAP_ATTRIBUTION_URL)
private val tokyo = LatLng(35.681236, 139.767125)

@Composable
internal fun MapPanel(
    visits: List<Encounter>, allowed: Boolean, names: Map<String, String>, nav: NavHostController,
) {
    var openBlank by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf<List<Encounter>>(emptyList()) }
    LaunchedEffect(visits) { selected = emptyList() }
    when {
        !mapProvider.ready -> Text("地図配信は未設定です。座標付きの出会いを一覧で確認できます。")
        !allowed -> {
            Text("外部地図通信はオフです。座標付きの出会いを一覧で確認できます。")
            TextButton(onClick = { nav.openTab("settings") }) { Text("外部地図通信の設定") }
        }
        visits.isEmpty() && !openBlank -> TextButton(onClick = { openBlank = true }) { Text("東京駅を中心に地図を開く") }
        else -> {
            MapSurface(visits, selectGroup = { selected = it })
            if (selected.isNotEmpty()) {
                AlertDialog(onDismissRequest = { selected = emptyList() },
                    title = { Text("この地点の出会い ${selected.size}件") },
                    text = {
                        LazyColumn(Modifier.heightIn(max = 320.dp)) {
                            items(selected, key = { it.id }) { visit ->
                                TextButton(onClick = { selected = emptyList(); nav.navigate("visit/${visit.id}/${visit.dogId}") }) {
                                    Text(listOfNotNull(names[visit.dogId], dateTime(visit.encounteredAt), visit.placeName).joinToString(" · "))
                                }
                            }
                        }
                    },
                    confirmButton = { TextButton(onClick = { selected = emptyList() }) { Text("閉じる") } })
            }
        }
    }
}

@Composable
internal fun CoordinatePicker(center: LatLng?, recenterRequest: Int, coordinate: LatLng?, onSelect: (LatLng) -> Unit) {
    MapSurface(emptyList(), center = center, recenterRequest = recenterRequest, coordinate = coordinate, selectCoordinate = onSelect)
}

@Composable
private fun MapSurface(
    visits: List<Encounter>, center: LatLng? = null, recenterRequest: Int = 0, coordinate: LatLng? = null,
    selectGroup: ((List<Encounter>) -> Unit)? = null, selectCoordinate: ((LatLng) -> Unit)? = null,
) {
    var failed by remember(visits) { mutableStateOf(false) }
    var ready by remember(visits) { mutableStateOf(false) }
    var retry by rememberSaveable { mutableIntStateOf(0) }
    val uri = LocalUriHandler.current
    val selectedGroup by rememberUpdatedState(selectGroup)
    val selectedCoordinate by rememberUpdatedState(selectCoordinate)
    // A missing initial style or visible tile response can leave the map loading indefinitely.
    LaunchedEffect(visits, retry, ready, failed) {
        if (!ready && !failed) { delay(12_000); failed = true }
    }
    if (failed) {
        Text("地図を読み込めませんでした。座標付きの記録は引き続き利用できます。")
        TextButton(onClick = { retry++; ready = false; failed = false }) { Text("再試行") }
    } else {
        val context = LocalContext.current
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val mapView = remember(context, visits, retry) {
            MapLibre.getInstance(context.applicationContext)
            MapView(context, MapLibreMapOptions.createFromAttributes(context).textureMode(true))
        }
        var pickerMap by remember(mapView) { mutableStateOf<MapLibreMap?>(null) }
        var picked by remember(mapView) { mutableStateOf<Marker?>(null) }
        LaunchedEffect(pickerMap, center, recenterRequest) {
            pickerMap?.moveCamera(CameraUpdateFactory.newLatLngZoom(center ?: tokyo, 13.0))
        }
        LaunchedEffect(pickerMap, coordinate) {
            val map = pickerMap ?: return@LaunchedEffect
            picked?.let(map::removeMarker)
            picked = coordinate?.let { map.addMarker(MarkerOptions().position(it)) }
        }
        DisposableEffect(mapView, lifecycle) {
            var active = true
            mapView.onCreate(null)
            mapView.addOnDidFailLoadingMapListener { if (active) failed = true }
            mapView.addOnDidFinishRenderingMapListener { fully -> if (active && fully) ready = true }
            var started = false
            var resumed = false
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> { mapView.onStart(); started = true }
                    Lifecycle.Event.ON_RESUME -> { mapView.onResume(); resumed = true }
                    Lifecycle.Event.ON_PAUSE -> { mapView.onPause(); resumed = false }
                    Lifecycle.Event.ON_STOP -> { mapView.onStop(); started = false }
                    else -> Unit
                }
            }
            lifecycle.addObserver(observer)
            mapView.getMapAsync { map ->
                if (!active) return@getMapAsync
                map.setPrefetchesTiles(false)
                map.setStyle(mapProvider.styleUrl) {
                    if (!active) return@setStyle
                    if (selectedCoordinate != null) {
                        val pick: (LatLng) -> Boolean = { point ->
                            selectedCoordinate?.invoke(point)
                            true
                        }
                        map.addOnMapClickListener { pick(it) }
                        map.addOnMapLongClickListener { pick(it) }
                        pickerMap = map
                        return@setStyle
                    }
                    val positions = visits.groupBy { LatLng(requireNotNull(it.latitude), requireNotNull(it.longitude)) }
                    val markers = positions.entries.associate { (location, matches) ->
                        val marker = map.addMarker(MarkerOptions().position(location).title("${matches.size}件"))
                        marker.id to matches
                    }
                    map.setOnMarkerClickListener { marker ->
                        val matches = markers[marker.id]
                        if (matches != null) selectedGroup?.invoke(matches)
                        matches != null
                    }
                    val positionsList = positions.keys.toList()
                    val camera = if (positionsList.size < 2) {
                        CameraUpdateFactory.newLatLngZoom(positionsList.firstOrNull() ?: tokyo, 13.0)
                    } else {
                        CameraUpdateFactory.newLatLngBounds(LatLngBounds.Builder().includes(positionsList).build(), 44)
                    }
                    map.moveCamera(camera)
                }
            }
            onDispose {
                active = false
                lifecycle.removeObserver(observer)
                if (resumed) mapView.onPause()
                if (started) mapView.onStop()
                mapView.onDestroy()
            }
        }
        key(mapView) { AndroidView({ mapView }, Modifier.fillMaxWidth().height(300.dp)) }
        TextButton(onClick = { runCatching { uri.openUri(mapProvider.attributionUrl) } }) { Text(mapProvider.attribution) }
        if (!ready) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
internal fun OpenCoordinate(visit: Encounter) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    val latitude = visit.latitude ?: return
    val coordinates = "$latitude,${visit.longitude}"
    TextButton(onClick = {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:$coordinates?q=$coordinates"))
        if (runCatching { context.startActivity(intent) }.isFailure) {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("座標", coordinates))
            copied = true
        }
    }) { Text(if (copied) "座標をコピーしました" else "外部地図で開く") }
}
