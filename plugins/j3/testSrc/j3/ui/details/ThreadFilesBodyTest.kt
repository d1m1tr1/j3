package j3.ui.details

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.artifacts.ArtifactFacts
import j3.artifacts.CheckFacts
import j3.artifacts.FileFacts
import j3.artifacts.NotesFacts
import j3.artifacts.artifactsOf
import j3.threads.DocState
import j3.ui.kit.KitMode
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.kitValues
import j3.ui.kit.testTheme
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

@OptIn(ExperimentalTestApi::class)
class ThreadFilesBodyTest {
  companion object {
    @JvmStatic
    @BeforeAll
    fun startSkia() {
      ImageBitmap(1, 1)
    }
  }

  @AfterEach
  fun settle() {
    awaitSwingTimers()
  }

  private val artifacts = artifactsOf(listOf(ArtifactFacts(
    "t", "Task", notes = NotesFacts(1, 0, 9), folder = "/project",
    documents = listOf(FileFacts("/project/docs/./a.md", "A", 7), FileFacts("other/a.md", "Other", 1)),
    pictures = listOf(FileFacts("photos/chart.png", "", 6)),
    checks = listOf(CheckFacts("Codex", 0, 3), CheckFacts("Codex", 0, 2)),
  )))
  private val facts = DetailsFacts(
    title = "Task", threadId = "t", workspace = Workspace(emptyList(), "/project", emptyList()),
    documents = listOf(DocumentRow("Shared", "docs/a.md", 7, DocState.THERE), DocumentRow("Gone", "b.md", 5, DocState.REMOVED)),
    artifacts = detailsArtifacts(artifacts),
  )

  @Test
  fun combinedRowsKeepBothActionsAndOlderDocumentsWithoutRepeatingTheNotes() {
    val files = threadFiles(facts)
    assertEquals(6, threadFileCount(facts))
    assertEquals(listOf(7, 6, 5, 3, 2, 1), files.map { it.turn })
    assertEquals(listOf(7, 5, 1), files.filter { it.matches(FileFilter.DOCUMENTS) }.map { it.turn })
    assertEquals(listOf(7, 6, 3, 2, 1), files.filter { it.matches(FileFilter.ARTIFACTS) }.map { it.turn })
    assertEquals("docs/a.md", files.first().document?.path)
    assertEquals("/project/docs/./a.md", files.first().artifact?.path)
    assertEquals(0, threadFileCount(facts.copy(documents = emptyList(), artifacts = null)))
  }

  @Test
  fun filtersAndExpansionUseTheCurrentThread() = runComposeUiTest {
    var current by mutableStateOf(facts)
    val opened = mutableListOf<String>()
    val actions = DetailsActions(
      openDocument = { opened.add(it) }, documentMenu = { opened.add("menu " + it.path) },
      openArtifact = { opened.add(it.title) }, allArtifacts = { opened.add("all") },
    )
    setContent {
      val kit = kitValues(KitMode.Dark)
      JewelTheme(testTheme(kit), swingCompatMode = false) {
        CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f)) {
          Box(Modifier.size(360.dp, 440.dp)) { ThreadFilesBody(current, actions) }
        }
      }
    }
    fun row(name: String) = onNodeWithContentDescription(name, substring = true)
    row("Shared").performClick()
    row("Other").assertDoesNotExist()
    row("Show all").performClick()
    row("Other").assertExists()
    row("Show less").performClick()
    row("Other").assertDoesNotExist()
    onNodeWithText("Documents").performClick()
    row("chart.png").assertDoesNotExist()
    row("Gone").performClick()
    row("Other").performClick()
    onNodeWithText("Artifacts").performClick()
    row("Shared").assertDoesNotExist()
    row("chart.png").performClick()
    row("Open Artifacts panel").performClick()
    row("Show all").performClick()
    runOnIdle { current = facts.copy(threadId = "next") }
    row("Shared").assertExists()
    row("Other").assertDoesNotExist()
    runOnIdle { assertEquals(listOf("docs/a.md", "menu b.md", "Other", "chart.png", "all"), opened) }
  }
}
