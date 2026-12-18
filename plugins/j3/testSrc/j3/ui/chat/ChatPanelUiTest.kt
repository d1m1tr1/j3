package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.capturePanel
import j3.ui.kit.kitValues
import j3.ui.kit.testTheme
import org.jetbrains.jewel.foundation.theme.JewelTheme
import androidx.compose.foundation.text.BasicText
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class ChatPanelUiTest {
  companion object {
    @BeforeAll
    @JvmStatic
    fun startSkia() {
      ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() {
    awaitSwingTimers()
  }

  @Test
  fun lightCards() = cards(KitMode.Light)

  @Test
  fun darkCards() = cards(KitMode.Dark)

  private fun cards(mode: KitMode) = runComposeUiTest {
    val command = "./bazel.cmd test //plugins/j3:j3-tests_test"
    val card = ApprovalCard(
      "Run the tests", "Ask before running commands", command,
      listOf(ApprovalButton("allow", "Allow once", true), ApprovalButton("deny", "Deny", false)), null,
      pieces = visiblePieces(command),
    )
    val sight = ApprovalSight()
    val files = TurnFiles(3, 11, 2)
    val answers = mutableListOf<String>()
    val moves = mutableListOf<Boolean>()
    val opened = mutableListOf<Boolean>()
    val tab = ThreadTabActions(openDocument = { _, _, source, _ -> opened += source }, sendTo = { _, _, ask -> opened += ask })
    var reviewed = 0
    var narrow by mutableStateOf(false)
    var query by mutableStateOf("")
    var find by mutableStateOf(true)
    var active by mutableStateOf(true)
    var planOnly by mutableStateOf(false)
    val first = "Approve the plan and ask before running commands"
    val second = "Approve the plan and apply the suggested changes"
    val plan = PlanCard(
      "Plan", "Review", "", "Review", listOf(ApprovalButton("ask", first, true), ApprovalButton("apply", second, false)), null,
    )
    setContent {
      key(narrow) {
        val kit = kitValues(mode, base = if (narrow) 18 else 13)
        JewelTheme(testTheme(kit), swingCompatMode = false) {
          CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
            val width = if (narrow) 288 else 600
            Column(
              Modifier.size(width.dp, 700.dp).testTag("chat").background(kit.colors.surfaceIsland).padding(12.dp),
              verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
              if (planOnly) {
                PlanCardView(plan, true) { answers += it }
                val block = MarkdownPart.Code("kotlin", "val passed = true")
                CodeCard(block, "Kotlin", tools = { CopyButton({ block.code }) }, body = {
                  BasicText(block.code, Modifier.padding(8.dp), style = kit.text.code.copy(color = kit.colors.ink))
                })
                return@Column
              }
              if (find) FindBar(query, { query = it }, "1 of 2", true, { moves += it }, { find = false })
              Column(Modifier.align(Alignment.End)) { UserBubble("Check the changes before release.", bubbleMaxWidth(width - 24), Color.Transparent) }
              PlanShell("Plan", "Review the changes") { BasicText("Run the tests and inspect the diff.", style = kit.text.body.copy(color = kit.colors.ink)) }
              if (active) ApprovalPanel(card, true, sight) { answers += it.id }
              else ApprovalPanel(card.copy(outcome = "Denied"), false, null) { error("Answered twice") }
              FilesRow(files) { reviewed++ }
              if (!active) {
                val doc = j3.threads.TurnDocument("docs/plan.md", "Release notes", 2)
                val look = j3.threads.DocLook(j3.threads.DocState.THERE, doc.path)
                DocumentsCard(j3.threads.DocumentCard(listOf(doc), null), 2, null, mapOf(doc.path to look), tab)
              }
            }
          }
        }
      }
    }
    val prefix = mode.name.lowercase()
    val search = onNodeWithContentDescription("Find in thread")
    search.performTextInput("tests")
    search.performKeyInput { pressKey(Key.Enter) }
    onNodeWithContentDescription("Previous match").performClick()
    runOnIdle {
      assertEquals("tests", query)
      assertEquals(listOf(true, false), moves)
      assertTrue(sight.card != null)
    }
    capturePanel("chat", "$prefix-cards", 600, 700)
    val allow = onNodeWithText("Allow once")
    allow.requestFocus()
    allow.performKeyInput { pressKey(Key.Enter) }
    runOnIdle {
      assertEquals(listOf("allow"), answers)
      narrow = true
    }
    capturePanel("chat", "$prefix-narrow", 288, 700)
    val bounds = search.getBoundsInRoot()
    assertTrue(bounds.right - bounds.left >= 100.dp, bounds.toString())
    search.performKeyInput { pressKey(Key.Escape) }
    search.assertDoesNotExist()
    onNodeWithText("Deny").performClick()
    runOnIdle {
      assertEquals(listOf("allow", "deny"), answers)
      active = false
    }
    allow.assertDoesNotExist()
    capturePanel("chat", "$prefix-documents", 288, 700)
    val title = onNodeWithText("Release notes").getBoundsInRoot()
    assertTrue(title.right - title.left > 100.dp)
    onNodeWithText("Open source").performClick()
    onNodeWithText(SEND_TO_THREAD).performClick()
    runOnIdle { assertEquals(listOf(true, false), opened) }
    val review = onNodeWithContentDescription(turnFilesSpoken(files))
    review.requestFocus()
    review.performKeyInput { pressKey(Key.Spacebar) }
    runOnIdle {
      assertEquals(null, sight.card)
      assertEquals(1, reviewed)
      planOnly = true
    }
    capturePanel("chat", "$prefix-plan", 288, 700)
    for (label in listOf(first, second)) {
      val choice = onNodeWithContentDescription(label).getBoundsInRoot()
      assertTrue(choice.bottom - choice.top >= (kitValues(mode, 18).type.body.line * 2).dp, choice.toString())
    }
    onNodeWithContentDescription(first).performClick()
    onNodeWithContentDescription(second).performClick()
    runOnIdle { assertEquals(listOf("allow", "deny", "ask", "apply"), answers) }
  }
}
