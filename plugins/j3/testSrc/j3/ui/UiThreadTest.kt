package j3.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class UiThreadTest {
  @Test
  fun `on the UI thread the work is done at once, and nothing is handed on`() {
    val done = ArrayList<String>()
    onUi(true, later = { done += "handed on" }) { done += "work" }
    assertEquals(listOf("work"), done)
  }

  @Test
  fun `off the UI thread the work is handed on whole, and is not done before that thread does it`() {
    val done = ArrayList<String>()
    val handed = ArrayList<() -> Unit>()
    onUi(false, later = { handed += it }) {
      done += "listen"
      done += "read"
    }
    assertEquals(emptyList<String>(), done)
    handed.single()()
    // One piece of work: nothing of the UI thread comes between its steps.
    assertEquals(listOf("listen", "read"), done)
  }
}
