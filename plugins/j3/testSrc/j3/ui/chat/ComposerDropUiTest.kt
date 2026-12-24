package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.sessions.ThreadSession
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.ui.BoxDrops
import j3.ui.Dropped
import j3.ui.LocalBoxDrops
import j3.ui.dropWord
import j3.ui.kit.KitMode
import j3.ui.kit.KitSpace
import j3.ui.kit.LocalKit
import j3.ui.kit.awaitSwingTimers
import j3.ui.kit.capturePanel
import j3.ui.kit.kitValues
import j3.ui.kit.testTheme
import j3.withTempHome
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

@OptIn(ExperimentalTestApi::class)
class ComposerDropUiTest {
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

  private class Rig(val store: ThreadStore, val id: String, val shop: Path, val outside: Path, val model: ChatViewModel) {
    val drops = BoxDrops()
    var state by mutableStateOf(model.state.value.copy(newThread = null, running = false, canSend = true))
    var shown by mutableStateOf(true)
  }

  private fun rig(mode: KitMode = KitMode.Dark, test: ComposeUiTest.(Rig) -> Unit) = withTempHome { home ->
    agentTest { background ->
      val shop = Files.createDirectories(home.resolve("shop/src")).parent
      for (name in listOf("src/feed.go", "src/plan b.md")) Files.writeString(shop.resolve(name), "x")
      val outside = Files.writeString(Files.createDirectories(home.resolve("desk")).resolve("notes.txt"), "x")
      val store = ThreadStore()
      val agent = AgentDefinitions.replay
      val id = store.create(shop.toString(), "replay", null, "Drops").id
      val model = ChatViewModel(id, store, ThreadSession(id, store, agent, background), agent.name, agent.modes, background).loaded()
      val rig = Rig(store, id, shop, outside, model)
      // What the box looks up on the disk comes back to the thread of the test, as it comes back to the UI thread in the app.
      runComposeUiTest(effectContext = kotlinx.coroutines.test.StandardTestDispatcher()) {
        val kit = kitValues(mode)
        setContent {
          JewelTheme(testTheme(kit), swingCompatMode = false) {
            CompositionLocalProvider(LocalKit provides kit, LocalDensity provides Density(1f), LocalBoxDrops provides rig.drops) {
              Box(Modifier.size(640.dp, 220.dp).testTag("drop").background(kit.colors.surfaceIsland).padding(KitSpace.dp.s3), contentAlignment = Alignment.BottomCenter) {
                if (rig.shown) Composer(rig.state, model)
              }
            }
          }
        }
        waitForIdle()
        test(rig)
      }
    }
  }

  private fun ComposeUiTest.text() = onNode(hasSetTextAction()).fetchSemanticsNode().config[SemanticsProperties.EditableText].text
  private fun Rig.chips() = ComposerDev.chips[id].orEmpty()
  private fun Rig.said() = store.transcript(id).filterIsInstance<TranscriptItem.UserMessage>()

  @Test
  fun `files of the checkout become mentions, others attachments, and nothing that was there goes`() = rig { rig ->
    onNode(hasSetTextAction()).performTextInput("Compare")
    // The box does not have the keyboard, and the drop lands all the same.
    rig.drops.drop(Dropped.Files(listOf(rig.shop.resolve("src/feed.go"), rig.outside, rig.shop.resolve("src/plan b.md"), rig.shop.resolve("src"))))
    waitUntil(timeoutMillis = 5_000) { rig.chips() == listOf("notes.txt") && text().endsWith("@src/ ") }
    assertEquals("Compare @src/feed.go @`src/plan b.md` @src/ ", text())
    rig.drops.drop(Dropped.Files(listOf(rig.shop.resolve("src/feed.go"))))
    waitUntil(timeoutMillis = 5_000) { text() == "Compare @src/feed.go @`src/plan b.md` @src/ @src/feed.go " }
    assertEquals(listOf("notes.txt"), rig.chips())
    assertEquals(emptyList<TranscriptItem.UserMessage>(), rig.said())
    // The words are the draft, as typed ones are.
    waitUntil(timeoutMillis = 5_000) { Drafts().read(rig.id).startsWith("Compare @src/feed.go") }
  }

