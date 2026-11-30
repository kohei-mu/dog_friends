package com.example.dogfriendlog.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.*
import com.example.dogfriendlog.DogViewModel
import com.example.dogfriendlog.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal val spacing = 12.dp
internal val dateTimeFormat = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm")
internal fun localTime(time: Long) = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
internal fun dateTime(time: Long) = localTime(time).format(dateTimeFormat)
internal val sexLabels = linkedMapOf("UNKNOWN" to "不明", "MALE" to "男の子", "FEMALE" to "女の子")
internal val compatibilityLabels = linkedMapOf("UNKNOWN" to "未設定", "GOOD" to "良い", "NEUTRAL" to "ふつう", "CAUTION" to "注意")

@Composable
internal fun DogApp(vm: DogViewModel = viewModel(), notificationTap: kotlinx.coroutines.flow.MutableStateFlow<Boolean>? = null) {
    val settings by vm.settings.values.collectAsStateWithLifecycle(AppSettings())
    val tapped = notificationTap?.collectAsStateWithLifecycle()?.value ?: false
    val dark = when (settings.theme) {
        ThemeMode.SYSTEM -> androidx.compose.foundation.isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val light = lightColorScheme(primary = Color(0xFF42634E), secondary = Color(0xFF795B43),
        background = Color(0xFFFAF7F0), surface = Color(0xFFFFFBF4), onSurface = Color(0xFF242B25))
    val night = darkColorScheme(primary = Color(0xFFACD0B3), secondary = Color(0xFFE5BE9F),
        background = Color(0xFF171D18), surface = Color(0xFF1D251E))
    MaterialTheme(colorScheme = if (dark) night else light) {
        val nav = rememberNavController()
        val entry by nav.currentBackStackEntryAsState()
        val snapshot by vm.state.collectAsStateWithLifecycle()
        val busy by vm.busy.collectAsStateWithLifecycle()
        val error by vm.error.collectAsStateWithLifecycle()
        val snack = remember { SnackbarHostState() }
        val tabs = linkedMapOf("dogs" to "犬友", "map" to "マップ", "timeline" to "出会い", "settings" to "設定")
        val route = entry?.destination?.route
        if (error != null) Confirm("操作エラー", error.orEmpty(), "閉じる", { vm.error.value = null }) { vm.error.value = null }
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(snack) },
            bottomBar = {
                if (route in tabs.keys) NavigationBar {
                    tabs.forEach { (id, title) ->
                        NavigationBarItem(selected = route == id, onClick = {
                            nav.navigate(id) {
                                popUpTo("dogs") { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        }, icon = { Text(title.take(1), style = MaterialTheme.typography.titleMedium) }, label = { Text(title) })
                    }
                }
            }
        ) { padding ->
            val data = snapshot
            if (data == null) Box(Modifier.padding(padding).padding(spacing)) { Text(if (error == null) "読み込み中…" else "読み込みに失敗しました") }
            else {
                LaunchedEffect(tapped) {
                    if (tapped) {
                        nav.navigate("birthdays") { launchSingleTop = true }
                        notificationTap?.value = false
                    }
                }
                // Destinations read the current snapshot even when Navigation reuses the graph.
                val currentData by rememberUpdatedState(data)
                NavHost(nav, "dogs", Modifier.padding(padding)) {
                    composable("dogs") { Dogs(currentData, nav, busy, vm, snack) }
                    composable("edit/{id}") { back ->
                        val id = back.arguments?.getString("id")
                        val existing = currentData.records.dogs.find { it.id == id }
                        if (id == "new" || (existing != null && currentData.editable(existing.id))) DogEditor(existing, nav, vm, busy)
                        else Text("編集できない犬友です")
                    }
                    composable("dog/{id}") { back ->
                        val id = back.arguments?.getString("id")
                        val dog = currentData.records.dogs.find { it.id == id }
                        if (dog == null) Text("犬友が見つかりません") else DogDetail(dog, currentData, nav, vm, busy, snack)
                    }
                    composable("timeline") { Timeline(currentData, nav, vm) }
                    composable("map") { Timeline(currentData, nav, vm, mapOnly = true, mapsAllowed = settings.maps) }
                    composable("stats") { StatsScreen(currentData.records, nav, birthdaysOnly = false) }
                    composable("birthdays") { StatsScreen(currentData.records, nav, birthdaysOnly = true) }
                    composable("about") { AboutScreen(nav) }
                    composable("visit/{id}/{dogId}") { back ->
                        val id = back.arguments?.getString("id")
                        val dogId = back.arguments?.getString("dogId").orEmpty()
                        val visit = currentData.records.encounters.find { it.id == id }
                        if (id == "new" || visit != null) EncounterEditor(visit, dogId, currentData, nav, vm, busy, settings.maps)
                        else Text("出会いが見つかりません")
                    }
                    composable("settings") { Settings(currentData, nav, vm, busy, settings) }
                    composable("pending") { Pending(currentData, nav, vm, busy) }
                    composable("import") { ImportScreen(currentData, nav, vm, busy) }
                    composable("import-result") { ImportSummary(nav, vm) }
                }
            }
        }
    }
}

@Composable
internal fun ScreenTitle(title: String, back: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
        if (back != null) TextButton(onClick = back) { Text("戻る") }
    }
}

