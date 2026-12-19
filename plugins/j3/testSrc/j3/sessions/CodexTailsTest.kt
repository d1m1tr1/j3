package j3.sessions

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CodexTailsTest {
  @Test
  fun `opening and reopening Details replays the latest output of this item`() {
    val store = CodexTails()
    store.update("a", TailRead.Text("before opening"))
    val first = store.watch("a")
    val second = store.watch("a")
    val other = store.watch("b")
    assertEquals(TailRead.Text("before opening"), first.value)
    store.update("a", TailRead.Text("old"))
    store.update("a", TailRead.Text("new"))
    store.update("a", null)
    assertEquals(TailRead.Text("new"), second.value)
    assertEquals(TailRead.Empty, other.value)
    store.release("a")
    assertEquals(TailRead.Text("new"), first.value)
    store.release("a")
    assertEquals(TailRead.Empty, first.value)
    assertEquals(TailRead.Text("new"), store.watch("a").value)
    store.update("a", TailRead.Empty)
    assertEquals(TailRead.Empty, store.watch("a").value)
    assertTrue(store.available.value.isEmpty())
  }

  @Test
  fun `oldest output expires without interrupting an open view and closing clears everything`() {
    val store = CodexTails()
    val open = store.watch("old")
    store.update("old", TailRead.Text("first"))
    repeat(RECENT_CODEX_TAILS) { store.update("item-$it", TailRead.Text("next")) }
    assertEquals(RECENT_CODEX_TAILS, store.available.value.size)
    assertFalse("old" in store.available.value)
    assertEquals(TailRead.Text("first"), open.value)
    store.clear()
    assertTrue(store.available.value.isEmpty())
    assertEquals(TailRead.Empty, open.value)
    assertEquals(TailRead.Empty, store.watch("item-0").value)
  }

  @Test
  fun `secrets are masked before replay and oversized lines are not retained`() {
    val token = "0123456789abcdef"
    val store = CodexTails()
    store.update("item", maskedCommandTail("ready\n$token\npassword=hidden\nBearer private\n" + "x".repeat(5_000), listOf(token)))
    val tail = store.available.value.getValue("item")
    assertTrue(tail.text.startsWith("ready\n"))
    for (value in listOf(token, "hidden", "private", "xxxx")) assertFalse(value in tail.text)
    assertEquals(tail, store.watch("item").value)
  }

  @Test
  fun `command output keeps at most 200 cleaned lines and 64 KiB of valid UTF-8`() {
    val lines = commandTail((1..202).joinToString("\r\n") + "\u001b[0m\n")
    assertEquals(TailRead.Text((3..202).joinToString("\n")), lines)
    val text = (commandTail("漢".repeat(40_000) + "done") as TailRead.Text).text
    assertTrue(text.endsWith("done"))
    assertFalse(text.contains('\uFFFD'))
    assertTrue(text.toByteArray().size in TAIL_MAX_BYTES - 2..TAIL_MAX_BYTES)
  }
}