  @Test
  fun `a box takes a drop also in a thread that is settled, and sends nothing`() = rig { rig ->
    rig.state = rig.state.copy(settled = true, canSend = false)
    waitForIdle()
    rig.drops.drop(Dropped.Files(listOf(rig.shop.resolve("src/feed.go"))))
    waitUntil(timeoutMillis = 5_000) { text() == "@src/feed.go " }
    assertEquals(emptyList<TranscriptItem.UserMessage>(), rig.said())
  }

  @Test
  fun `where nothing can be written the drop says why`() = rig { rig ->
    rig.state = rig.state.copy(missingAgent = "My agent is not set up")
    waitForIdle()
    rig.drops.drop(Dropped.Files(listOf(rig.shop.resolve("src/feed.go"))))
    waitUntil(timeoutMillis = 5_000) { onAllNodesWithTextCount(dropWord("refused.agent")) == 1 }
    assertEquals(emptyList<String>(), rig.chips())
    // The box is off then, so its words are read where they are kept.
    assertEquals("", Drafts().read(rig.id))
  }

  @Test
  fun `a drop on a thread's row waits until its box is on screen`() = rig { rig ->
    rig.shown = false
    waitForIdle()
    ComposerRequests.dropWhenShown(rig.id, listOf(rig.shop.resolve("src/feed.go"), rig.outside))
    waitForIdle()
    rig.shown = true
    waitUntil(timeoutMillis = 5_000) { rig.chips() == listOf("notes.txt") && text() == "@src/feed.go " }
    assertEquals(emptyList<TranscriptItem.UserMessage>(), rig.said())
  }

  @Test
  fun `a drop before the saved draft is read keeps the words of the draft`() = rig { rig ->
    rig.shown = false
    waitForIdle()
    Drafts().write(rig.id, "Saved words", emptyList())
    // The draft waits for a write that is on its way, and the drop is there first.
    val gate = java.util.concurrent.CountDownLatch(1)
    rig.model.beforeDraftRead = { gate.await(5, java.util.concurrent.TimeUnit.SECONDS) }
    rig.drops.drop(Dropped.Picture(java.awt.image.BufferedImage(4, 4, java.awt.image.BufferedImage.TYPE_INT_ARGB)))
    rig.drops.drop(Dropped.Files(listOf(rig.shop.resolve("src/feed.go"), rig.outside)))
    rig.shown = true
    waitForIdle()
    Thread.sleep(300)
    waitForIdle()
    assertEquals(emptyList<String>(), rig.chips())
    gate.countDown()
    waitUntil(timeoutMillis = 5_000) { rig.chips().size == 2 && text() == "Saved words @src/feed.go " }
    assertEquals(1, rig.chips().count { it == "notes.txt" })
  }

  @Test
  fun `links and a picture of a page go into the box beside what was typed, and nothing is sent`() = rig { rig ->
    onNode(hasSetTextAction()).performTextInput("Use this")
    ComposerRequests.keepWords(rig.id, "https://a.example/")
    ComposerRequests.keepWords(rig.id, "https://b.example/")
    ComposerRequests.keepDropped(rig.id, listOf(rig.outside))
    waitUntil(timeoutMillis = 5_000) { rig.chips() == listOf("notes.txt") && "https://b.example/" in text() }
    assertEquals(listOf("Use", "this", "https://a.example/", "https://b.example/"), text().trim().split(Regex("\\s+")))
    assertEquals(emptyList<TranscriptItem.UserMessage>(), rig.said())
  }

  @Test
  fun `a box that goes away before its draft is read leaves the links and the picture of a page to the next one`() = rig { rig ->
    rig.shown = false
    waitForIdle()
    ComposerRequests.keepWords(rig.id, "https://a.example/")
    ComposerRequests.keepDropped(rig.id, listOf(rig.outside))
    val gate = java.util.concurrent.CountDownLatch(1)
    rig.model.beforeDraftRead = { gate.await(5, java.util.concurrent.TimeUnit.SECONDS) }
    rig.shown = true
    waitForIdle()
    rig.shown = false
    waitForIdle()
    gate.countDown()
    rig.model.beforeDraftRead = null
    rig.shown = true
    waitUntil(timeoutMillis = 5_000) { rig.chips() == listOf("notes.txt") && text().trim() == "https://a.example/" }
    assertEquals(emptyList<TranscriptItem.UserMessage>(), rig.said())
  }

