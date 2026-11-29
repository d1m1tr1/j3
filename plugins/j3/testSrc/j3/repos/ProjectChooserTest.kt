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
      checking.await()
      chooser.pick("/p/c", front = "t-b")
    }
    user.start()
    chooser.look(a, last = null) {
      checking.countDown()
      Thread.sleep(300)
      "t-a"
    }
    user.join()
    assertEquals("/p/c", chooser.filter.value)
    assertEquals("t-b", chooser.seen().frontAtChoice)
  }
}
