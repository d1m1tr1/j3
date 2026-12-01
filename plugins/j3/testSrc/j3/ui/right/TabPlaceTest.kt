package j3.ui.right

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TabPlaceTest {
  private class Tab(var stamp: Long = 1, var text: String = "a\nb\nc", var touched: Boolean = false, var gone: Boolean = false) {
    val seen = TabText({ stamp }, { text }, { touched }, { gone })
  }

  @Test
  fun `a place found in a text that stayed as it was is put`() = runBlocking {
    val tab = Tab()
    assertEquals(PlaceFound.Put(2), findPlace(tab.seen, 3) { text -> text.lines().indexOf("b") + 1 })
  }

  @Test
  fun `a caret the user moved while the place was looked for is not moved`() = runBlocking {
    val tab = Tab()
    val found = findPlace(tab.seen, 3) {
      tab.touched = true
      2
    }
    assertEquals(PlaceFound.Touched, found)
  }

  @Test
  fun `a tab the user touched before the look is not looked at`() = runBlocking {
    val tab = Tab(touched = true)
    var looks = 0
    assertEquals(PlaceFound.Touched, findPlace(tab.seen, 3) { looks++; 1 })
    assertEquals(0, looks)
  }

  @Test
  fun `a text that changed under the look is looked at again`() = runBlocking {
    val tab = Tab()
    var looks = 0
    val found = findPlace(tab.seen, 3) { text ->
      if (++looks == 1) {
        tab.stamp = 2
        tab.text = "x\na\nb\nc"
      }
      text.lines().indexOf("b") + 1
    }
    assertEquals(PlaceFound.Put(3), found)
    assertEquals(2, looks)
  }

  @Test
  fun `a text that changes under every look is given up after three and nothing is put`() = runBlocking {
    val tab = Tab()
    var looks = 0
    val found = findPlace(tab.seen, 3) {
      looks++
      tab.stamp++
      1
    }
    assertEquals(PlaceFound.NotFound, found)
    assertEquals(3, looks)
  }

  @Test
  fun `a place that is not in the text is not found`() = runBlocking {
    assertEquals(PlaceFound.NotFound, findPlace(Tab().seen, 3) { null })
  }

  @Test
  fun `a tab that closed under the look is gone`() = runBlocking {
    val tab = Tab()
    assertEquals(PlaceFound.Gone, findPlace(tab.seen, 3) { tab.gone = true; 1 })
  }

  @Test
  fun `a move that came with a key or the pointer is the user's, and no reload from the disk, no move of j3's own, none without a key, and none of the key that asked for the tab`() {
    assertEquals(true, userTouched(input = true, asking = false, external = false, ours = false))
    assertEquals(false, userTouched(input = true, asking = false, external = true, ours = false))
    assertEquals(false, userTouched(input = true, asking = false, external = false, ours = true))
    assertEquals(false, userTouched(input = false, asking = false, external = false, ours = false))
    // The click or the key that asked for the tab is not a move made since.
    assertEquals(false, userTouched(input = true, asking = true, external = false, ours = false))
  }

  @Test
  fun `a key, the pointer and text from an input method are the user's input, and nothing else`() {
    val source = javax.swing.JPanel()
    assertEquals(true, isInput(java.awt.event.KeyEvent(source, java.awt.event.KeyEvent.KEY_PRESSED, 0, 0, java.awt.event.KeyEvent.VK_A, 'a')))
    assertEquals(true, isInput(java.awt.event.MouseEvent(source, java.awt.event.MouseEvent.MOUSE_PRESSED, 0, 0, 1, 1, 1, false)))
    assertEquals(true, isInput(java.awt.event.InputMethodEvent(source, java.awt.event.InputMethodEvent.INPUT_METHOD_TEXT_CHANGED, null, 0, null, null)))
    assertEquals(false, isInput(java.awt.event.InvocationEvent(source) {}))
    assertEquals(false, isInput(null))
  }
}
