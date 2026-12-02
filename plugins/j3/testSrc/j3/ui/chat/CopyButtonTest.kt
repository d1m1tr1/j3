package j3.ui.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The Copy button (board `CopyButton`), the pure part: what it shows in each state. */
class CopyButtonTest {
  @Test
  fun `at rest, under the pointer, after a click for a second and a half, and with the keyboard on it`() {
    assertEquals(CopyLook("Copy", CopyIcon.COPY, CopyTone.REST, ring = false), copyLook(hovered = false, focused = false, copiedAt = null, now = 0))
    assertEquals(CopyLook("Copy", CopyIcon.COPY, CopyTone.HOVER, ring = false), copyLook(hovered = true, focused = false, copiedAt = null, now = 0))
    assertEquals(CopyLook("Copied", CopyIcon.TICK, CopyTone.COPIED, ring = false), copyLook(hovered = true, focused = false, copiedAt = 1_000, now = 2_499))
    // Back after 1.5 s.
    assertEquals(CopyLook("Copy", CopyIcon.COPY, CopyTone.HOVER, ring = false), copyLook(hovered = true, focused = false, copiedAt = 1_000, now = 2_500))
    assertEquals(CopyLook("Copy", CopyIcon.COPY, CopyTone.REST, ring = true), copyLook(hovered = false, focused = true, copiedAt = null, now = 0))
    // A clock that went back: not copied any more.
    assertEquals(CopyLook("Copy", CopyIcon.COPY, CopyTone.REST, ring = false), copyLook(hovered = false, focused = false, copiedAt = 5_000, now = 1_000))
    // A button that names what it copies keeps its name at rest, and says Copied after a click.
    assertEquals(CopyLook("Copy output", CopyIcon.COPY, CopyTone.REST, ring = false), copyLook(hovered = false, focused = false, copiedAt = null, now = 0, label = "Copy output"))
    assertEquals(CopyLook("Copied", CopyIcon.TICK, CopyTone.COPIED, ring = false), copyLook(hovered = false, focused = false, copiedAt = 0, now = 10, label = "Copy output"))
    assertEquals("Copy to clipboard", COPY_TIP)
    assertEquals(1_500L, COPIED_MS)
  }

  @Test
  fun `Codex on 45bcd8a335 - Enter or Space copies once per press, however long it is held`() {
    val keys = CopyKeys()
    assertEquals(true, keys.key(down = true, key = "space"))
    // The key held: the system repeats its press, nothing more is copied.
    assertEquals(false, keys.key(down = true, key = "space"))
    assertEquals(false, keys.key(down = false, key = "space"))
    assertEquals(true, keys.key(down = true, key = "space"))
    // Another key copies nothing.
    assertEquals(false, keys.key(down = true, key = null))
    assertEquals(false, keys.key(down = true, key = "space"))
  }

  @Test
  fun `Codex on 1baaa8ce6e - each key is held on its own, and focus that leaves lets every key go`() {
    val keys = CopyKeys()
    assertEquals(true, keys.key(down = true, key = "space"))
    assertEquals(true, keys.key(down = true, key = "enter"))
    assertEquals(false, keys.key(down = false, key = "enter"))
    // Space is still held: its repeat copies nothing.
    assertEquals(false, keys.key(down = true, key = "space"))
    // Focus leaves while Space is held and it is let go elsewhere: back on the button, Space copies.
    keys.letGo()
    assertEquals(true, keys.key(down = true, key = "space"))
  }

  @Test
  fun `follow-up Codex - Enter and the keypad's Enter are held each on its own`() {
    val keys = CopyKeys()
    assertEquals(true, keys.key(down = true, key = "enter"))
    assertEquals(true, keys.key(down = true, key = "numpad-enter"))
    assertEquals(false, keys.key(down = false, key = "numpad-enter"))
    // Enter is still held: its repeat copies nothing.
    assertEquals(false, keys.key(down = true, key = "enter"))
    // The keys of the keyboard are named each its own; any other key copies nothing.
    assertEquals(listOf("enter", "numpad-enter", "space", null), listOf(androidx.compose.ui.input.key.Key.Enter, androidx.compose.ui.input.key.Key.NumPadEnter, androidx.compose.ui.input.key.Key.Spacebar, androidx.compose.ui.input.key.Key.A).map(::copyKeyName))
  }
}
