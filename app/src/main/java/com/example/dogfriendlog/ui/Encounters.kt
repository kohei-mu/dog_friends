package com.example.dogfriendlog.ui

import android.Manifest
import android.content.pm.PackageManager
import android.location.Location
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.navigation.NavHostController
import com.example.dogfriendlog.DogViewModel
import com.example.dogfriendlog.data.*
import kotlinx.coroutines.launch
import org.maplibre.android.geometry.LatLng
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

@Composable
internal fun Timeline(data: Snapshot, nav: NavHostController, vm: DogViewModel, mapOnly: Boolean = false, mapsAllowed: Boolean = false) {
    val dogs = remember(data.records.dogs) { data.records.dogs.associateBy { it.id } }
    val photos = remember(data.records.photos) { data.records.photos.groupBy { it.dogId }.mapValues { sortedPhotos(it.value).first() } }
    var selected by rememberSaveable { mutableStateOf("") }
    var period by rememberSaveable { mutableStateOf("all") }
    var from by rememberSaveable { mutableStateOf("") }
    var to by rememberSaveable { mutableStateOf("") }
    val rangeStart = runCatching { LocalDate.parse(from) }.getOrNull()
    val rangeEnd = runCatching { LocalDate.parse(to) }.getOrNull()
    val monthStart = LocalDate.now().withDayOfMonth(1)
    val visits = remember(data.records.encounters, selected, period, rangeStart, rangeEnd, monthStart, mapOnly) {
        data.records.encounters.filter { encounter ->
            val day = localTime(encounter.encounteredAt).toLocalDate()
            (!mapOnly || encounter.latitude != null) && (selected == "" || encounter.dogId == selected) &&
                when (period) {
                    "month" -> day >= monthStart && day < monthStart.plusMonths(1)
                    "custom" -> (rangeStart == null || day >= rangeStart) && (rangeEnd == null || day <= rangeEnd)
                    else -> true
                }
        }.sortedWith(compareByDescending<Encounter> { it.encounteredAt }.thenBy { it.id })
    }
    Scaffold(floatingActionButton = {
        if (dogs.keys.any(data::editable)) ExtendedFloatingActionButton(onClick = {
            val id = selected.takeIf { it.isNotEmpty() && data.editable(it) } ?: "choose"
            nav.navigate("visit/new/$id")
        }, text = { Text("出会いを記録") }, icon = { Text("＋") })
    }) { insets ->
        LazyColumn(Modifier.padding(insets), contentPadding = PaddingValues(start = spacing, end = spacing, top = spacing, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(spacing)) {
            item {
                ScreenTitle(if (mapOnly) "犬友マップ" else "出会い")
                Choice(mapOf("" to "すべて") + dogs.mapValues { it.value.displayName }, selected, "犬友") { selected = it }
                Choice(mapOf("all" to "全期間", "month" to "今月", "custom" to "指定期間"), period, "期間") { period = it }
                if (period == "custom") {
                    Input("開始日（yyyy-MM-dd）", from, { from = it })
                    Input("終了日（yyyy-MM-dd）", to, { to = it })
                    if ((from.isNotBlank() && rangeStart == null) || (to.isNotBlank() && rangeEnd == null) ||
                        (rangeStart != null && rangeEnd != null && rangeStart > rangeEnd)) Text("期間を確認してください")
                }
            }
            if (mapOnly) item { MapPanel(visits, mapsAllowed, dogs.mapValues { it.value.displayName }, nav) }
            if (visits.isEmpty()) item { Text(if (mapOnly) "座標付きの出会いを記録すると、ここに表示されます。" else "条件に一致する出会いがありません。") }
            visits.groupBy { localTime(it.encounteredAt).toLocalDate() }.forEach { (day, entries) ->
                item(key = day.toString()) { Text(day.toString(), style = MaterialTheme.typography.titleMedium) }
                items(entries, key = { it.id }) { visit ->
                    ElevatedCard {
                        Column(Modifier.fillMaxWidth().padding(spacing)) {
                            Row {
                                Thumbnail(photos[visit.dogId], vm, Modifier.size(48.dp))
                                TextButton(onClick = { nav.navigate("dog/${visit.dogId}") }) { Text(dogs[visit.dogId]?.displayName.orEmpty()) }
                            }
                            VisitRow(visit) { nav.navigate("visit/${visit.id}/${visit.dogId}") }
                            if (mapOnly) OpenCoordinate(visit)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun VisitRow(visit: Encounter, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = spacing)) {
        Text(dateTime(visit.encounteredAt), style = MaterialTheme.typography.titleMedium)
        visit.placeName?.let { Text(it) }
        if (visit.latitude != null) Text("${visit.latitude}, ${visit.longitude}")
        visit.memo?.let { Text(it, maxLines = 2) }
    }
}

@Composable
internal fun EncounterEditor(
    existing: Encounter?, dogId: String, data: Snapshot, nav: NavHostController, vm: DogViewModel, busy: Boolean,
    mapsAllowed: Boolean,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val id = rememberSaveable { existing?.id ?: newId() }
    val initialTime = rememberSaveable { existing?.encounteredAt ?: System.currentTimeMillis() }
    val initialDate = dateTime(initialTime)
    val dogs = data.records.dogs
    var selected by rememberSaveable { mutableStateOf(existing?.dogId ?: dogId.takeUnless { it == "choose" }.orEmpty()) }
    var datetime by rememberSaveable { mutableStateOf(initialDate) }
    var place by rememberSaveable { mutableStateOf(existing?.placeName.orEmpty()) }
    var memo by rememberSaveable { mutableStateOf(existing?.memo.orEmpty()) }
    var lat by rememberSaveable { mutableStateOf(existing?.latitude?.toString().orEmpty()) }
    var lon by rememberSaveable { mutableStateOf(existing?.longitude?.toString().orEmpty()) }
    var accuracy by rememberSaveable { mutableStateOf(existing?.locationAccuracyMeters) }
    var picker by rememberSaveable { mutableStateOf(false) }
    var pickerCenter by rememberSaveable { mutableStateOf<LatLng?>(null) }
    var recenterRequest by rememberSaveable { mutableIntStateOf(0) }
    var autoCenterPending by rememberSaveable { mutableStateOf(false) }
    val latitude = lat.toDoubleOrNull()?.takeIf { it in -90.0..90.0 }
    val longitude = lon.toDoubleOrNull()?.takeIf { it in -180.0..180.0 }
    val coordinate = if (latitude != null && longitude != null) LatLng(latitude, longitude) else null
    val mapAvailable = mapsAllowed && mapProvider.ready
    var locating by remember { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf("") }
    var dialog by rememberSaveable { mutableStateOf("") }
    val dirty = datetime != initialDate || place != existing?.placeName.orEmpty() || memo != existing?.memo.orEmpty() ||
        lat != existing?.latitude?.toString().orEmpty() || lon != existing?.longitude?.toString().orEmpty() ||
        selected != (existing?.dogId ?: dogId.takeUnless { it == "choose" }.orEmpty())
    val editable = !busy && data.editable(selected)
    fun back() { if (!busy) { if (dirty) dialog = "back" else nav.popBackStack() } }
    BackHandler(dirty || busy) { back() }
    fun hasLocationPermission(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    suspend fun locationOnce(fine: Boolean): Location? =
        try { oneLocation(context, fine) } catch (_: SecurityException) { null }

    LaunchedEffect(picker, mapAvailable, autoCenterPending) {
        if (picker && mapAvailable && autoCenterPending) {
            val fine = hasLocationPermission(Manifest.permission.ACCESS_FINE_LOCATION)
            if (fine || hasLocationPermission(Manifest.permission.ACCESS_COARSE_LOCATION)) {
                val location = locationOnce(fine)
                if (location != null && lat.isBlank() && lon.isBlank()) {
                    pickerCenter = LatLng(location.latitude, location.longitude)
                }
            }
            autoCenterPending = false
        }
    }
    fun locate(fine: Boolean) {
        locating = true
        message = ""
        scope.launch {
            val location = locationOnce(fine)
            locating = false
            if (location == null) message = "現在地を取得できませんでした。場所名や座標を入力できます。"
            else {
                lat = location.latitude.toString()
                lon = location.longitude.toString()
                accuracy = location.accuracy.takeIf { location.hasAccuracy() }
                pickerCenter = LatLng(location.latitude, location.longitude)
                recenterRequest++
                if (mapAvailable) picker = true
                message = "取得した位置を確認してから保存してください。"
            }
        }
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (grants.values.any { it }) locate(grants[Manifest.permission.ACCESS_FINE_LOCATION] == true)
        else message = "位置情報の権限がありません。場所名や座標を入力できます。"
    }
    if (dialog == "back") Confirm("編集を破棄しますか？", "保存していない内容は失われます。", "破棄する", { dialog = "" }) { nav.popBackStack() }
    if (dialog == "delete" && existing != null) Confirm("出会いを削除", "この記録を削除します。", "削除する", { dialog = "" }) {
        dialog = ""
        vm.perform { vm.repository.deleteEncounter(existing.id); nav.popBackStack() }
    }
    LazyColumn(contentPadding = PaddingValues(spacing), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            ScreenTitle(if (existing == null) "出会いを記録" else "出会いの編集", ::back)
            if (dogId == "choose") Choice(mapOf("" to "未選択") + dogs.filter { data.editable(it.id) }.associate { it.id to it.displayName },
                selected, "犬友") { selected = it }
            else Text(dogs.find { it.id == selected }?.displayName.orEmpty())
            if (!data.editable(selected)) Text("同期保留中のため編集できません")
            Input("日時（yyyy/MM/dd HH:mm）", datetime, { datetime = it })
            Input("場所", place, { place = it })
            Input("緯度", lat, { lat = it; accuracy = null })
            Input("経度", lon, { lon = it; accuracy = null })
            if (mapAvailable) {
                TextButton(onClick = {
                    picker = !picker
                    autoCenterPending = picker && existing == null && lat.isBlank() && lon.isBlank() && !locating
                    if (picker) pickerCenter = coordinate
                }, enabled = editable) { Text(if (picker) "地図を閉じる" else "地図で選ぶ") }
            }
            TextButton(enabled = editable && !locating, onClick = {
                autoCenterPending = false
                val fine = hasLocationPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                val coarse = hasLocationPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                if (fine || coarse) locate(fine) else permissions.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
            }) { Text(if (locating) "現在地を取得中…" else "現在地を取得") }
            if (mapAvailable && picker) {
                CoordinatePicker(pickerCenter, recenterRequest, coordinate) { point ->
                    lat = point.latitude.toString()
                    lon = point.longitude.toString()
                    accuracy = null
                }
            }
            if (lat.isNotEmpty() || lon.isNotEmpty()) TextButton(onClick = { lat = ""; lon = ""; accuracy = null }) { Text("座標を解除") }
            Input("出会いのメモ", memo, { memo = it }, true)
            if (message.isNotEmpty()) Text(message)
            Action("保存", editable && selected.isNotEmpty() && !locating) {
                val draft = runCatching {
                    val time = if (datetime == initialDate) initialTime else parseVisitDate(datetime)
                    Encounter(id, selected, time, place.clean(), lat.clean()?.toDouble(), lon.clean()?.toDouble(), accuracy, memo.clean())
                        .also { it.validate(System.currentTimeMillis()) }
                }.getOrNull()
                if (draft == null) message = "日時、座標の組、文字数を確認してください。未来の日時は保存できません。"
                else vm.perform { vm.repository.saveEncounter(draft); nav.popBackStack() }
            }
            if (existing != null) TextButton(enabled = editable, onClick = { dialog = "delete" }) { Text("出会いを削除") }
        }
    }
}


internal fun parseVisitDate(value: String): Long {
    val parsed = LocalDateTime.parse(value, dateTimeFormat)
    require(parsed.format(dateTimeFormat) == value)
    val zone = ZoneId.systemDefault()
    require(zone.rules.getValidOffsets(parsed).isNotEmpty())
    return parsed.atZone(zone).toInstant().toEpochMilli()
}
