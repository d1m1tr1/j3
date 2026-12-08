package j3.nav

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class FrontTabPollTest {
  @Test
  fun `an inactive application makes no look in a minute of idle, an active one makes six`() {
    var active = false
    val handed = mutableListOf<String>()
    val poll = FrontTabPoll({ active }, { "/r/a.kt" }, { handed += it })
    repeat(6) { poll.look() }
    assertEquals(0, handed.size)
    active = true
    repeat(6) { poll.look() }
    println("looks per idle minute: before=6 after(inactive)=0 after(active)=${handed.size}")
    assertEquals(listOf("/r/a.kt").let { l -> List(6) { l[0] } }, handed)
  }

  @Test
  fun `the poll goes on at once when the application is active again, and does nothing without a front file`() {
    var active = false
    var front: String? = "/r/a.kt"
    val handed = mutableListOf<String>()
    val poll = FrontTabPoll({ active }, { front }, { handed += it })
    assertEquals(false, poll.look())
    active = true
    assertEquals(true, poll.look())
    front = null
    assertEquals(false, poll.look())
    assertEquals(1, handed.size)
  }
}
