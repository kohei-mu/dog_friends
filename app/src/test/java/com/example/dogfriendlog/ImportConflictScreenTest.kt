package com.example.dogfriendlog

import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.dogfriendlog.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImportConflictScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun saturatedCounterShowsErrorAndKeepsExistingData() {
        val app = ui.activity.application as DogApplication
        val repo = app.repository
        waitFor("犬とも手帳")
        runBlocking { app.backup.erase() }
        try {
            val a = repo.state.value!!.sync.replicaId
            val b = newId()
            val id = newId()
            val base = mapOf(a to 1L)
            fun dog(name: String, v: Vector) =
                Dog(id, name = name, versionVector = v, fieldVersions = Dog.groups.associateWith { if (it == "name") v else base })
            val local = dog("むぎ", mapOf(a to Long.MAX_VALUE))
            val incoming = dog("はる", base + (b to 1L))
            runBlocking {
                repo.serialized {
                    repo.transaction {
                        repo.dao.putDog(local)
                        repo.dao.putPending(PendingGroup(id, Records(dogs = listOf(local)),
                            Records(dogs = listOf(incoming)), 10))
                    }
                }
            }

            ui.onNodeWithText("設定").performClick()
            waitFor("未解決の競合（1件）")
            ui.onNodeWithText("未解決の競合（1件）").performClick()
            waitFor("解決を再開")
            ui.onNodeWithText("解決を再開").performClick()
            waitFor("競合 1件", substring = true)
            ui.onNode(hasScrollAction()).performScrollToNode(hasText("採用する内容 · 未選択"))
            ui.onNodeWithText("採用する内容 · 未選択").performClick()
            ui.onNodeWithText("自分").performClick()
            ui.onNode(hasScrollAction()).performScrollToNode(hasText("統合プレビュー"))
            waitFor("同期バージョンの上限に達した", substring = true)
            assertEquals(local, repo.state.value!!.records.dogs.single())
            assertEquals(1, repo.state.value!!.pending.size)
        } finally {
            runBlocking { app.backup.erase() }
        }
    }

    private fun waitFor(label: String, substring: Boolean = false) {
        ui.waitUntil(15_000) { ui.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty() }
    }
}
