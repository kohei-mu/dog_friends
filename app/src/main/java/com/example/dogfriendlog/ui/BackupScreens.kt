package com.example.dogfriendlog.ui

import android.content.ClipData
import android.content.Intent
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.example.dogfriendlog.BuildConfig
import com.example.dogfriendlog.DogViewModel
import com.example.dogfriendlog.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val kindLabels = mapOf(Kind.DOG to "犬友", Kind.ENCOUNTER to "遭遇", Kind.PHOTO to "写真")
private val groupLabels = mapOf("name" to "名前", "alias" to "仮称・特徴", "breed" to "犬種", "sex" to "性別",
    "coatColor" to "毛色", "age" to "誕生日・年齢", "personalityTags" to "性格タグ", "compatibility" to "相性",
    "ownerName" to "飼い主名", "ownerFeatures" to "飼い主の特徴", "usualPlace" to "よく会う場所", "usualTime" to "時間帯", "memo" to "メモ")
private val pickLabels = mapOf(Pick.LOCAL to "自分", Pick.INCOMING to "相手", Pick.BOTH to "両方",
    Pick.KEEP to "残す", Pick.DELETE to "削除する", Pick.CUSTOM to "自分で入力")

private fun conflictLabel(c: Conflict) = groupLabels[c.field]
    ?: if (c.field == "delete") "${kindLabels[c.key.kind]}の削除と編集" else "${kindLabels[c.key.kind]}の編集"

