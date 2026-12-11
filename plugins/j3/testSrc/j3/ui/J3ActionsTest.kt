package j3.ui

import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TurnOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class J3ActionsTest {
  private val rows = listOf("A", "B", "C")

  @Test
  fun `the next and the previous thread are the neighbours in the list as shown, round and round`() {
    assertEquals("B", neighbourThread(rows, "A", forward = true))
    assertEquals("C", neighbourThread(rows, "B", forward = true))
    assertEquals("A", neighbourThread(rows, "C", forward = true))
    assertEquals("C", neighbourThread(rows, "A", forward = false))
    assertEquals("A", neighbourThread(rows, "B", forward = false))
  }

  @Test
  fun `with no thread in front, or one that is not in the list, next is the first and previous the last`() {
    assertEquals("A", neighbourThread(rows, null, forward = true))
    assertEquals("C", neighbourThread(rows, null, forward = false))
    assertEquals("A", neighbourThread(rows, "gone", forward = true))
    assertEquals("C", neighbourThread(rows, "gone", forward = false))
  }

  @Test
  fun `there is no neighbour in an empty list or beside the only thread`() {
    assertNull(neighbourThread(emptyList(), "A", forward = true))
    assertNull(neighbourThread(emptyList(), null, forward = false))
    assertNull(neighbourThread(listOf("A"), "A", forward = true))
    assertNull(neighbourThread(listOf("A"), "A", forward = false))
    assertEquals("A", neighbourThread(listOf("A"), null, forward = true))
  }

  @Test
  fun `the rows of the list are taken group by group, as they are shown`() {
    val state = ThreadsPanelState(listOf(
      ThreadGroup("Working", listOf(ThreadRow("W", "w", ""))),
      ThreadGroup("alpha", listOf(ThreadRow("A", "a", ""), ThreadRow("B", "b", ""))),
      ThreadGroup("Settled", listOf(ThreadRow("S", "s", ""))),
    ))
    assertEquals(listOf("W", "A", "B", "S"), shownThreadIds(state))
    // A closed group shows no rows, so Next does not go into it.
    assertEquals(listOf("W", "A", "B"), shownThreadIds(state, collapsed = setOf("Settled")))
    assertEquals(listOf("S"), shownThreadIds(state, collapsed = setOf("Working", "alpha")))
    // A search shows what it finds, also in a closed group, and nothing else.
    assertEquals(listOf("B"), shownThreadIds(state, query = "b"))
    assertEquals(listOf("S"), shownThreadIds(state, query = " S ", collapsed = setOf("Settled")))
    assertEquals(emptyList<String>(), shownThreadIds(state, query = "nothing"))
  }

  @Test
  fun `an action acts on the thread in front only when what is known about it is about that thread`() {
    val known = FrontThread("A", "/x/alpha", canSettle = true, canStop = false)
    assertEquals(known, currentFront(known, "A"))
    // The tab changed a moment ago and what is known is still about the tab before.
    assertNull(currentFront(known, "B"))
    assertNull(currentFront(known, null))
    assertNull(currentFront(null, "A"))
  }

  private fun thread(state: ThreadState, project: String = "/x/alpha") = J3Thread("A", "Title", project, "replay", null, state, null, 0, 0)

  @Test
  fun `what can be done with the thread in front follows its state`() {
    assertNull(frontThread(null))
    val idle = frontThread(thread(ThreadState.IDLE))!!
    assertEquals(FrontThread("A", project = "/x/alpha", canSettle = true, canStop = false), idle)
    assertEquals(FrontThread("A", "/x/alpha", canSettle = true, canStop = false), frontThread(thread(ThreadState.IDLE).copy(outcome = TurnOutcome.FAILED, finishedAt = 5)))
    // The menu offers Settle for an idle thread only; so does the key.
    assertEquals(FrontThread("A", "/x/alpha", canSettle = false, canStop = true), frontThread(thread(ThreadState.WORKING)))
    assertEquals(FrontThread("A", "/x/alpha", canSettle = false, canStop = true), frontThread(thread(ThreadState.WAITING)))
    assertEquals(FrontThread("A", "/x/alpha", canSettle = false, canStop = false, canArchive = true), frontThread(thread(ThreadState.SETTLED)))
    // Archive Thread, as the menu offers it: a settled thread that is not archived yet.
    assertEquals(false, frontThread(thread(ThreadState.SETTLED).copy(archivedAt = 5))!!.canArchive)
    // Nothing here asks the file system: a folder that does not exist is taken as it is written.
    assertEquals("/no/such/folder", frontThread(thread(ThreadState.IDLE, "/no/such/folder"))!!.project)
  }

  @Test
  fun `a key that j3 gives a meaning in its window runs the j3 action first, and the others stay behind it`() {
    // ⌘K: the platform's Commit and j3's palette.
    assertEquals(KeyOrder(listOf(1)), keyOrder(listOf("CheckinProject", "j3.Palette", null)))
    assertEquals(KeyOrder(listOf(0)), keyOrder(listOf("j3.NewThread", "NewElement")))
    for (id in listOf("j3.Palette", "j3.NewThread", "j3.NewThreadInProject", "j3.SettleThread", "j3.NextThread", "j3.PreviousThread", "j3.FocusComposer",
                      "j3.StopTurn", "j3.ToggleThreads", "j3.ToggleFiles", "j3.ToggleChanges", "j3.ToggleTerminal", "j3.ToggleGitLog", "j3.PinThread", "j3.ModelPicker", "j3.MarkUnread",
                      "j3.TogglePlan", "j3.ToggleDetails", "j3.ToggleUsages")) {
      assertEquals(KeyOrder(listOf(1)), keyOrder(listOf("Other", id)), id)
    }
  }

  @Test
  fun `keys that j3 shares with the platform, and keys without a j3 action, are left as they are`() {
    assertNull(keyOrder(listOf("Find", "Replace")))
    assertNull(keyOrder(emptyList()))
    // Find in Thread and Comment for Agent are only there in their own places: elsewhere the platform's action must run.
    assertNull(keyOrder(listOf("Find", "j3.FindInThread")))
    assertNull(keyOrder(listOf("j3.CommentForAgent", "Other")))
    // A j3 action alone needs no ordering.
    assertNull(keyOrder(listOf("j3.Palette")))
    assertFalse(ownsItsKey("j3.FindInThread"))
    // In a modal window (a file chooser, the settings) the j3 actions do not run, so the key stays the window's own.
    assertNull(keyOrder(listOf("FileChooser.NewFolder", "j3.NewThread"), inModalWindow = true))
    assertEquals(KeyOrder(listOf(1)), keyOrder(listOf("FileChooser.NewFolder", "j3.NewThread"), inModalWindow = false))
    assertTrue(ownsItsKey("j3.StopTurn"))
  }

  // The palette, and every window that has a key: Plan, Details and Usages with their numbers too.
  private val everywhere = setOf(J3Key.PALETTE) + j3.ui.windows.WINDOW_KEYS.map { J3Key.of(it.action)!! }

  @Test
  fun `a j3 key is promoted only while its action can run, and in an editor, a terminal or a diff only the palette and layout keys`() {
    assertEquals(19, J3Key.entries.size)
    for (key in J3Key.entries) {
      for (focus in FocusKind.entries) {
        // A j3 action that cannot run now never takes the key from the platform.
        assertFalse(promote(j3ActionEnabled = false, key, focus), "$key $focus disabled")
        val expected = when (focus) {
          FocusKind.CHAT, FocusKind.OTHER -> true
          FocusKind.TEXT_EDITOR, FocusKind.TERMINAL, FocusKind.DIFF -> key in everywhere
        }
        assertEquals(expected, promote(j3ActionEnabled = true, key, focus), "$key $focus enabled")
      }
    }
    assertEquals(J3Key.FOCUS_COMPOSER, J3Key.of("j3.FocusComposer"))
    assertEquals(J3Key.MODEL_PICKER, J3Key.of("j3.ModelPicker"))
    assertNull(J3Key.of("j3.FindInThread"))
    assertNull(J3Key.of(null))
  }

  @Test
  fun `a disabled j3 action leaves the key to the platform`() {
    // ⌘L with no thread in front: Go to Line stays.
    assertNull(keyOrder(listOf("GotoLine", "j3.FocusComposer"), focus = FocusKind.OTHER) { false })
    assertNull(keyOrder(listOf("GotoLine", "j3.FocusComposer"), focus = FocusKind.CHAT) { false })
    assertEquals(KeyOrder(listOf(1)), keyOrder(listOf("GotoLine", "j3.FocusComposer"), focus = FocusKind.CHAT) { true })
    // Asked only about the j3 action.
    val asked = mutableListOf<String>()
    keyOrder(listOf("GotoLine", "j3.FocusComposer", null), focus = FocusKind.OTHER) { asked += it; true }
    assertEquals(listOf("j3.FocusComposer"), asked)
  }

  @Test
  fun `in an editor, a terminal and a diff the platform's actions for a key go before the j3 action`() {
    for (focus in listOf(FocusKind.TEXT_EDITOR, FocusKind.TERMINAL, FocusKind.DIFF)) {
      // ⌘L in a file: Go to Line first; the j3 action is left as what runs when nothing of the platform can.
      assertEquals(KeyOrder(listOf(0, 2)), keyOrder(listOf("GotoLine", "j3.FocusComposer", "Other"), focus = focus) { true }, "$focus")
      assertEquals(KeyOrder(listOf(1)), keyOrder(listOf("j3.NewThread", "Generate"), focus = focus) { false }, "$focus")
      // The palette and the layout keys are j3's there too, while they can run.
      assertEquals(KeyOrder(listOf(1)), keyOrder(listOf("CheckinProject", "j3.Palette"), focus = focus) { true }, "$focus")
      assertEquals(KeyOrder(listOf(0)), keyOrder(listOf("j3.ToggleTerminal", "EditorJoinLines"), focus = focus) { true }, "$focus")
      assertEquals(KeyOrder(listOf(0)), keyOrder(listOf("CheckinProject", "j3.Palette"), focus = focus) { false }, "$focus")
      assertNull(keyOrder(listOf("CheckinProject", "j3.Palette"), inModalWindow = true, focus = focus) { true })
    }
  }

  @Test
  fun `no action is ever taken off a key - a j3 action that stops being enabled after the order was made leaves the others to run`() {
    // ⌘. while a turn runs: Stop first. The turn can end before the key is acted on, and then the platform's action is still there.
    val order = keyOrder(listOf("CollapseSelection", "j3.StopTurn"), focus = FocusKind.CHAT) { true }!!
    assertEquals(listOf(1), order.first)
    assertEquals(listOf(1, 0), order.tried(2))
    assertEquals(listOf(0, 2, 1), keyOrder(listOf("GotoLine", "j3.FocusComposer", "Other"), focus = FocusKind.DIFF) { true }!!.tried(3))
  }

  @Test
  fun `a key of the window that has the focus goes before the palette, and the palette keeps the key in the keymap`() {
    // The commit key of Changes is registered on that window: with the focus there it is among the actions of the key, with no id.
    assertEquals(KeyOrder(listOf(0)), keyOrder(listOf(null, "j3.Palette"), ofWindow = listOf(0)))
    assertEquals(KeyOrder(listOf(1)), keyOrder(listOf("j3.Palette", null), focus = FocusKind.TEXT_EDITOR, ofWindow = listOf(1)))
    // Everywhere else the key is the palette's.
    assertEquals(KeyOrder(listOf(0)), keyOrder(listOf("j3.Palette", "CheckinProject")))
    assertNull(keyOrder(listOf(null, "j3.Palette"), inModalWindow = true, ofWindow = listOf(0)))
    val plugin = javaClass.classLoader.getResources("META-INF/plugin.xml").asSequence().map { it.readText() }.first { "<id>j3</id>" in it }
    val palette = Regex("""<action id="j3\.Palette".*?</action>""", RegexOption.DOT_MATCHES_ALL).find(plugin)!!.value
    assertTrue("""<keyboard-shortcut keymap="Mac OS X 10.5+" first-keystroke="meta K" replace-all="true"/>""" in palette)
    assertTrue("""<keyboard-shortcut keymap="${'$'}default" first-keystroke="control K"/>""" in palette)
    // No other action of j3 takes the key in the keymap.
    assertEquals(1, Regex("""first-keystroke="meta K"""").findAll(plugin).count())
  }

  @Test
  fun `the menu of the Group and sort button lists Filter, Locate open thread and Group by project, in that order`() {
    assertEquals(listOf("Filter…", "Locate open thread", "Group by project"), listMenu(grouped = false).map { it.text })
    assertEquals(listOf("Filter…", "Locate open thread", "Group by project"), listMenu(grouped = true).map { it.text })
  }

  @Test
  fun `only Group by project has a check state, and it follows the grouping`() {
    assertEquals(listOf(null, null, false), listMenu(grouped = false).map { it.checked })
    assertEquals(listOf(null, null, true), listMenu(grouped = true).map { it.checked })
  }

  @Test
  fun `the Group and sort button says in its name that a filter is on`() {
    assertEquals("Group and sort", groupAndSortName(filtering = false))
    assertEquals("Group and sort, filter on", groupAndSortName(filtering = true))
  }

  @Test
  fun `the title row of the thread list is hidden while the window is docked or sliding, and shown while it has a window of its own`() {
    val shown = com.intellij.openapi.wm.ToolWindowType.entries.associateWith { titleRowShown(it) }
    assertEquals(
      mapOf(
        com.intellij.openapi.wm.ToolWindowType.DOCKED to false, com.intellij.openapi.wm.ToolWindowType.SLIDING to false,
        com.intellij.openapi.wm.ToolWindowType.FLOATING to true, com.intellij.openapi.wm.ToolWindowType.WINDOWED to true,
      ),
      shown,
    )
  }

  @Test
  fun `Cmd+N in the tree of Files makes a file, and everywhere else a thread`() {
    // The tree's act is a key of its window: with the focus in the tree it goes first, the thread's after it.
    assertEquals(listOf(0, 1), keyOrder(listOf(null, "j3.NewThread"), ofWindow = listOf(0))!!.tried(2))
    // With the focus elsewhere the tree's act is not among those the key finds: the thread's is the platform's first.
    assertEquals(KeyOrder(listOf(0)), keyOrder(listOf("j3.NewThread", "NewElement")))
  }
}
