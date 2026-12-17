package j3.sessions

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CodexTailsTest {
  @Test
  fun `only open views keep the latest command output`() {
    val store = CodexTails()
    store.update("a", "not watched")
    val first = store.watch("a")
    val second = store.watch("a")
    val other = store.watch("b")
    assertEquals(TailRead.Empty, first.value)
    store.update("a", "old")
    store.update("a", "new")
    store.update("a", null)
    assertEquals(TailRead.Text("new"), second.value)
    assertEquals(TailRead.Empty, other.value)
    store.release("a")
    assertEquals(TailRead.Text("new"), first.value)
    store.release("a")
    assertEquals(TailRead.Empty, first.value)
    assertEquals(TailRead.Empty, store.watch("a").value)
  }

  @Test
  fun `command output keeps at most 200 cleaned lines and 64 KiB of valid UTF-8`() {
    val store = CodexTails()
    val flow = store.watch("a")
    store.update("a", (1..202).joinToString("\r\n") + "\u001b[0m\n")
    assertEquals(TailRead.Text((3..202).joinToString("\n")), flow.value)
    store.update("a", "漢".repeat(40_000) + "done")
    val text = (flow.value as TailRead.Text).text
    assertTrue(text.endsWith("done"))
    assertFalse(text.contains('\uFFFD'))
    assertTrue(text.toByteArray().size in TAIL_MAX_BYTES - 2..TAIL_MAX_BYTES)
  }
}