  @Test
  fun `a box that goes away before the file is attached leaves it to the next one`() = rig { rig ->
    val gate = java.util.concurrent.CountDownLatch(1)
    rig.model.afterCopy = { gate.await(5, java.util.concurrent.TimeUnit.SECONDS) }
    rig.drops.drop(Dropped.Files(listOf(rig.shop.resolve("src/feed.go"), rig.outside)))
    waitUntil(timeoutMillis = 5_000) { text() == "@src/feed.go " }
    rig.shown = false
    waitForIdle()
    rig.model.afterCopy = null
    gate.countDown()
    waitForIdle()
    assertEquals(emptyList<String>(), rig.chips())
    rig.shown = true
    waitUntil(timeoutMillis = 5_000) { rig.chips() == listOf("notes.txt") && text() == "@src/feed.go " }
  }

  @Test
  fun `a drop while a message leaves waits for it and does not go with it`() = rig { rig ->
    val gate = java.util.concurrent.CountDownLatch(1)
    rig.model.beforeSubmit = { gate.await(8, java.util.concurrent.TimeUnit.SECONDS) }
    onNode(hasSetTextAction()).performTextInput("pwd")
    waitForIdle()
    onNodeWithContentDescription("Send (⏎)").performClick()
    waitForIdle()
    rig.drops.drop(Dropped.Files(listOf(rig.shop.resolve("src/feed.go"), rig.outside)))
    Thread.sleep(300)
    waitForIdle()
    assertEquals("pwd", text())
    gate.countDown()
    waitUntil(timeoutMillis = 8_000) { text() == "@src/feed.go " && rig.chips() == listOf("notes.txt") }
    waitUntil(timeoutMillis = 5_000) { rig.said().size == 1 }
    assertEquals("pwd" to emptyList<Any>(), rig.said().single().let { it.text to it.attachments })
  }

  @Test
  fun `the box as a target says what a drop does, and keeps its height and its words`() {
    for (mode in listOf(KitMode.Light, KitMode.Dark)) rig(mode) { rig ->
      onNode(hasSetTextAction()).performTextInput("Why does the feed skip the last row?")
      waitForIdle()
      val before = onNode(hasSetTextAction()).fetchSemanticsNode().boundsInRoot
      capturePanel("drop", "box-rest-${mode.name.lowercase()}", 640, 220, "drops")
      rig.drops.over = true
      onNodeWithText(dropWord("box")).assertExists()
      assertEquals(before, onNode(hasSetTextAction()).fetchSemanticsNode().boundsInRoot)
      capturePanel("drop", "box-${mode.name.lowercase()}", 640, 220, "drops")
      rig.drops.over = false
      onNodeWithText(dropWord("box")).assertDoesNotExist()
      assertTrue(text().startsWith("Why does"))
    }
  }

  private fun ComposeUiTest.onAllNodesWithTextCount(words: String) = onAllNodes(androidx.compose.ui.test.hasText(words)).fetchSemanticsNodes().size

  @Test
  fun `Undo of a rewind takes the message out of the box again, unless the user changed it`() = rig { rig ->
    rig.store.append(rig.id, TranscriptItem.UserMessage("t1-u", "Rename the column"))
    fun rewound(): String {
      kotlinx.coroutines.runBlocking { rig.model.rewind("t1-u", restoreFiles = false).join() }
      waitUntil(timeoutMillis = 5_000) { text() == "Rename the column" }
      return rig.store.transcript(rig.id).filterIsInstance<TranscriptItem.Cut>().last().key
    }
    fun undo(cut: String) = kotlinx.coroutines.runBlocking { rig.model.undoRewind(cut).join() }
    undo(rewound())
    waitUntil(timeoutMillis = 5_000) { text() == "" }
    waitUntil(timeoutMillis = 5_000) { Drafts().read(rig.id) == "" }
    val cut = rewound()
    onNode(hasSetTextAction()).performTextInput(" of orders")
    val changed = text()
    undo(cut)
    waitForIdle()
    Thread.sleep(200)
    waitForIdle()
    assertEquals(changed, text())
    assertEquals(0, rig.store.transcript(rig.id).count { it is TranscriptItem.Cut })
  }
}
