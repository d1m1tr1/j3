package j3.ui

import java.awt.event.WindowEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LeaveAppTest {
  @Test
  fun `j3 is left when one of its windows gives the focus to no window of j3`() {
    assertTrue(leavesApp(WindowEvent.WINDOW_DEACTIVATED, oppositeIsOurs = false))
    // Focus going from the frame to a popup or a dialog of j3 stays in j3.
    assertFalse(leavesApp(WindowEvent.WINDOW_DEACTIVATED, oppositeIsOurs = true))
    assertFalse(leavesApp(WindowEvent.WINDOW_ACTIVATED, oppositeIsOurs = false))
    assertFalse(leavesApp(WindowEvent.WINDOW_LOST_FOCUS, oppositeIsOurs = false))
  }

  @Test
  fun `every menu, select, hover and popup closes when j3 is left, and windows stay`() {
    for (kind in PopupKind.entries) {
      val expected = if (kind == PopupKind.FRAME || kind == PopupKind.DIALOG) OnLeave.KEEP else OnLeave.CLOSE
      assertEquals(expected, onLeave(kind), kind.name)
    }
  }

  @Test
  fun `what stays after j3 was left is any popup still showing and any window on top`() {
    val windows = listOf(
      SeenWindow(PopupKind.FRAME, showing = true, onTop = false),
      SeenWindow(PopupKind.DIALOG, showing = true, onTop = false),
      SeenWindow(PopupKind.PLATFORM_POPUP, showing = false, onTop = false),
      SeenWindow(PopupKind.COMPOSE_POPUP, showing = true, onTop = false),
      SeenWindow(PopupKind.DIALOG, showing = true, onTop = true),
    )
    assertEquals(listOf("COMPOSE_POPUP showing", "DIALOG on top"), stayingAfterLeave(windows))
    assertEquals(emptyList<String>(), stayingAfterLeave(windows.filter { !it.onTop && it.kind != PopupKind.COMPOSE_POPUP }))
    // A popup that is hidden but still marked on top counts: it comes back over other apps when shown.
    assertEquals(listOf("SWING_MENU on top"), stayingAfterLeave(listOf(SeenWindow(PopupKind.SWING_MENU, showing = false, onTop = true))))
  }
}
