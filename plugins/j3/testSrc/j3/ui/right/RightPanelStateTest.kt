package j3.ui.right

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RightPanelStateTest {
  private fun state(tab: RightTab = RightTab.CHANGES, changes: Int = 0, scratch: Boolean = false, thread: String? = "A") = RightPanelState(thread, tab, changes, scratch)

  @Test
  fun `a tab is titled by its name, and Changes says how many files changed`() {
    assertEquals(listOf("Changes", "Files", "Terminal", "Details"), RightTab.entries.map { tabTitle(it, state()) })
    assertEquals("Changes · 3", tabTitle(RightTab.CHANGES, state(changes = 3)))
    assertEquals("Changes · 1", tabTitle(RightTab.CHANGES, state(changes = 1)))
    // The count is about Changes only, and none is shown for nothing.
    assertEquals("Files", tabTitle(RightTab.FILES, state(changes = 3)))
    assertEquals("Changes", tabTitle(RightTab.CHANGES, state(changes = 0)))
    assertEquals("Changes", tabTitle(RightTab.CHANGES, state(changes = -1)))
  }

  @Test
  fun `a thread with no project has no Changes tab`() {
    assertEquals(RightTab.entries, tabsFor(state()))
    assertEquals(listOf(RightTab.FILES, RightTab.TERMINAL, RightTab.DETAILS), tabsFor(state(scratch = true)))
    // With no thread there is only the panel that says so.
    assertEquals(listOf(RightTab.DETAILS), tabsFor(state(thread = null)))
  }

  @Test
  fun `the tab is remembered per thread - Changes at first, Details for a thread with no project`() {
    val controller = RightPanelController()
    assertEquals(RightTab.CHANGES, controller.tabOf("A"))
    assertEquals(RightTab.DETAILS, controller.tabOf("S", scratch = true))
    controller.select("A", RightTab.TERMINAL)
    assertEquals(RightTab.TERMINAL, controller.tabOf("A"))
    // Another thread is not touched by it.
    assertEquals(RightTab.CHANGES, controller.tabOf("B"))
    controller.select("B", RightTab.FILES)
    assertEquals(RightTab.TERMINAL, controller.tabOf("A"))
    assertEquals(RightTab.FILES, controller.tabOf("B"))
    // A tab the thread does not have is not the one shown, whatever was asked for.
    controller.select("S", RightTab.CHANGES)
    assertEquals(RightTab.DETAILS, controller.tabOf("S", scratch = true))
    controller.select("S", RightTab.FILES)
    assertEquals(RightTab.FILES, controller.tabOf("S", scratch = true))
  }

  @Test
  fun `what is remembered about a thread that is gone is dropped, and a change is seen by whoever watches`() {
    val controller = RightPanelController()
    controller.select("A", RightTab.FILES)
    controller.select("B", RightTab.TERMINAL)
    assertEquals(mapOf("A" to RightTab.FILES, "B" to RightTab.TERMINAL), controller.selection.value)
    controller.retain(setOf("B", "C"))
    assertEquals(mapOf("B" to RightTab.TERMINAL), controller.selection.value)
    assertEquals(RightTab.CHANGES, controller.tabOf("A"))
  }

  @Test
  fun `what the panel shows follows the thread, its remembered tab and its changes`() {
    val controller = RightPanelController()
    assertEquals(RightPanelState(null, RightTab.DETAILS, 0, false), rightPanelState(null, false, 0, controller))
    assertEquals(RightPanelState("A", RightTab.CHANGES, 3, false), rightPanelState("A", false, 3, controller))
    controller.select("A", RightTab.DETAILS)
    assertEquals(RightPanelState("A", RightTab.DETAILS, 3, false), rightPanelState("A", false, 3, controller))
    assertEquals(RightPanelState("S", RightTab.DETAILS, 0, true), rightPanelState("S", true, 5, controller))
  }
}
