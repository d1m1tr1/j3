package j3.dev

import j3.ui.DONE_ID
import j3.ui.NEEDS_YOU_ID
import j3.ui.PINNED_ID
import j3.ui.WORKING_ID
import j3.ui.kit.j3PluginFolder
import j3.ui.line2
import j3.ui.stateWord
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.io.path.readText

class ThreadListDevTest {
  @Test
  fun `the samples give frame 3's ten rows in its sections`() {
    val state = ThreadListSamples.frame3State()
    assertEquals(
      listOf(PINNED_ID to listOf("imp"), NEEDS_YOU_ID to listOf("pay", "lay", "flk", "de"), WORKING_ID to listOf("rel", "img"), DONE_ID to listOf("upd", "rev", "tax")),
      state.groups.map { group -> group.id to group.rows.map { it.threadId } },
    )
    val rows = state.groups.flatMap { it.rows }.associateBy { it.threadId }
    assertEquals(listOf("Approval", "Question", "Failed", "Limited", "Working", "Working"), listOf("pay", "lay", "flk", "de", "rel", "img").map { stateWord(rows.getValue(it))?.word })
    assertEquals("Wants to run npm install @pay/sdk@3.2.0", line2(rows.getValue("pay"))?.text)
    assertEquals("Asks: two columns, or one with notes inline?", line2(rows.getValue("lay"))?.text)
    assertEquals("3 tests fail in TerminalTabsTest", line2(rows.getValue("flk"))?.text)
    assertEquals("Usage limit · resets in 1h 12m", line2(rows.getValue("de"))?.text)
    assertEquals("Running ./gradlew :plugins:j3:test --tests 'j3.ui.*' --continue", line2(rows.getValue("rel"))?.text)
    assertEquals("Added the button and 6 tests", line2(rows.getValue("upd"))?.text)
    assertEquals(listOf("2m", "5m", "20m", "", "13h 21m", "4m", "12m", "9m", "2d", "3d"), listOf("pay", "lay", "flk", "de", "rel", "img", "upd", "rev", "tax", "imp").map { rows.getValue(it).time })
    assertTrue(rows.getValue("rel").selected)
    assertTrue(rows.getValue("rev").reviews)
    assertEquals("#41", rows.getValue("tax").prNumber)
    assertEquals(2, rows.getValue("img").children.size)
  }

  @Test
  fun `thread-list-a runs in a dev home only and is a dev command`() {
    assertTrue("thread-list-a" in DEV_HOME_ONLY)
    val commands = j3PluginFolder()!!.resolve("src/j3/dev/DevCommands.kt").readText()
    assertTrue("\"thread-list-a\" -> " in commands)
  }
}