@Composable
internal fun Action(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled) { Text(label) }
}

@Composable
internal fun Input(label: String, value: String, change: (String) -> Unit, multiline: Boolean = false) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = !multiline)
}

@Composable
internal fun <T> Choice(options: Map<T, String>, selected: T, label: String, set: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text("$label · ${options[selected].orEmpty()}") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (key, text) -> DropdownMenuItem(text = { Text(text) }, onClick = { set(key); open = false }) }
        }
    }
}

@Composable
internal fun Confirm(title: String, message: String, action: String, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = { Text(message) },
        confirmButton = { TextButton(onClick = confirm) { Text(action) } },
        dismissButton = { TextButton(onClick = dismiss) { Text("キャンセル") } })
}

@Composable
private fun Dogs(data: Snapshot, nav: NavHostController, busy: Boolean, vm: DogViewModel, snack: SnackbarHostState) {
    val records = data.records
    var query by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(Sort.RECENT) }
    var breeds by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var sexes by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var compatibility by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var nameless by rememberSaveable { mutableStateOf(false) }
    var expand by rememberSaveable { mutableStateOf(false) }
    val filters = Filters(breeds.toSet(), sexes.toSet(), compatibility.toSet(), nameless)
    val dogs by produceState(emptyList(), records.dogs, records.encounters, query, filters, sort) {
        value = withContext(Dispatchers.Default) { findDogs(records.dogs, records.encounters, query, filters, sort) }
    }
    val history = remember(records.encounters) { records.encounters.groupBy { it.dogId } }
    val photos = remember(records.photos) { records.photos.groupBy { it.dogId }.mapValues { sortedPhotos(it.value).first() } }
    Scaffold(containerColor = MaterialTheme.colorScheme.background, floatingActionButton = {
        if (!busy) ExtendedFloatingActionButton(onClick = { nav.navigate("edit/new") }, icon = { Text("＋") }, text = { Text("登録") })
    }) { insets ->
        LazyColumn(Modifier.padding(insets), contentPadding = PaddingValues(start = spacing, end = spacing, top = spacing, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(spacing)) {
            item {
                ScreenTitle("犬とも手帳")
                val month = LocalDate.now().withDayOfMonth(1)
                ElevatedCard(onClick = { nav.navigate("stats") }, modifier = Modifier.fillMaxWidth()) {
                    Text("犬友 ${records.dogs.size}匹   今月の新規 ${records.dogs.count {
                        val date = localTime(it.createdAt).toLocalDate()
                        date >= month && date < month.plusMonths(1)
                    }}匹", Modifier.padding(spacing), style = MaterialTheme.typography.titleMedium)
                }
                Input("名前・特徴・場所で検索", query, { query = it })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { expand = !expand }) { Text("絞り込み") }
                    Choice(mapOf(Sort.RECENT to "最近会った順", Sort.NEW to "登録が新しい順",
                        Sort.NAME to "名前順", Sort.COUNT to "遭遇回数順"), sort, "並び順") { sort = it }
                }
                if (expand) {
                    FilterOptions("犬種", records.dogs.mapNotNull { it.breed }.distinct().sorted().associateWith { it }, breeds) { breeds = it }
                    FilterOptions("性別", sexLabels, sexes) { sexes = it }
                    FilterOptions("相性", compatibilityLabels, compatibility) { compatibility = it }
                    FilterChip(selected = nameless, onClick = { nameless = !nameless }, label = { Text("名前不明") })
                }
            }
            if (records.dogs.isEmpty()) item {
                Text("散歩で出会った犬を登録しよう")
                Action("犬友を登録", !busy) { nav.navigate("edit/new") }
            }
            else if (dogs.isEmpty()) item {
                Text("条件に一致する犬友がいません")
                TextButton(onClick = { query = ""; breeds = arrayListOf(); sexes = arrayListOf(); compatibility = arrayListOf(); nameless = false }) {
                    Text("検索と絞り込みを解除")
                }
            }
            items(dogs, key = { it.id }) { dog ->
                val visits = history[dog.id].orEmpty()
                ElevatedCard {
                    Column(Modifier.fillMaxWidth().clickable { nav.navigate("dog/${dog.id}") }.padding(spacing)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Thumbnail(photos[dog.id], vm, Modifier.size(58.dp))
                            Text(dog.displayName, style = MaterialTheme.typography.titleLarge)
                        }
                        Text(listOfNotNull(dog.breed, sexLabels[dog.sex].takeUnless { dog.sex == "UNKNOWN" }, dog.age(LocalDate.now()), dog.ownerName).joinToString(" · "))
                        Text(visits.maxOfOrNull { it.encounteredAt }?.let { "最後 ${dateTime(it)}・${visits.size}回" } ?: "遭遇未記録")
                        if (!data.editable(dog.id)) Text("同期保留中")
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = spacing), horizontalArrangement = Arrangement.End) {
                        TextButton(enabled = !busy && data.editable(dog.id), onClick = { recordVisit(vm, dog, snack) }) { Text("会った") }
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterOptions(label: String, options: Map<String, String>, selected: ArrayList<String>, set: (ArrayList<String>) -> Unit) {
    if (options.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text("$label ${selected.size}件選択") }
        DropdownMenu(open, { open = false }) {
            options.forEach { (value, text) ->
                DropdownMenuItem(text = { Text(if (value in selected) "✓ $text" else text) }, onClick = {
                    set(ArrayList(if (value in selected) selected - value else selected + value))
                })
            }
        }
    }
}

