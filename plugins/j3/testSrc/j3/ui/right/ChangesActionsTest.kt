package j3.ui.right

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChangesActionsTest {
  private val keys = mapOf(CHANGES_OPEN to "⌘↓", CHANGES_NEXT to "F7", CHANGES_PREVIOUS to "⇧F7")
  private val all = CHANGES_ACTION_IDS

  private fun List<ActionView>.of(id: String): ActionView = first { it.id == id }

  @Test
  fun `with no file chosen every button is drawn, disabled, and says what to do`() {
    val actions = changesActions(ChangesActionsState(thread = true), keys)
    assertEquals(all, actions.map { it.id })
    assertEquals(emptyList<ActionView>(), actions.filter { it.enabled })
    assertEquals("Open in editor: choose a file first", actions.of(CHANGES_OPEN).reasonWhenDisabled)
    assertEquals("Open in editor: choose a file first", actions.of(CHANGES_OPEN).hover)
    assertEquals("Comment on lines: choose a file first", actions.of(CHANGES_COMMENT).hover)
    assertEquals("Previous change: choose a file first", actions.of(CHANGES_PREVIOUS).hover)
    assertEquals("Next change: choose a file first", actions.of(CHANGES_NEXT).hover)
    assertEquals("Collapse unchanged lines: choose a file first", actions.of(CHANGES_COLLAPSE).hover)
    assertEquals("Diff options: choose a file first", actions.of(CHANGES_OPTIONS).hover)
  }

  @Test
  fun `with a file chosen it opens in the editor, and a comment asks for lines`() {
    val actions = changesActions(ChangesActionsState(thread = true, selected = "a/B.kt", diff = true, next = true), keys)
    assertEquals(all, actions.map { it.id })
    assertEquals(ActionView(CHANGES_OPEN, "openInEditor", "Open in Editor  ⌘↓", true), actions.of(CHANGES_OPEN))
    assertEquals("Open in Editor  ⌘↓", actions.of(CHANGES_OPEN).hover)
    assertFalse(actions.of(CHANGES_COMMENT).enabled)
    assertEquals("Comment on lines: select lines in the diff first", actions.of(CHANGES_COMMENT).hover)
    assertEquals(ActionView(CHANGES_NEXT, "next", "Next Change  F7", true), actions.of(CHANGES_NEXT))
    assertFalse(actions.of(CHANGES_PREVIOUS).enabled)
    assertEquals("Previous change: no change is above the caret", actions.of(CHANGES_PREVIOUS).hover)
    assertEquals(ActionView(CHANGES_COLLAPSE, "collapse", "Collapse Unchanged Lines", true), actions.of(CHANGES_COLLAPSE))
    assertEquals(ActionView(CHANGES_OPTIONS, "options", "Diff Options", true), actions.of(CHANGES_OPTIONS))
  }

  @Test
  fun `an action with no key has its name alone as the tooltip`() {
    val actions = changesActions(ChangesActionsState(thread = true, selected = "a/B.kt", diff = true, previous = true))
    assertEquals("Open in Editor", actions.of(CHANGES_OPEN).tooltip)
    assertEquals("Previous Change", actions.of(CHANGES_PREVIOUS).hover)
    assertEquals("Next change: no change is below the caret", actions.of(CHANGES_NEXT).hover)
    assertEquals("Open in Editor", changesActions(ChangesActionsState(thread = true, selected = "a/B.kt"), mapOf(CHANGES_OPEN to " ")).of(CHANGES_OPEN).tooltip)
  }

  @Test
  fun `folded lines turn the button into the one that shows them`() {
    val actions = changesActions(ChangesActionsState(thread = true, selected = "a/B.kt", diff = true, collapsed = true))
    assertEquals(ActionView(CHANGES_COLLAPSE, "expand", "Show Unchanged Lines", true), actions.of(CHANGES_COLLAPSE))
  }

  @Test
  fun `with lines selected the comment button names them`() {
    fun comment(lines: CommentLines, commenting: Boolean = false) =
      changesActions(ChangesActionsState(thread = true, selected = "a/B.kt", diff = true, lines = lines, commenting = commenting), keys).of(CHANGES_COMMENT)
    assertEquals(ActionView(CHANGES_COMMENT, "comment", "Comment on lines 3–5", true), comment(CommentLines(true, 2, 4)))
    assertEquals("Comment on line 7", comment(CommentLines(true, 6, 6)).hover)
    assertEquals("Comment on lines 1–2 (as it was)", comment(CommentLines(false, 0, 1)).hover)
    val open = comment(CommentLines(true, 2, 4), commenting = true)
    assertFalse(open.enabled)
    assertEquals("Comment on lines 3–5: add or cancel the open comment first", open.hover)
  }

  @Test
  fun `a deleted file has no button that opens it`() {
    val actions = changesActions(ChangesActionsState(thread = true, selected = "gone.txt", deleted = true, diff = true, lines = CommentLines(false, 0, 0)), keys)
    assertEquals(all - CHANGES_OPEN, actions.map { it.id })
    assertEquals("Comment on line 1 (as it was)", actions.of(CHANGES_COMMENT).hover)
    assertTrue(actions.of(CHANGES_COMMENT).enabled)
  }

  @Test
  fun `a file with no text diff still opens, and the buttons of the diff say why they do nothing`() {
    val actions = changesActions(ChangesActionsState(thread = true, selected = "picture.bin"), keys)
    assertTrue(actions.of(CHANGES_OPEN).enabled)
    assertEquals(listOf(CHANGES_OPEN), actions.filter { it.enabled }.map { it.id })
    assertEquals("Comment on lines: this file is not shown as a text diff", actions.of(CHANGES_COMMENT).hover)
    assertEquals("Next change: this file is not shown as a text diff", actions.of(CHANGES_NEXT).hover)
    assertEquals("Previous change: this file is not shown as a text diff", actions.of(CHANGES_PREVIOUS).hover)
    assertEquals("Collapse unchanged lines: this file is not shown as a text diff", actions.of(CHANGES_COLLAPSE).hover)
    assertEquals("Diff options: this file is not shown as a text diff", actions.of(CHANGES_OPTIONS).hover)
  }

  @Test
  fun `a scratch thread and no thread have no toolbar`() {
    // Whatever was chosen before: a thread with no project has no changes to act on.
    assertEquals(emptyList<ActionView>(), changesActions(ChangesActionsState(thread = false, selected = "a/B.kt", diff = true, lines = CommentLines(true, 0, 0)), keys))
    assertEquals(emptyList<ActionView>(), changesActions(ChangesActionsState(thread = false), keys))
  }

  @Test
  fun `every icon is one the window can draw, and every disabled button gives a reason`() {
    val states = listOf(
      ChangesActionsState(thread = true),
      ChangesActionsState(thread = true, selected = "a"),
      ChangesActionsState(thread = true, selected = "a", diff = true),
      ChangesActionsState(thread = true, selected = "a", diff = true, collapsed = true, previous = true, next = true, lines = CommentLines(true, 0, 0)),
      ChangesActionsState(thread = true, selected = "a", diff = true, deleted = true, commenting = true, lines = CommentLines(false, 0, 0)),
    )
    for (state in states) for (view in changesActions(state)) {
      assertTrue(view.icon in CHANGES_ICONS) { "${view.id} has the icon ${view.icon}" }
      if (view.enabled) assertNull(view.reasonWhenDisabled) { view.id } else assertTrue(view.reasonWhenDisabled!!.contains(": ")) { view.id }
    }
  }

  @Test
  fun `the labelled buttons say what they do, and Push says why it is disabled`() {
    assertEquals(listOf(CHANGES_PREVIOUS, CHANGES_NEXT, CHANGES_COMMENT, CHANGES_OPEN, CHANGES_COLLAPSE, CHANGES_OPTIONS), CHANGES_ACTION_IDS)
    assertEquals("Commit the changes in the folder of this thread", commitTooltip())
    assertEquals("Push the branch of this thread. j3 shows what goes where and asks first", pushTooltip(running = false))
    assertEquals("Push: a push of this thread is running. Wait until it ends", pushTooltip(running = true))
  }

  @Test
  fun `a key runs an action only with the focus in Changes and outside the comment box`() {
    val on = ActionView(CHANGES_OPEN, "openInEditor", "Open in Editor", true)
    val off = on.copy(enabled = false, reasonWhenDisabled = "Open in editor: choose a file first")
    assertTrue(changesActionRuns(on, byName = true, focusInChanges = false, typing = false))
    assertTrue(changesActionRuns(on, byName = false, focusInChanges = true, typing = false))
    assertFalse(changesActionRuns(on, byName = false, focusInChanges = false, typing = false))
    assertFalse(changesActionRuns(on, byName = false, focusInChanges = true, typing = true))
    assertFalse(changesActionRuns(off, byName = true, focusInChanges = true, typing = false))
    assertFalse(changesActionRuns(null, byName = true, focusInChanges = true, typing = false))
  }
}
