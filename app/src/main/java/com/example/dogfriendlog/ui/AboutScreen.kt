package com.example.dogfriendlog.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalUriHandler
import androidx.navigation.NavHostController
import com.example.dogfriendlog.BuildConfig

@Composable
internal fun ToggleRow(label: String, on: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = on, enabled = enabled, role = Role.Switch, onValueChange = change),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
internal fun AboutScreen(nav: NavHostController) {
    val uri = LocalUriHandler.current
    val context = LocalContext.current
    var selected by remember { mutableStateOf("") }
    if (selected.isNotEmpty()) {
        val filename = selected
        val content by produceState("", filename) {
            value = withContext(Dispatchers.IO) {
                context.assets.open("oss/$filename").bufferedReader().use { it.readText() }
            }
        }
        AlertDialog(onDismissRequest = { selected = "" }, title = { Text(filename) },
            text = { Text(content, Modifier.heightIn(max = androidx.compose.ui.unit.Dp(360f)).verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { selected = "" }) { Text("閉じる") } })
    }
    LazyColumn(contentPadding = PaddingValues(spacing), verticalArrangement = Arrangement.spacedBy(spacing)) {
        item {
            ScreenTitle("アプリ情報") { nav.popBackStack() }
            Text("犬とも手帳 ${BuildConfig.VERSION_NAME}")
            Text("散歩で出会った犬友のプロフィールと出会いを記録する、端末内の手帳です。")
            Text("プライバシー", style = MaterialTheme.typography.titleLarge)
            Text("犬友・写真・飼い主情報・座標・メモは端末内に保存されます。広告、解析、アカウント登録、自動クラウド同期はありません。Androidの自動バックアップと端末移行から除外する設定を使用します。")
            Text("写真は選択した画像のみを読み込み、位置情報の許可は現在地を取得するときに求めます。誕生日通知は希望する場合だけ有効にできます。")
            Text("全件バックアップには個人情報と削除履歴が含まれ、暗号化されません。外部に保存したコピーと共有先にあるコピーは、設定の「全データ削除」の対象外です。")
            Text("外部地図通信を許可して地図を表示すると、配信先にタイル座標等とIPアドレスが伝わります。地図表示範囲から地域が推定される場合があります。外部地図アプリを開く操作では、そのアプリに座標が渡されます。")
            Text("オープンソース", style = MaterialTheme.typography.titleLarge)
            listOf(
                "AndroidX・Jetpack Compose（Apache 2.0）" to "https://developer.android.com/jetpack/androidx",
                "Kotlin・kotlinx.serialization（Apache 2.0）" to "https://github.com/JetBrains/kotlin",
                "Coil（Apache 2.0）" to "https://github.com/coil-kt/coil",
                "Jackson Core（Apache 2.0）" to "https://github.com/FasterXML/jackson-core",
                "MapLibre Native（BSD 2-Clauseおよび同梱ライセンス）" to "https://github.com/maplibre/maplibre-native",
            ).forEach { (name, link) -> TextButton(onClick = { runCatching { uri.openUri(link) } }) { Text(name) } }
            listOf("Apache-2.0.txt", "MapLibre-Native.txt", "Jackson-Core-NOTICE.txt").forEach { license ->
                TextButton(onClick = { selected = license }) { Text(license) }
            }
            if (mapProvider.ready) TextButton(onClick = { runCatching { uri.openUri(mapProvider.attributionUrl) } }) { Text(mapProvider.attribution) }
            Text("問い合わせ先は公開前に設定します。")
        }
    }
}