private fun recordVisit(vm: DogViewModel, dog: Dog, snack: SnackbarHostState) {
    vm.perform {
        val encounterId = vm.repository.encounter(dog.id)
        vm.notice(snack, encounterId, dog.displayName)
    }
}

@Composable
private fun DogDetail(dog: Dog, data: Snapshot, nav: NavHostController, vm: DogViewModel, busy: Boolean, snack: SnackbarHostState) {
    val visits = data.records.encounters.filter { it.dogId == dog.id }.sortedByDescending { it.encounteredAt }
    var delete by rememberSaveable { mutableStateOf(false) }
    val editable = data.editable(dog.id) && !busy
    if (delete) Confirm("犬友を削除", "この犬友と、その遭遇履歴・写真を削除します。", "削除する", { delete = false }) {
        delete = false
        vm.perform { vm.repository.deleteDog(dog.id); nav.popBackStack() }
    }
    LazyColumn(contentPadding = PaddingValues(spacing), verticalArrangement = Arrangement.spacedBy(spacing)) {
        item {
            ScreenTitle(dog.displayName) { nav.popBackStack() }
            if (!data.editable(dog.id)) TextButton(onClick = { nav.navigate("pending") }) { Text("同期保留中 · 競合を確認") }
            listOfNotNull(dog.alias, dog.breed, dog.coatColor, dog.age(LocalDate.now()), sexLabels[dog.sex],
                dog.ownerName, dog.ownerFeatures, dog.usualPlace, dog.usualTime,
                dog.personalityTags.joinToString("、").ifEmpty { null }, compatibilityLabels[dog.compatibility], dog.memo)
                .forEach { Text(it) }
            if (visits.isEmpty()) Text("遭遇未記録")
            else Text("初回 ${dateTime(visits.last().encounteredAt)}\n最後 ${dateTime(visits.first().encounteredAt)} · ${visits.size}回")
            Action("今日会った", editable) { recordVisit(vm, dog, snack) }
            TextButton(onClick = { nav.navigate("visit/new/${dog.id}") }, enabled = editable) { Text("詳しく記録") }
            TextButton(onClick = { nav.navigate("edit/${dog.id}") }, enabled = editable) { Text("プロフィールを編集") }
            Gallery(sortedPhotos(data.records.photos.filter { it.dogId == dog.id }), dog.id, editable, vm)
        }
        items(visits, key = { it.id }) { visit -> VisitRow(visit) { nav.navigate("visit/${visit.id}/${dog.id}") } }
        item { TextButton(onClick = { delete = true }, enabled = editable) { Text("犬友を削除") } }
    }
}

