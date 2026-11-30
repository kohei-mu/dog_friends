package com.example.dogfriendlog

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DogFlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun newAnonymousDogQuickEncounterUndoAndMapFallback() {
        waitFor("散歩で出会った犬を登録しよう")
        ui.onNodeWithText("犬友を登録").performClick()
        waitFor("名前")
        show("保存").performClick()
        waitFor("名前不明の犬")
        ui.onNodeWithText("名前不明の犬").assertIsDisplayed()
        val vm = ui.runOnIdle { ViewModelProvider(ui.activity)[DogViewModel::class.java] }
        fun visits() = vm.state.value!!.records.encounters
        val initial = visits().single().id
        val record = hasText("今日会った") and isEnabled()
        ui.waitUntil(10_000) { ui.onAllNodes(record).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(record).performClick()
        waitFor("取り消す")
        ui.waitUntil(10_000) { ui.onAllNodes(record).fetchSemanticsNodes().isNotEmpty() && visits().size == 2 }
        val firstQuick = visits().single { it.id != initial }.id
        ui.waitUntil(10_000) { ui.onAllNodes(record).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(record).performClick()
        ui.waitUntil(10_000) { ui.onAllNodes(record).fetchSemanticsNodes().isNotEmpty() && visits().size == 3 }
        val lastQuick = visits().single { it.id !in setOf(initial, firstQuick) }.id
        ui.onNodeWithText("取り消す").performClick()
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText("2回", substring = true).fetchSemanticsNodes().isNotEmpty() && visits().size == 2
        }
        assertEquals(setOf(initial, firstQuick), visits().map { it.id }.toSet())
        assertEquals(lastQuick, vm.state.value!!.records.tombstones.single().recordId)
        ui.onNodeWithText("戻る").performClick()
        ui.onNodeWithText("マップ").performClick()
        waitFor("地図配信は未設定です。座標付きの出会いを一覧で確認できます。")
        ui.onNodeWithText("地図配信は未設定です。座標付きの出会いを一覧で確認できます。").assertIsDisplayed()
    }

    private fun waitFor(text: String) {
        ui.waitUntil(15_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun show(text: String): androidx.compose.ui.test.SemanticsNodeInteraction {
        ui.onNode(hasScrollAction()).performScrollToNode(hasText(text))
        return ui.onNodeWithText(text)
    }
}
