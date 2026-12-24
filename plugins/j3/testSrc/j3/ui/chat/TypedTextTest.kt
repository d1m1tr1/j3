package j3.ui.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Which text of the box may go into a request for the next message: what the user is known to have written, and nothing else (#91). */
class TypedTextTest {
  private val typed = TypedText()

  @Test
  fun `what is typed and a suggestion that is taken are the user's, and changes of them too`() {
    assertEquals("", typed.of(""))
    typed.changed("", "Round")
    typed.changed("Round", "Round it")
    assertEquals("Round it", typed.of("Round it"))
    typed.took("Run the tests")
    typed.changed("Run the tests", "Run the tests now")
    assertEquals("Run the tests now", typed.of("Run the tests now"))
    // The box was emptied for a message that left: what comes next is a new writing.
    typed.changed("", "Next")
    assertEquals("Next", typed.of("Next"))
  }

  @Test
  fun `what was put into the box is not, nor what is written around it, until the box is empty`() {
    // A queued message came back with its review comments.
    assertEquals(null, typed.of("src/App.kt:3 val key = 1"))
    typed.changed("src/App.kt:3 val key = 1", "src/App.kt:3 val key = 1 and more")
    assertEquals(null, typed.of("src/App.kt:3 val key = 1 and more"))
    typed.changed("src/App.kt:3 val key = 1 and more", "")
    typed.changed("", "Mine")
    assertEquals("Mine", typed.of("Mine"))
    // Something was put behind the user's words.
    assertEquals(null, typed.of("Mine @App.kt"))
    typed.changed("Mine @App.kt", "Mine @App.kt please")
    assertEquals(null, typed.of("Mine @App.kt please"))
  }
}
