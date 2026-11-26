package j3.ui.chat

import j3.permissions.PermissionMode
import j3.permissions.description
import j3.review.ReviewComment
import j3.sessions.QueuedMessage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ComposerTextTest {
  private fun comment(path: String, from: Int, to: Int, text: String) = ReviewComment("c", path, from, to, "quoted", text)

  @Test
  fun `a comment chip names the file, the lines and the start of the note`() {
    assertEquals("ShareLink.kt:41–44 · “use Instant, not Date”", commentChip(comment("/r/src/share/ShareLink.kt", 41, 44, "use Instant, not Date")))
    assertEquals("ShareLinkTest.kt:12 · “test expiry”", commentChip(comment("ShareLinkTest.kt", 12, 12, "test expiry")))
  }

  @Test
  fun `a long or many-lined note is cut to its first words`() {
    assertEquals("a.kt:1 · “this note goes on and on and on …”", commentChip(comment("a.kt", 1, 1, "this note goes on and on and on and on\nsecond line")))
  }

  @Test
  fun `a queued message shows its first line`() {
    assertEquals("Queued: “also update the README”", queuedLabel(QueuedMessage("q", "also update the README\nand the changelog")))
    val long = queuedLabel(QueuedMessage("q", "x".repeat(300)))
    assertEquals("Queued: “" + "x".repeat(80) + "…”", long)
  }

  @Test
  fun `every mode says in one line what it lets through`() {
    assertEquals("Asks before every edit and command", PermissionMode.SUPERVISED.description)
    assertEquals("Edits inside this thread's folder go through; commands ask", PermissionMode.AUTO_ACCEPT_EDITS.description)
    assertEquals("The agent reviews its own actions and asks about risky ones", PermissionMode.AUTO.description)
    assertEquals("Nothing asks", PermissionMode.FULL_ACCESS.description)
  }
}