@Composable
private fun DogEditor(existing: Dog?, nav: NavHostController, vm: DogViewModel, busy: Boolean) {
    val id = rememberSaveable { existing?.id ?: newId() }
    val original = existing ?: Dog(id)
    val originalText = profileText(original)
    var fields by rememberSaveable { mutableStateOf(ArrayList(originalText)) }
    var sex by rememberSaveable { mutableStateOf(original.sex) }
    var compatibility by rememberSaveable { mutableStateOf(original.compatibility) }
    var include by rememberSaveable { mutableStateOf(true) }
    var place by rememberSaveable { mutableStateOf("") }
    var note by rememberSaveable { mutableStateOf("") }
    var detailed by rememberSaveable { mutableStateOf(existing != null) }
    var images by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
        if (uris.isNotEmpty()) images = ArrayList(uris.map { it.toString() })
    }
    var initialDate by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf(false) }
    var invalid by rememberSaveable { mutableStateOf(false) }
    val dirty = fields != originalText || sex != original.sex || compatibility != original.compatibility || !include || place.isNotEmpty() || note.isNotEmpty() || images.isNotEmpty() || initialDate.isNotEmpty()
    fun back() { if (!busy) { if (dirty) confirm = true else nav.popBackStack() } }
    BackHandler(dirty || busy) { back() }
    if (confirm) Confirm("編集を破棄しますか？", "保存していない内容は失われます。", "破棄する", { confirm = false }) { nav.popBackStack() }
    val labels = listOf("名前", "仮称・特徴", "犬種", "毛色", "誕生年", "誕生月", "誕生日の日", "推定月齢",
        "性格タグ（読点区切り）", "飼い主名", "飼い主の特徴", "よく会う場所", "よく会う時間帯", "メモ")
    LazyColumn(contentPadding = PaddingValues(spacing), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { ScreenTitle(if (existing == null) "犬友を登録" else "プロフィールを編集", ::back) }
        items(listOf(0, 1, 2, 3)) { index ->
            Input(labels[index], fields[index], { value -> fields = ArrayList(fields).apply { set(index, value) }; invalid = false })
        }
        item {
            Choice(sexLabels, sex, "性別") { sex = it }
            if (existing == null) {
                TextButton(onClick = { photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                    Text(if (images.isEmpty()) "写真を選ぶ" else "写真を選び直す（${images.size}枚）")
                }
                if (images.isNotEmpty()) TextButton(onClick = { images = arrayListOf() }) { Text("写真の選択を解除") }
                Text("共有時は飼い主の顔・自宅などの写り込みにご注意ください。", style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { detailed = !detailed }) { Text(if (detailed) "詳細項目を閉じる" else "詳細項目を入力") }
        }
        if (detailed) {
            items((4..13).toList()) { index ->
                Input(labels[index], fields[index], { value -> fields = ArrayList(fields).apply { set(index, value) }; invalid = false }, index == 13)
            }
            item { Choice(compatibilityLabels, compatibility, "相性") { compatibility = it } }
        }
        item {
            if (existing == null) {
                Row { Checkbox(include, { include = it }); Text("今回の出会いも記録する", Modifier.padding(top = spacing)) }
                if (include) {
                    Input("日時（空欄は現在、yyyy/MM/dd HH:mm）", initialDate, { initialDate = it })
                    Input("場所", place, { place = it })
                    Input("出会いのメモ", note, { note = it }, true)
                }
            }
            if (invalid) Text("入力内容を確認してください。日付・文字数などに誤りがあります。", color = MaterialTheme.colorScheme.error)
            Action("保存", !busy) {
                val draft = runCatching { profileDraft(original, fields, sex, compatibility).also { it.validate(LocalDate.now()) } }.getOrNull()
                val initial = runCatching {
                    if (existing != null || !include) null else {
                        val now = System.currentTimeMillis()
                        val time = if (initialDate.isBlank()) now else parseVisitDate(initialDate)
                        Encounter(newId(), id, time, place.clean(), memo = note.clean()).also { it.validate(now) }
                    }
                }
                if (draft == null || initial.isFailure) invalid = true else vm.perform {
                    vm.repository.saveDog(draft, initial.getOrThrow(), images.map(android.net.Uri::parse))
                    if (existing == null) nav.navigate("dog/$id") { popUpTo("dogs") } else nav.popBackStack()
                }
            }
        }
    }
}

private fun profileText(dog: Dog) = listOf(dog.name, dog.alias, dog.breed, dog.coatColor, dog.birthYear?.toString(),
    dog.birthMonth?.toString(), dog.birthDay?.toString(), dog.estimatedAgeMonths?.toString(), dog.personalityTags.joinToString("、"),
    dog.ownerName, dog.ownerFeatures, dog.usualPlace, dog.usualTime, dog.memo).map { it.orEmpty() }

private fun profileDraft(dog: Dog, fields: List<String>, sex: String, compatibility: String): Dog {
    val values = fields.map { it.clean() }
    val age = values[7]?.toInt()
    return dog.copy(name = values[0], alias = values[1], breed = values[2], coatColor = values[3],
        birthYear = values[4]?.toInt(), birthMonth = values[5]?.toInt(), birthDay = values[6]?.toInt(),
        estimatedAgeMonths = age, ageRecordedOn = if (age == null) null else if (age == dog.estimatedAgeMonths) dog.ageRecordedOn else LocalDate.now().toString(),
        personalityTags = values[8].orEmpty().split('、', ',').mapNotNull { it.clean() }.distinct(), sex = sex,
        compatibility = compatibility, ownerName = values[9], ownerFeatures = values[10], usualPlace = values[11],
        usualTime = values[12], memo = values[13])
}
