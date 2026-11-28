package com.example.dogfriendlog.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import com.example.dogfriendlog.data.Records
import com.example.dogfriendlog.data.Statistics
import com.example.dogfriendlog.data.statistics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

@Composable
internal fun StatsScreen(records: Records, nav: NavHostController, birthdaysOnly: Boolean) {
    val stats by produceState<Statistics?>(null, records) {
        value = withContext(Dispatchers.Default) { statistics(records, LocalDate.now(), ZoneId.systemDefault()) }
    }
    val data = stats
    LazyColumn(contentPadding = PaddingValues(spacing), verticalArrangement = Arrangement.spacedBy(spacing)) {
        item { ScreenTitle(if (birthdaysOnly) "誕生日" else "統計", { nav.popBackStack() }) }
        if (data == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        else if (birthdaysOnly) {
            if (data.birthdays.isEmpty()) item { Text("誕生日の月日を登録すると、ここに表示されます。") }
            items(data.birthdays, key = { it.dog.id }) { birthday ->
                TextButton(onClick = { nav.navigate("dog/${birthday.dog.id}") }) {
                    Text("${birthday.next} · ${birthday.dog.displayName}")
                }
            }
        } else {
            item {
                ElevatedCard {
                    Column(Modifier.fillMaxWidth().padding(spacing)) {
                        Text("犬友 ${data.total}匹", style = MaterialTheme.typography.titleLarge)
                        Text("今月の新規 ${data.newThisMonth}匹")
                        Text("今月の出会い ${data.visitsThisMonth}回")
                    }
                }
                Action("誕生日一覧") { nav.navigate("birthdays") }
                Text("犬種別", style = MaterialTheme.typography.titleLarge)
                if (data.breeds.isEmpty()) Text("登録された犬友はいません。")
                data.breeds.forEach { (breed, count) -> Text("$breed · ${count}匹") }
            }
            item { Text("出会いの多い犬友", style = MaterialTheme.typography.titleLarge) }
            if (data.leaders.isEmpty()) item { Text("遭遇未記録") }
            items(data.leaders) { (dog, count) ->
                TextButton(onClick = { nav.navigate("dog/${dog.id}") }) { Text("${dog.displayName} · ${count}回") }
            }
            item { Text("30日以上会っていない犬友", style = MaterialTheme.typography.titleLarge) }
            if (data.overdue.isEmpty()) item { Text("該当する犬友はいません。") }
            items(data.overdue) { dog -> TextButton(onClick = { nav.navigate("dog/${dog.id}") }) { Text(dog.displayName) } }
            item { Text("まだ出会いを記録していない犬友", style = MaterialTheme.typography.titleLarge) }
            if (data.unvisited.isEmpty()) item { Text("該当する犬友はいません。") }
            items(data.unvisited) { dog -> TextButton(onClick = { nav.navigate("dog/${dog.id}") }) { Text(dog.displayName) } }
        }
    }
}
