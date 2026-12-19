package j3.ui.windows

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.artifacts.ArtifactFacts
import j3.artifacts.ArtifactKind
import j3.artifacts.ArtifactPlace
import j3.artifacts.CheckFacts
import j3.artifacts.FileFacts
import j3.artifacts.NotesFacts
import j3.artifacts.artifactsOf
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.capturePanel
import j3.ui.kit.kitValues
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class ArtifactsPanelUiTest {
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

  private val thread = "working to 0.2.0"
  private val rows = artifactsOf(listOf(
    ArtifactFacts(
      "t", thread, NotesFacts(2, 1, 66),
      documents = listOf(
        FileFacts("docs/release.md", "Release notes", 66),
        FileFacts("docs/Update checks.md", "Update checks", 64),
        FileFacts("docs/HANDOFF.md", "", 64),
      ),
      pictures = listOf(
        FileFacts("2026-12-14-files-git/FilesGit.png", "", 65),
        FileFacts("roadmap/roadmap-dk.png", "", 65, removed = true),
      ),
      checks = listOf(CheckFacts("Codex", 0, 63), CheckFacts("Claude", 0, 62)),
    ),
  ))
  private val pin = rows.single { it.title == "Release notes" }.id

  @Test
  fun light() = panel(KitMode.Light)

  @Test
  fun dark() = panel(KitMode.Dark)

  private fun panel(mode: KitMode) = runComposeUiTest {
    var kind by mutableStateOf<ArtifactKind?>(null)
    var place by mutableStateOf<ArtifactPlace>(ArtifactPlace.All)
    var query by mutableStateOf("")
    var narrow by mutableStateOf(false)
    var empty by mutableStateOf(false)
    val opened = mutableListOf<String>()
    val prefix = "artifacts-${mode.name.lowercase()}"
    setContent {
      val kit = kitValues(mode, base = if (narrow) 18 else 13)
      CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
        Box(Modifier.size(if (narrow) 200.dp else 330.dp, 420.dp).testTag("artifacts")) {
          ArtifactsContent(
            place, if (empty) emptyList() else rows, kind, { kind = it }, { opened += it.title }, {},
            pinned = listOf(pin), query = query, onQuery = { query = it },
          )
        }
      }
    }
    capturePanel("artifacts", "$prefix-all", 330, 420, "artifacts")
    onNodeWithContentDescription("All, 8, selected").assertExists()
    val turn = "$thread · Turns 62 to 63 · 2 checks, no findings"
    onNodeWithContentDescription("$turn, collapsed").performClick()
    onNodeWithContentDescription("Codex check, no findings").assertExists()
    onNodeWithContentDescription("$turn, expanded").performClick()
    onNodeWithContentDescription("Codex check, no findings").assertDoesNotExist()
    val tabs = onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
    tabs.requestFocus()
    tabs.performKeyInput {
      withKeyDown(Key.ShiftLeft) { pressKey(Key.DirectionRight) }
      withKeyDown(Key.CtrlLeft) { pressKey(Key.MoveEnd) }
    }
    onNodeWithContentDescription("All, 8, selected").assertExists()
    tabs.performKeyInput { pressKey(Key.DirectionRight) }
    onNodeWithContentDescription("Documents, 3, selected").assertExists()
    capturePanel("artifacts", "$prefix-documents", 330, 420, "artifacts")
    onNodeWithContentDescription("Update checks").performClick()
    runOnIdle { assertEquals(listOf("Update checks"), opened) }
    val field = onNodeWithContentDescription("Filter artifacts")
    field.performTextInput("migration")
    onNodeWithText("No matches").assertExists()
    onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.CollectionInfo)).assertDoesNotExist()
    onNodeWithContentDescription("Documents, 3, selected").assertExists()
    capturePanel("artifacts", "$prefix-miss", 330, 420, "artifacts")
    runOnIdle {
      place = ArtifactPlace.Project("/j3")
      query = ""
      kind = null
    }
    onNodeWithText("No matches").assertDoesNotExist()
    onNodeWithText("Filter artifacts").assertExists()
    runOnIdle { narrow = true }
    tabs.requestFocus()
    tabs.performKeyInput { pressKey(Key.MoveEnd) }
    onNodeWithContentDescription("Notes, 1, selected").assertExists()
    tabs.performKeyInput { pressKey(Key.DirectionLeft) }
    onNodeWithContentDescription("Results, 2, selected").assertExists()
    val tab = onNodeWithContentDescription("Results, 2, selected").getBoundsInRoot()
    val more = onNodeWithContentDescription("More tabs").getBoundsInRoot()
    assertTrue(tab.left < tab.right && tab.right <= more.left && more.right <= 200.dp)
    capturePanel("artifacts", "$prefix-narrow", 200, 420, "artifacts")
    runOnIdle {
      narrow = false
      empty = true
    }
    onNodeWithContentDescription("All, 0, selected").assertExists()
    field.assertDoesNotExist()
    onNodeWithText("Nothing yet.").assertExists()
    capturePanel("artifacts", "$prefix-empty", 330, 420, "artifacts")
  }

  @Test
  fun tabOutlineFollowsKeyboardNavigationOnly() = runComposeUiTest {
    var kind by mutableStateOf<ArtifactKind?>(null)
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Dark), LocalDensity provides Density(1f)) {
        Box(Modifier.size(400.dp, 320.dp).testTag("panel")) {
          ArtifactsContent(ArtifactPlace.All, rows, kind, { kind = it }, {}, {})
        }
      }
    }
    val tabs = onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
    val ring = j3.ui.kit.kitColors(dark = true).focusRing
    fun outline(): List<Int> {
      waitForIdle()
      val image = onNodeWithTag("panel").captureToImage().toPixelMap()
      return (0 until image.width).filter { image[it, 15] == ring }
    }
    tabs.requestFocus()
    assertTrue(outline().isEmpty(), "automatic panel focus")
    fun clickTab(name: String) = onNodeWithContentDescription(name).performMouseInput { moveTo(center); press(); release() }
    clickTab("Documents, 3")
    onNodeWithContentDescription("Documents, 3, selected").assertExists()
    assertTrue(outline().isEmpty(), "mouse selection")
    tabs.performKeyInput { pressKey(Key.DirectionLeft) }
    val all = onNodeWithContentDescription("All, 8, selected").getBoundsInRoot()
    val edges = outline()
    assertTrue(edges.isNotEmpty() && edges.last() <= all.right.value + 4, "ring around the active tab only: $edges")
    clickTab("All, 8, selected")
    assertTrue(outline().isEmpty(), "clicking the active tab")
    tabs.performKeyInput { pressKey(Key.MoveHome) }
    assertTrue(outline().isNotEmpty(), "keyboard at the first tab")
    tabs.performKeyInput { pressKey(Key.Tab) }
    assertTrue(outline().isEmpty(), "focus left the strip")
    onNodeWithContentDescription("Filter artifacts").performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
    assertTrue(outline().isNotEmpty(), "backward keyboard traversal")
  }

  @Test
  fun keyboardFollowsPinnedRowsAndSkipsHeadings() = runComposeUiTest {
    var pins by mutableStateOf(listOf(pin))
    val calls = mutableListOf<String>()
    setContent {
      CompositionLocalProvider(LocalKit provides kitValues(KitMode.Light)) {
        Box(Modifier.size(360.dp, 540.dp)) {
          ArtifactsContent(
            ArtifactPlace.All, rows, null, {}, { calls += it.title }, { calls += "Menu ${it.title}" }, pinned = pins,
            more = listOf("t" to "and 1 more link"), openThread = { calls += "Thread $it" },
          )
        }
      }
    }
    val list = onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.CollectionInfo))
    list.requestFocus()
    list.performKeyInput {
      pressKey(Key.Enter)
      pressKey(Key.DirectionDown)
      withKeyDown(Key.ShiftLeft) { pressKey(Key.F10) }
    }
    runOnIdle {
      assertEquals(listOf("Release notes", "Menu Notes of this thread"), calls)
      pins = emptyList()
    }
    list.performKeyInput {
      pressKey(Key.Spacebar)
      pressKey(Key.MoveEnd)
      pressKey(Key.Enter)
    }
    runOnIdle { assertEquals(listOf("Notes of this thread", "Thread t"), calls.takeLast(2)) }
  }
}
