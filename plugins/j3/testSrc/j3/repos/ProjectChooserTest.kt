package j3.repos

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProjectChooserTest {
  @Test
  fun `a decision made before a pick of the user is dropped`() {
    val chooser = ProjectChooser()
    chooser.pick("/p/a", front = null)
    // The follower looks: thread of B is in front, the chooser is on A.
    val seen = chooser.seen()
    // Meanwhile the user picks C.
    chooser.pick("/p/c", front = "t-b")
    // The follower resumes with the decision it made against A.
    assertFalse(chooser.follow(seen, "/p/b"))
    assertEquals("/p/c", chooser.filter.value)
  }

  @Test
  fun `a decision made against the chooser as it still is applies`() {
    val chooser = ProjectChooser()
    chooser.pick("/p/a", front = null)
    val seen = chooser.seen()
    assertTrue(chooser.follow(seen, "/p/b"))
    assertEquals("/p/b", chooser.filter.value)
  }

  @Test
  fun `the thread in sight at a pick is kept with that pick`() {
    val chooser = ProjectChooser()
    chooser.pick("/p/a", front = "t-a")
    assertEquals("t-a", chooser.seen().frontAtChoice)
  }

  @Test
  fun `forgetting the thread in sight does not undo a newer pick`() {
    val chooser = ProjectChooser()
    chooser.pick("/p/a", front = "t-a")
    val seen = chooser.seen()
    chooser.pick("/p/b", front = "t-b")
    // A look made before the second pick ends; it must not clear the second pick's thread.
    chooser.forgetFront(seen)
    assertEquals("t-b", chooser.seen().frontAtChoice)
  }

  @Test
  fun `forgetting the thread in sight after the same look clears it`() {
    val chooser = ProjectChooser()
    chooser.pick("/p/a", front = "t-a")
    chooser.forgetFront(chooser.seen())
    assertNull(chooser.seen().frontAtChoice)
  }

  @Test
  fun `a look at a thread that is no longer in front decides nothing and forgets nothing`() {
    val chooser = ProjectChooser()
    val a = ThreadRef("t-a", "/p/a")
    val b = ThreadRef("t-b", "/p/b")
    // B is in front; the user picks C. A look at A, from before B came, arrives late.
    chooser.pick("/p/c", front = "t-b")
    assertFalse(chooser.look(a, last = null) { "t-b" })
    assertEquals("t-b", chooser.seen().frontAtChoice)
    // The look at B that follows keeps the pick: it was made with B in sight.
    assertFalse(chooser.look(b, last = a) { "t-b" })
    assertEquals("/p/c", chooser.filter.value)
  }

  @Test
  fun `a look at a thread of another project that came to the front moves the chooser`() {
    val chooser = ProjectChooser()
    chooser.pick("/p/a", front = "t-a")
    val b = ThreadRef("t-b", "/p/b")
    assertTrue(chooser.look(b, last = ThreadRef("t-a", "/p/a")) { "t-b" })
    assertEquals("/p/b", chooser.filter.value)
  }

  @Test
  fun `a switch of tab and a pick made while a look checks what is in front wait for that look and then stand`() {
    val chooser = ProjectChooser()
    chooser.pick("/p/a", front = "t-a")
    val a = ThreadRef("t-a", "/p/x")
    val checking = java.util.concurrent.CountDownLatch(1)
    // The user brings B forward and picks C while the look at A asks what is in front.
    val user = Thread {
      if (checking.await(10, java.util.concurrent.TimeUnit.SECONDS)) chooser.pick("/p/c", front = "t-b")
    }
    user.start()
    chooser.look(a, last = null) {
      checking.countDown()
      // The pick is proved to have begun inside this look: it waits on the chooser until the look is done.
      awaitBlocked(user)
      "t-a"
    }
    user.join(10_000)
    assertFalse(user.isAlive)
    assertEquals("/p/c", chooser.filter.value)
    assertEquals("t-b", chooser.seen().frontAtChoice)
  }

  @Test
  fun `a pick made since the choice was seen brings nothing forward`() {
    val chooser = ProjectChooser()
    chooser.pick("/p/a", front = "t-x")
    val seen = chooser.seen()
    chooser.pick("/p/b", front = "t-x")
    var brought = false
    assertFalse(chooser.bring(seen, frontBefore = "t-x", frontNow = { "t-x" }) { brought = true })
    assertFalse(brought)
  }

  @Test
  fun `a pick of the same project again since the choice was seen brings nothing forward either`() {
    val chooser = ProjectChooser()
    chooser.pick("/p/a", front = "t-x")
    val seen = chooser.seen()
    chooser.pick("/p/a", front = "t-x")
    var brought = false
    assertFalse(chooser.bring(seen, frontBefore = "t-x", frontNow = { "t-x" }) { brought = true })
    assertFalse(brought)
  }

  @Test
  fun `another tab come to the front since the choice brings nothing forward`() {
    val chooser = ProjectChooser()
    chooser.pick("/p/a", front = "t-x")
    val seen = chooser.seen()
    var brought = false
    assertFalse(chooser.bring(seen, frontBefore = "t-x", frontNow = { "t-y" }) { brought = true })
    assertFalse(brought)
  }

  @Test
  fun `a choice that is still the newest, with the same tab in front, brings its thread forward`() {
    val chooser = ProjectChooser()
    chooser.pick("/p/a", front = "t-x")
    val seen = chooser.seen()
    var brought = false
    assertTrue(chooser.bring(seen, frontBefore = "t-x", frontNow = { "t-x" }) { brought = true })
    assertTrue(brought)
    assertEquals("/p/a", chooser.filter.value)
  }

  @Test
  fun `a pick made while the bring checks the front waits for it and then stands`() {
    val chooser = ProjectChooser()
    chooser.pick("/p/a", front = "t-x")
    val seen = chooser.seen()
    val checking = java.util.concurrent.CountDownLatch(1)
    val user = Thread {
      if (checking.await(10, java.util.concurrent.TimeUnit.SECONDS)) chooser.pick("/p/b", front = "t-x")
    }
    user.start()
    var brought = false
    val done = chooser.bring(seen, frontBefore = "t-x", frontNow = {
      checking.countDown()
      awaitBlocked(user)
      "t-x"
    }) { brought = true }
    user.join(10_000)
    assertFalse(user.isAlive)
    assertTrue(done)
    assertTrue(brought)
    // The pick came after the bring: it is the chooser now, and a bring of the first choice that came later would be refused.
    assertEquals("/p/b", chooser.filter.value)
    assertFalse(chooser.bring(seen, frontBefore = "t-x", frontNow = { "t-x" }) {})
  }

  /** Waits until [thread] waits on a monitor: it has begun what it does and cannot go on. A spin, not a sleep. */
  private fun awaitBlocked(thread: Thread) {
    val until = System.nanoTime() + 10_000_000_000L
    while (thread.state != Thread.State.BLOCKED) {
      check(System.nanoTime() < until) { "The other thread never waited on the chooser." }
      Thread.onSpinWait()
    }
  }

  @Test
  fun `a tab change between two tabs that are no threads' brings nothing forward`() {
    val chooser = ProjectChooser()
    // The front is told by the count of tab changes, not by the thread in front: both tabs are files, and no thread.
    val tabs = java.util.concurrent.atomic.AtomicLong(7)
    val seen = chooser.pick("/p/a", front = null)
    val before = tabs.get()
    tabs.incrementAndGet()
    var brought = false
    assertFalse(chooser.bring(seen, frontBefore = before, frontNow = { tabs.get() }) { brought = true })
    assertFalse(brought)
  }

  @Test
  fun `only a thread still of the chosen project is brought forward`() {
    assertTrue(stillOfChoice("/p/a", scratch = false, chosen = "/p/a"))
    assertTrue(stillOfChoice("/p/a/", scratch = false, chosen = "/p/a"))
    // Moved to B while the bring was being decided.
    assertFalse(stillOfChoice("/p/b", scratch = false, chosen = "/p/a"))
    // Its folder was never asked about: not known to be of the choice, so not brought.
    assertFalse(stillOfChoice("/p/a", scratch = null, chosen = "/p/a"))
    assertFalse(stillOfChoice(null, scratch = false, chosen = "/p/a"))
    assertTrue(stillOfChoice("/scratch/x", scratch = true, chosen = NO_PROJECT_FILTER))
  }
}