@Composable
internal fun Settings(data: Snapshot, nav: NavHostController, vm: DogViewModel, busy: Boolean, options: AppSettings) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    var danger by rememberSaveable { mutableStateOf("") }
    var mode by rememberSaveable { mutableStateOf(ImportMode.MERGE) }
    var notice by rememberSaveable { mutableStateOf("") }
    val requestNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) vm.perform { vm.settings.notifications(true); scheduleBirthdays(context, true) }
        else notice = "通知は許可されませんでした。誕生日一覧は引き続き使えます。"
    }
    val preparing by vm.preparingImport.collectAsStateWithLifecycle()
    val available = !busy && data.pending.isEmpty()
    val saveFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) vm.perform {
            try {
                vm.backup.export { requireNotNull(resolver.openOutputStream(uri, "wt")) }
                notice = "バックアップを保存しました。"
            } catch (e: Exception) {
                withContext(Dispatchers.IO) { runCatching { DocumentsContract.deleteDocument(resolver, uri) } }
                throw e
            }
        }
    }
    val inputFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.perform("ZIPを読み込めませんでした。形式、データの整合性、空き容量を確認してください。") {
            vm.preparingImport.value = true
            try {
                vm.preview.value = vm.backup.prepare({ requireNotNull(resolver.openInputStream(uri)) }, mode)
                nav.navigate("import")
            } finally { vm.preparingImport.value = false }
        }
    }
    val shareWarning = "すべての犬友・写真・飼い主情報・位置・メモ・削除履歴を暗号化されていないZIPに含めます。必要な同意を得て信頼できる相手だけに渡してください。送信済みのコピーは遠隔で消せません。"
    when (danger) {
        "save", "share" -> Confirm("バックアップを作成", shareWarning, "続ける", { danger = "" }) {
            val share = danger == "share"
            danger = ""
            if (!share) saveFile.launch(backupName())
            else vm.perform {
                val zip = vm.backup.share()
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.backup", zip, backupName())
                val intent = Intent(Intent.ACTION_SEND).setType("application/zip")
                    .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                intent.clipData = ClipData.newRawUri("犬とも手帳", uri)
                context.startActivity(Intent.createChooser(intent, "バックアップを共有"))
            }
        }
        "replace" -> Confirm("全件置き換え復元", "現在の犬友・写真・履歴と削除履歴が置き換わります。以前の削除履歴が消えると古いZIPから記録が戻ることがあります。先に現在のバックアップを保存してください。",
            "復元用ZIPを選ぶ", { danger = "" }) {
            danger = ""; mode = ImportMode.REPLACE; inputFile.launch(arrayOf("application/zip", "application/octet-stream"))
        }
        "maps" -> Confirm("外部地図通信をオンにする", "地図表示時に ${mapProvider.host.orEmpty()} へタイル座標やIPアドレスが伝わり、閲覧地域が推定されることがあります。犬友の名前・写真・メモは送信しません。",
            "オンにする", { danger = "" }) {
            danger = ""
            vm.perform { vm.settings.maps(true) }
        }
        "erase" -> Confirm("端末内の全データを削除", "犬友・遭遇・写真・同期履歴・保留中の候補をまとめて削除します。外部に保存したZIPや他端末のコピーは残ります。古いZIPを取り込むと記録が戻ることがあります。",
            "すべて削除する", { danger = "" }) {
            danger = ""
            vm.perform {
                vm.settings.notifications(false)
                scheduleBirthdays(context, false)
                vm.backup.erase()
                notice = "端末内のデータを削除しました。"
            }
        }
    }
    LazyColumn(contentPadding = PaddingValues(spacing), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            ScreenTitle("設定")
            Text("バックアップと端末間同期", style = MaterialTheme.typography.titleLarge)
            Text("共有したバックアップを別の端末で統合し、統合済みZIPを返送すると双方の記録が揃います。")
            if (data.pending.isNotEmpty()) Text("書き出しや追加取り込みの前に、保留中の競合を解決してください。")
            Action("未解決の競合（${data.pending.size}件）", !busy) { nav.navigate("pending") }
            Action("バックアップを書き出す", available) { danger = "save" }
            Action("バックアップを共有", available) { danger = "share" }
            Action("既存データと統合（推奨）", available) {
                mode = ImportMode.MERGE; inputFile.launch(arrayOf("application/zip", "application/octet-stream"))
            }
            TextButton(onClick = { danger = "replace" }, enabled = available) { Text("全件置き換え復元") }
            TextButton(onClick = { danger = "erase" }, enabled = !busy) { Text("全データ削除") }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (preparing) TextButton(onClick = vm::cancelPreparation) { Text("読み込みをキャンセル") }
            if (notice.isNotEmpty()) Text(notice)
            HorizontalDivider(Modifier.padding(vertical = spacing))
            Text("表示と通知", style = MaterialTheme.typography.titleLarge)
            Choice(mapOf(ThemeMode.SYSTEM to "システム", ThemeMode.LIGHT to "ライト", ThemeMode.DARK to "ダーク"),
                options.theme, "テーマ") { value -> vm.perform { vm.settings.theme(value) } }
            ToggleRow("外部地図通信", options.maps, !busy && mapProvider.ready) { checked ->
                if (checked) danger = "maps" else vm.perform { vm.settings.maps(false) }
            }
            if (!mapProvider.ready) Text("地図配信は未設定です。座標付き履歴は一覧で確認できます。")
            ToggleRow("誕生日通知", options.notifications, !busy) { enabled ->
                if (enabled && android.os.Build.VERSION.SDK_INT >= 33 && !notificationPermission(context))
                    requestNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                else vm.perform { vm.settings.notifications(enabled); scheduleBirthdays(context, enabled) }
            }
            ToggleRow("通知で犬の名前を表示", options.showNames, !busy && options.notifications) { value ->
                vm.perform { vm.settings.showNames(value) }
            }
            TextButton(onClick = { nav.navigate("stats") }) { Text("統計") }
            TextButton(onClick = { nav.navigate("birthdays") }) { Text("誕生日一覧") }
            TextButton(onClick = { nav.navigate("about") }) { Text("アプリ情報・プライバシー・ライセンス") }
        }
    }
}

@Composable
internal fun Pending(data: Snapshot, nav: NavHostController, vm: DogViewModel, busy: Boolean) {
    var discard by rememberSaveable { mutableStateOf("") }
    val groups by produceState(emptyList(), data) {
        value = withContext(Dispatchers.Default) {
            data.pending.map { entry ->
                val plan = GroupPlan(entry.dogId, entry.local, entry.incoming)
                val conflicts = Merger(data.sync.replicaId, entry.receivedAt).merge(plan.local, plan.incoming).conflicts
                Triple(entry, plan.name, conflicts.joinToString("、") { conflictLabel(it) })
            }
        }
    }
    if (discard.isNotEmpty()) Confirm("受信候補を破棄", "まだ反映していない変更や写真を破棄します。同じZIPを取り込むと競合が再表示されることがあります。",
        "破棄する", { discard = "" }) {
        val id = discard
        discard = ""
        vm.perform { vm.backup.discardPending(id) }
    }
    LazyColumn(contentPadding = PaddingValues(spacing), verticalArrangement = Arrangement.spacedBy(spacing)) {
        item {
            ScreenTitle("未解決の競合") { nav.popBackStack() }
            if (data.pending.isEmpty()) Text("未解決の競合はありません。")
        }
        items(groups, key = { it.first.dogId }) { (entry, name, conflicts) ->
            ElevatedCard {
                Column(Modifier.fillMaxWidth().padding(spacing)) {
                    Text(name, style = MaterialTheme.typography.titleLarge)
                    Text("${dateTime(entry.receivedAt)} · $conflicts")
                    Action("解決を再開", !busy) { vm.perform { vm.preview.value = vm.backup.pending(entry.dogId); nav.navigate("import") } }
                    TextButton(onClick = { discard = entry.dogId }, enabled = !busy) { Text("受信候補を破棄") }
                }
            }
        }
    }
}

