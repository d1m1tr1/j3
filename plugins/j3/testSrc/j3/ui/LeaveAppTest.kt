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

  @Test
  fun `a deactivation by a window event counts only once no window of j3 is active after it`() {
    assertTrue(leaveConfirmed(activeWindowNow = false))
    // A popup or another window of j3 that was opening took the focus meanwhile: j3 was not left.
    assertFalse(leaveConfirmed(activeWindowNow = true))
  }

  @Test
  fun `a popup that opens while j3 is left and no window of j3 is active closes`() {
    // No new leave comes for it: j3 was left before it opened.
    assertTrue(closesWhenOpened(PopupKind.PLATFORM_POPUP, away = true, activeWindowNow = false))
    assertTrue(closesWhenOpened(PopupKind.SWING_MENU, away = true, activeWindowNow = false))
    // In j3, or back in it meanwhile: the popup stays.
    assertFalse(closesWhenOpened(PopupKind.PLATFORM_POPUP, away = false, activeWindowNow = false))
    assertFalse(closesWhenOpened(PopupKind.PLATFORM_POPUP, away = true, activeWindowNow = true))
    // Windows and dialogs stay, as on a leave.
    assertFalse(closesWhenOpened(PopupKind.DIALOG, away = true, activeWindowNow = false))
    assertFalse(closesWhenOpened(PopupKind.FRAME, away = true, activeWindowNow = false))
  }

  @Test
  fun `the state says whether j3 is left now`() {
    val state = LeaveState()
    assertFalse(state.away)
    state.left()
    assertTrue(state.away)
    // A second word of the same leave changes nothing.
    state.left()
    assertTrue(state.away)
    state.back()
    assertFalse(state.away)
  }

  @Test
  fun `one leave per time away, and its sweep only while still away`() {
    val state = LeaveState()
    val first = state.left()
    assertTrue(first != null)
    // The window's event and the platform's word on the same switch: closed once.
    assertEquals(null, state.left())
    assertTrue(state.sweepNow(first!!))
    // Back in j3 before the sweep: popups opened since then stay.
    state.back()
    assertFalse(state.sweepNow(first))
    // Left again at once: a leave of its own, whatever the time since the last one.
    val second = state.left()
    assertTrue(second != null && second != first)
    assertTrue(state.sweepNow(second!!))
    assertFalse(state.sweepNow(first))
  }

  @Test
  fun `a window shown again while j3 is left is looked at as one that opened`() {
    assertTrue(looksAtShown(java.awt.event.ComponentEvent.COMPONENT_SHOWN, isWindow = true, away = true))
    assertFalse(looksAtShown(java.awt.event.ComponentEvent.COMPONENT_SHOWN, isWindow = false, away = true))
    assertFalse(looksAtShown(java.awt.event.ComponentEvent.COMPONENT_SHOWN, isWindow = true, away = false))
    assertFalse(looksAtShown(java.awt.event.ComponentEvent.COMPONENT_MOVED, isWindow = true, away = true))
  }
}
