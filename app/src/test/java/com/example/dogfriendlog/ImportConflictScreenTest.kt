package com.example.dogfriendlog

import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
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
        waitFor("犬とも手帳")
        val vm = ui.runOnIdle { ViewModelProvider(ui.activity)[DogViewModel::class.java] }
        val repo = vm.repository
        runBlocking { vm.backup.erase() }
        try {
            val a = repo.state.value!!.sync.replicaId
            val b = newId()
            val id = newId()
            val base = mapOf(a to 1L)
            fun dog(name: String, v: Vector) =
                Dog(id, name = name, versionVector = v, fieldVersions = Dog.groups.associateWith { if (it == "name") v else base })
            val local = dog("むぎ", mapOf(a to Long.MAX_VALUE))
            val incoming = dog("はる", base + (b to 1L))
            click("設定")
            waitFor("バックアップと端末間同期")
            ui.runOnIdle {
                vm.perform {
                    repo.serialized {
                        repo.transaction {
                            repo.dao.putDog(local)
                            repo.dao.putPending(PendingGroup(id, Records(dogs = listOf(local)),
                                Records(dogs = listOf(incoming)), 10))
                        }
                    }
                }
            }
            click("未解決の競合（1件）")
            click("解決を再開")
            waitFor("競合 1件", substring = true)
            ui.onNode(hasScrollAction()).performScrollToNode(hasText("採用する内容 · 未選択"))
            click("採用する内容 · 未選択")
            click("自分")
            ui.onNode(hasScrollAction()).performScrollToNode(hasText("統合プレビュー"))
            waitFor("同期バージョンの上限に達した", substring = true)
            assertEquals(local, repo.state.value!!.records.dogs.single())
            assertEquals(1, repo.state.value!!.pending.size)
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("pending in repository: ${repo.state.value?.pending?.size}\n${ui.onRoot().printToString()}", e)
        } finally {
            runBlocking { vm.backup.erase() }
        }
    }

    private fun click(label: String) {
        val action = hasText(label) and hasClickAction() and isEnabled()
        ui.waitUntil(conditionDescription = "有効な操作: $label", timeoutMillis = 15_000) {
            ui.onAllNodes(action).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(action).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun waitFor(label: String, substring: Boolean = false) {
        ui.waitUntil(conditionDescription = "画面表示: $label", timeoutMillis = 15_000) {
            ui.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