private data class PreviewRows(
    val groups: List<Pair<GroupPlan, GroupMerge>>, val counts: Map<Kind, ChangeCounts>, val error: String? = null,
)
private data class Calculated(val choices: Map<String, Decision>, val deferred: Set<String>, val rows: PreviewRows)

@Composable
internal fun ImportScreen(data: Snapshot, nav: NavHostController, vm: DogViewModel, busy: Boolean) {
    val preview by vm.preview.collectAsStateWithLifecycle()
    val plan = preview
    if (plan == null) {
        Column(Modifier.padding(spacing)) {
            ScreenTitle("取り込み") { nav.popBackStack() }
            Text("プレビューを開けません。ファイルを選び直してください。")
        }
        return
    }
    var choice by remember(plan) { mutableStateOf<Map<String, Decision>>(emptyMap()) }
    var defer by remember(plan) { mutableStateOf<Set<String>>(emptySet()) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    val calculated by produceState<Calculated?>(null, plan, choice, defer) {
        val selections = choice
        val deferred = defer
        val previous = value?.rows
        val rows = withContext(Dispatchers.Default) {
            try {
                if (plan.mode == ImportMode.REPLACE) PreviewRows(emptyList(), countChanges(plan.base.records, plan.incoming))
                else {
                    val rows = plan.groups.map { group ->
                        group to plan.calculate(group, if (group.dogId in deferred) emptyMap() else selections)
                    }
                    val completed = rows.filter { (group, merge) -> merge.result != null && group.dogId !in deferred }
                    PreviewRows(rows, countChanges(records(completed.flatMap { it.first.local.rows() }),
                        records(completed.flatMap { requireNotNull(it.second.result).rows() })))
                }
            } catch (_: ArithmeticException) {
                PreviewRows(previous?.groups.orEmpty(), emptyMap(),
                    "同期バージョンの上限に達したため、この選択では取り込めません。選択を見直すか、前の画面に戻ってください。")
            } catch (_: IllegalArgumentException) {
                PreviewRows(previous?.groups.orEmpty(), emptyMap(),
                    "項目の組み合わせや、連結した文字数を確認してください。")
            }
        }
        value = Calculated(selections, deferred, rows)
    }
    fun close() {
        if (!busy) vm.perform { vm.backup.cancel(plan); vm.preview.value = null; nav.popBackStack() }
    }
    BackHandler { close() }
    val previewRows = calculated?.rows
    val calculating = calculated?.let { it.choices != choice || it.deferred != defer } ?: true
    val stale = data.sync != plan.base.sync
    val allowed = !busy && !stale && !calculating && previewRows != null && previewRows.error == null &&
        previewRows.groups.all { (group, outcome) -> group.dogId in defer || outcome.result != null }
    if (confirm) Confirm("取り込みを確定", if (plan.mode == ImportMode.REPLACE)
        "端末内の記録と削除履歴を、選択したZIPの内容に置き換えます。" else
        "表示した選択で取り込みます。確定処理中はキャンセルできません。保留 ${defer.size}件。",
        if (plan.mode == ImportMode.REPLACE) "置き換える" else "統合する", { confirm = false }) {
        confirm = false
        if (allowed) vm.perform {
            vm.importResult.value = vm.backup.apply(plan, choice, defer)
            vm.preview.value = null
            nav.navigate("import-result") { popUpTo("import") { inclusive = true } }
        }
    }
    LazyColumn(contentPadding = PaddingValues(spacing), verticalArrangement = Arrangement.spacedBy(spacing)) {
        item {
            ScreenTitle(if (plan.mode == ImportMode.REPLACE) "全件置き換えの確認" else "統合プレビュー", ::close)
            if (plan.futureVisits > 0) Text("端末の現在時刻より未来の遭遇記録が ${plan.futureVisits}件あります。")
            if (plan.similarDogs > 0) Text("同名・同犬種の別の犬友が ${plan.similarDogs}件あります。それぞれ別個体として保持します。")
            if (stale) Text("他の変更が保存されました。戻って取り込みをやり直してください。")
            if (calculating || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            previewRows?.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (previewRows != null) {
                CountsView(previewRows.counts)
                val conflicts = previewRows.groups.flatMap { it.second.conflicts }
                Text("競合 ${conflicts.size}件 · 保留 ${defer.size}匹")
                if (conflicts.any { Pick.LOCAL in it.choices }) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(Pick.LOCAL, Pick.INCOMING).forEach { pick ->
                            TextButton(onClick = { choice = choice + conflicts.filter { pick in it.choices }.associate { it.id to Decision(pick) } }) {
                                Text("まとめて${pickLabels[pick]}")
                            }
                        }
                    }
                }
            }
        }
        items(previewRows?.groups.orEmpty().filter { it.second.conflicts.isNotEmpty() }, key = { it.first.dogId }) { (group, outcome) ->
            ElevatedCard {
                Column(Modifier.fillMaxWidth().padding(spacing), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(group.name, style = MaterialTheme.typography.titleLarge)
                    if (plan.pendingId == null) Row {
                        Checkbox(group.dogId in defer, { defer = if (it) defer + group.dogId else defer - group.dogId })
                        Text("この犬友の競合は後で決める", Modifier.padding(top = spacing))
                    }
                    if (group.dogId !in defer) {
                        outcome.conflicts.forEach { conflict ->
                            Text(conflictLabel(conflict), style = MaterialTheme.typography.titleMedium)
                            Text("自分  ${conflict.local}")
                            Text("相手  ${conflict.incoming}")
                            conflict.childrenIfKept?.let { impact ->
                                Text("犬友を残した場合の写真・遭遇 · 残る ${impact.retained}件 · 削除済みまたは削除 ${impact.deleted}件 · 要選択 ${impact.conflicts}件")
                                val atRisk = impact.retained + impact.conflicts
                                if (atRisk > 0) Text("犬友を削除すると、残る可能性がある $atRisk 件も削除されます。")
                            }
                            val selected = choice[conflict.id]
                            Choice(mapOf<Pick?, String>(null to "未選択") + pickLabels.filterKeys { it in conflict.choices },
                                selected?.pick, "採用する内容") { value ->
                                choice = if (value == null) choice - conflict.id else choice + (conflict.id to Decision(value))
                            }
                            if (selected?.pick == Pick.CUSTOM) Input("統合後のメモ", selected.text, {
                                choice = choice + (conflict.id to Decision(Pick.CUSTOM, it))
                            }, true)
                        }
                        outcome.result?.let { result ->
                            val dog = result.dogs.firstOrNull()
                            Text(if (dog == null) "統合後は削除" else "統合後  ${dog.displayName} · 遭遇${result.encounters.size}件 · 写真${result.photos.size}枚")
                            if (outcome.conflicts.any { it.field == "memo" }) dog?.memo?.let { Text(it) }
                        }
                    }
                }
            }
        }
        item { Action("確定内容を確認", allowed) { confirm = true } }
    }
}

@Composable
private fun CountsView(counts: Map<Kind, ChangeCounts>) {
    counts.forEach { (kind, count) ->
        Text("${kindLabels[kind]} 追加 ${count.added} · 更新 ${count.updated} · 削除 ${count.deleted} · 変更なし ${count.unchanged}")
    }
}

@Composable
internal fun ImportSummary(nav: NavHostController, vm: DogViewModel) {
    val result by vm.importResult.collectAsStateWithLifecycle()
    Column(Modifier.padding(spacing), verticalArrangement = Arrangement.spacedBy(spacing)) {
        ScreenTitle("取り込み結果") { nav.popBackStack() }
        result?.let {
            CountsView(it.changes)
            Text("自動統合 ${it.automatic}匹 · 手動解決 ${it.resolved}匹 · 保留 ${it.deferred}匹")
            Text("すべての競合を解決してから統合済みバックアップを書き出し、相手の端末へ返送してください。")
            if (it.deferred > 0) Action("未解決の競合") { nav.navigate("pending") { popUpTo("import-result") { inclusive = true } } }
        }
    }
}
