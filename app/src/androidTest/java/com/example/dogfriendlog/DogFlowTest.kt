package com.example.dogfriendlog

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.printToString
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DogFlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun newAnonymousDogQuickEncounterUndoAndMapOptIn() {
        val vm = ui.runOnIdle { ViewModelProvider(ui.activity)[DogViewModel::class.java] }
        waitForStartup(vm)
        show("散歩で出会った犬を登録しよう").assertIsDisplayed()
        show("犬友を登録").performClick()
        waitFor("名前")
        show("保存").performClick()
        waitFor("名前不明の犬")
        ui.onNodeWithText("名前不明の犬").assertIsDisplayed()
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
        show("外部地図通信はオフです。座標付きの出会いを一覧で確認できます。").assertIsDisplayed()
        show("外部地図通信の設定").performClick()
        show("外部地図通信").assertIsEnabled().assertIsOff().performClick()
        waitFor("外部地図通信をオンにする")
        ui.onNodeWithText("オンにする").performClick()
        val mapSwitch = hasText("外部地図通信") and isOn()
        ui.waitUntil(conditionDescription = "外部地図通信がオン", timeoutMillis = 15_000) {
            ui.onAllNodes(mapSwitch).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(mapSwitch).assertIsOn()
        ui.onNode(hasText("マップ") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        waitFor("東京駅を中心に地図を開く")
        show("東京駅を中心に地図を開く").assertIsDisplayed()
    }

    private fun waitForStartup(vm: DogViewModel) {
        try {
            ui.waitUntil(conditionDescription = "犬友一覧の初回表示", timeoutMillis = 45_000) {
                check(vm.error.value == null) { "初期化エラー: ${vm.error.value}" }
                ui.onAllNodesWithText("犬とも手帳").fetchSemanticsNodes().isNotEmpty() &&
                    vm.state.value != null && !vm.busy.value
            }
        } catch (e: ComposeTimeoutException) {
            val tree = runCatching { ui.onRoot().printToString() }.getOrDefault("表示中の画面を取得できませんでした")
            throw AssertionError(
                "初期化済み=${vm.state.value != null}, 処理中=${vm.busy.value}\n$tree",
                e,
            )
        }
    }

    private fun waitFor(text: String) {
        ui.waitUntil(conditionDescription = "画面表示: $text", timeoutMillis = 15_000) {
            ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun show(text: String): androidx.compose.ui.test.SemanticsNodeInteraction {
        ui.onNode(hasScrollAction()).performScrollToNode(hasText(text))
        return ui.onNodeWithText(text)
    }
}
