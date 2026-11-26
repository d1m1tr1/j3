package j3.review

import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

class ReviewCommentsTest {
  private fun comment(n: Int, path: String, start: Int, end: Int, quote: String, text: String) = ReviewComment("c$n", path, start, end, quote, text)

  @Test
  fun `comments are numbered with their lines and quoted source above the message`() {
    val comments = listOf(
      comment(1, "src/share/ShareLink.kt", 41, 42, "val createdAt: Date,\nval expiresAt: Date,", "Use Instant, not Date, for both fields."),
      comment(2, "db/0042.sql", 7, 7, "create table share_links (", "Add an index on expires_at."),
    )
    assertEquals(
      """
      Review comments on your changes:

      1. src/share/ShareLink.kt lines 41-42
         > val createdAt: Date,
         > val expiresAt: Date,
         Use Instant, not Date, for both fields.

      2. db/0042.sql line 7
         > create table share_links (
         Add an index on expires_at.

      please fix
      """.trimIndent(),
      formatReview(comments, "please fix"),
    )
  }

  @Test
  fun `no comments leaves the message as it is`() {
    assertEquals("  just this  ", formatReview(emptyList(), "  just this  "))
  }

  @Test
  fun `comments without a message end after the last comment`() {
    val text = formatReview(listOf(comment(1, "a.txt", 3, 3, "x", "fix")), "   ")
    assertEquals("Review comments on your changes:\n\n1. a.txt line 3\n   > x\n   fix", text)
  }

  @Test
  fun `a multi line comment keeps its lines indented`() {
    val text = formatReview(listOf(comment(1, "a.txt", 1, 1, "x", "first\nsecond")), "")
    assertTrue(text.endsWith("   first\n   second"), text)
  }

  @Test
  fun `an empty quote is left out`() {
    assertEquals("Review comments on your changes:\n\n1. a.txt line 1\n   fix", formatReview(listOf(comment(1, "a.txt", 1, 1, "", "fix")), ""))
  }

  @Test
  fun `added comments persist per thread and can be removed`() = withTempHome { home ->
    val comments = ReviewComments()
    val first = comments.add("t1", "a.txt", 1, 2, "one\ntwo", "fix")
    comments.add("t1", "b.txt", 5, 5, "x", "rename")
    comments.add("t2", "c.txt", 9, 9, "y", "other thread")
    assertEquals(listOf("a.txt", "b.txt"), ReviewComments().list("t1").map { it.path })
    assertEquals(listOf("c.txt"), ReviewComments().list("t2").map { it.path })
    comments.remove("t1", first.id)
    assertEquals(listOf("b.txt"), ReviewComments().list("t1").map { it.path })
    assertTrue(Files.exists(home.resolve("threads/t1/comments.json")))
  }

  @Test
  fun `a long quote is cut when it is added`() = withTempHome {
    val added = ReviewComments().add("t1", "a.txt", 1, 1, "x".repeat(1_000), "fix")
    assertEquals(400, added.quote.length)
  }

  @Test
  fun `clear removes only the given ids`() = withTempHome {
    val comments = ReviewComments()
    val a = comments.add("t1", "a.txt", 1, 1, "", "a")
    val b = comments.add("t1", "b.txt", 1, 1, "", "b")
    val c = comments.add("t1", "c.txt", 1, 1, "", "c")
    comments.clear("t1", listOf(a.id, c.id))
    assertEquals(listOf(b.id), comments.list("t1").map { it.id })
  }

  @Test
  fun `revision advances on every change`() = withTempHome {
    val comments = ReviewComments()
    val before = comments.revision.value
    val a = comments.add("t1", "a.txt", 1, 1, "", "a")
    comments.remove("t1", a.id)
    assertEquals(before + 2, comments.revision.value)
  }

  @Test
  fun `an unreadable comments file reads as empty`() = withTempHome { home ->
    Files.createDirectories(home.resolve("threads/t1"))
    Files.writeString(home.resolve("threads/t1/comments.json"), "not json")
    assertTrue(ReviewComments().list("t1").isEmpty())
  }
}
