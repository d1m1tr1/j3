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
    assertEquals("Queued: also update the README", queuedLabel(QueuedMessage("q", "also update the README\nand the changelog")))
    val long = queuedLabel(QueuedMessage("q", "x".repeat(300)))
    assertEquals("Queued: " + "x".repeat(80) + "…", long)
  }

  @Test
  fun `every mode says in one line what it lets through`() {
    assertEquals("Asks before every edit and command", PermissionMode.SUPERVISED.description)
    assertEquals("Edits inside this thread's folder go through; commands ask", PermissionMode.AUTO_ACCEPT_EDITS.description)
    assertEquals("The agent reviews its own actions and asks about risky ones", PermissionMode.AUTO.description)
    assertEquals("Nothing asks", PermissionMode.FULL_ACCESS.description)
  }

  @Test
  fun `a queued message taken back goes into the box behind what is already there`() {
    val shot = j3.agents.Attachment("/x/shot.png", "shot.png", j3.agents.AttachmentKind.IMAGE, "image/png")
    val log = j3.agents.Attachment("/x/error.log", "error.log", j3.agents.AttachmentKind.FILE)
    val queued = QueuedMessage("q", "also update the README\nand the changelog", listOf(shot, log))
    assertEquals(Draft("also update the README\nand the changelog", listOf(shot, log)), editedDraft(Draft(), queued))
    assertEquals(Draft("also update the README\nand the changelog", listOf(shot, log)), editedDraft(Draft("  \n"), queued))
    // What was being typed stays in front, a blank line between; a file in both is there once.
    assertEquals(Draft("first this\n\nalso update the README\nand the changelog", listOf(log, shot)), editedDraft(Draft("first this\n", listOf(log)), queued))
    assertEquals(Draft("typing", listOf(log)), editedDraft(Draft("typing", listOf(log)), QueuedMessage("q", "", emptyList())))
  }

  @Test
  fun `two copies of one file are one attachment when a box and a message meet`() {
    val first = j3.agents.Attachment("/h/threads/t/attachments/copied-1-1/shot.png", "shot.png", j3.agents.AttachmentKind.IMAGE, "image/png", source = "/x/shot.png")
    val second = first.copy(path = "/h/threads/t/attachments/copied-2-1/shot.png")
    assertEquals(listOf(first), editedDraft(Draft("", listOf(first)), QueuedMessage("q", "look", listOf(second))).attachments)
    assertEquals(listOf(second), backInBox(Draft("", listOf(first)), Draft("look", listOf(second))).attachments)
  }

  @Test
  fun `a queued message with files says so`() {
    val log = j3.agents.Attachment("/x/error.log", "error.log", j3.agents.AttachmentKind.FILE)
    assertEquals("Queued: look · error.log", queuedLabel(QueuedMessage("q", "look", listOf(log))))
    assertEquals("Queued: look · 2 attachments", queuedLabel(QueuedMessage("q", "look", listOf(log, log.copy(path = "/y")))))
  }

  @Test
  fun `the newest queued message is the one a key takes back`() {
    assertEquals("q2", newestQueued(listOf(QueuedMessage("q1", "a"), QueuedMessage("q2", "b")))?.id)
    assertEquals(null, newestQueued(emptyList()))
  }

  @Test
  fun `a first message that comes back to the box stands in front of what was typed since, and is there once`() {
    val shot = j3.agents.Attachment("/tmp/shot.png", "shot.png", j3.agents.AttachmentKind.IMAGE)
    val log = j3.agents.Attachment("/tmp/log.txt", "log.txt", j3.agents.AttachmentKind.FILE)
    assertEquals(Draft("fix the paste", listOf(shot)), backInBox(Draft(), Draft("fix the paste", listOf(shot))))
    assertEquals(Draft("fix the paste\n\nand the drop", listOf(shot, log)), backInBox(Draft("and the drop", listOf(log)), Draft("fix the paste", listOf(shot))))
    // The box was not emptied yet: it holds the message once.
    assertEquals(Draft("fix the paste", listOf(shot)), backInBox(Draft("fix the paste", listOf(shot)), Draft("fix the paste", listOf(shot))))
    assertEquals(Draft("typing", listOf(log, shot)), backInBox(Draft("typing", listOf(log)), Draft("", listOf(shot))).let { it.copy(attachments = it.attachments.sortedBy { a -> a.name }) })
  }
}
