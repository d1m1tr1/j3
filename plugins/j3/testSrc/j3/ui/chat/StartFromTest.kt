package j3.ui.chat

import j3.threads.J3Thread
import j3.threads.ThreadState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class StartFromTest {
  private fun thread(id: String, project: String = "/code/app", updated: Long = 1, title: String = "New thread", branch: String? = null) =
    J3Thread(id, title, project, "claude", null, ThreadState.IDLE, null, 1, updated, branch = branch)

  @Test
  fun `the thread to continue is the one of the same project that was updated last, never itself, never one without a message`() {
    val self = thread("self", updated = 99)
    val old = thread("old", updated = 5)
    val newest = thread("newest", updated = 9)
    val empty = thread("empty", updated = 50)
    val elsewhere = thread("elsewhere", project = "/code/site", updated = 70)
    val all = listOf(old, self, empty, newest, elsewhere)
    val said = setOf("old", "newest", "elsewhere", "self")
    assertEquals(newest, continueCandidate(all, self, { it in said }, scratch = false))
    // The same folder, written with a slash at its end.
    assertEquals(newest, continueCandidate(all, self.copy(projectPath = "/code/app/"), { it in said }, scratch = false))
    assertNull(continueCandidate(listOf(self, empty, elsewhere), self, { it in said }, scratch = false))
    assertNull(continueCandidate(listOf(self), self, { true }, scratch = false))
    // A thread without a project continues none.
    assertNull(continueCandidate(all, self, { it in said }, scratch = true))
  }

  @Test
  fun `the card names the thread, and the branch only while the repository has it`() {
    val source = thread("s", title = "Fix paste into composer", branch = "j3/paste-fix")
    assertEquals(StartCard("Continue “Fix paste into composer”", "Continue with recent messages, active notes and the branch j3/paste-fix", chosen = false), continueCard(source, branchThere = true, chosen = false))
    assertEquals(StartCard("Continue “Fix paste into composer”", "Continue with recent messages and a copy of the active notes", chosen = true), continueCard(source, branchThere = false, chosen = true))
    assertEquals(StartCard("Continue “Notes”", "Continue with recent messages and a copy of the active notes", chosen = false), continueCard(thread("n", title = "Notes"), branchThere = true, chosen = false))
  }

  private val day = 24L * 60 * 60 * 1000
  private val now = 100 * day

  @Test
  fun `prompts that are equal after trimming and folding white space are one prompt`() {
    val firsts = listOf(FirstPrompt("Write the  follow-ups\ndoc", now - day), FirstPrompt("  Write the follow-ups doc ", now - 2 * day), FirstPrompt("Fix the paste", now - 3 * day))
    assertEquals(
      listOf(RecentPrompt("Write the  follow-ups\ndoc", 2, now - day), RecentPrompt("Fix the paste", 1, now - 3 * day)),
      recentPrompts(firsts, box = "", now = now),
    )
  }

  @Test
  fun `a blank prompt, a command, a very long one and the one in the box are not offered`() {
    val firsts = listOf(
      FirstPrompt("  ", now - day), FirstPrompt("/usage", now - day), FirstPrompt(" /clear now", now - day), FirstPrompt("x".repeat(4_001), now - day),
      FirstPrompt("Fix the paste", now - day), FirstPrompt("y".repeat(4_000), now - 2 * day),
    )
    assertEquals(listOf("Fix the paste", "y".repeat(4_000)), recentPrompts(firsts, box = "", now = now).map { it.text })
    assertEquals(listOf("y".repeat(4_000)), recentPrompts(firsts, box = " fix   the paste ".replace("fix", "Fix"), now = now).map { it.text })
    assertEquals(emptyList<RecentPrompt>(), recentPrompts(emptyList(), box = "", now = now))
  }

  @Test
  fun `the prompts are ordered by the uses of the last seven days, then by the latest use, and two are offered`() {
    val firsts = listOf(
      FirstPrompt("old favourite", now - 8 * day), FirstPrompt("old favourite", now - 9 * day), FirstPrompt("old favourite", now - 10 * day),
      FirstPrompt("twice", now - 6 * day), FirstPrompt("twice", now - 2 * day), FirstPrompt("once", now - day), FirstPrompt("once before", now - 3 * day),
    )
    assertEquals(listOf(RecentPrompt("twice", 2, now - 2 * day), RecentPrompt("once", 1, now - day)), recentPrompts(firsts, "", now))
    assertEquals(
      listOf("twice", "once", "once before", "old favourite"),
      recentPrompts(firsts, "", now, limit = 10).map { it.text },
    )
    assertEquals(RecentPrompt("old favourite", 0, now - 8 * day), recentPrompts(firsts, "", now, limit = 10).last())
  }

  @Test
  fun `the card says the prompt, cut at a word, and how often or when it was used`() {
    assertEquals(StartCard("Recent: “Write the follow-ups doc…”", "Used 3 times this week", false), recentCard(RecentPrompt("Write the follow-ups doc for the phase", 3, now - day), now))
    // 28 characters at most between the quotes, the `…` among them: a prompt of 28 is whole, and one of 29 is cut.
    fun label(text: String) = recentCard(RecentPrompt(text, 1, now), now).title.removePrefix("Recent: “").removeSuffix("”")
    assertEquals("x".repeat(28), label("x".repeat(28)))
    assertEquals("x".repeat(27) + "…", label("x".repeat(29)))
    // A character of two code units is not cut in half.
    assertEquals("a".repeat(26) + "…", label("a".repeat(26) + "\uD83D\uDE00bc"))
    for (text in listOf("Write the follow-ups doc for the phase", "Add drag\nand  drop of images onto the composer", "ab ".repeat(30))) assertTrue(label(text).length <= 28, label(text))
    assertEquals(StartCard("Recent: “Fix the paste”", "Used once this week", false), recentCard(RecentPrompt("Fix the paste", 1, now - day), now))
    assertEquals(StartCard("Recent: “Fix the paste”", "Last used 9 days ago", false), recentCard(RecentPrompt("Fix the paste", 0, now - 9 * day), now))
    // Lines and runs of spaces are one space; a word that does not fit is left out, and one long word is cut.
    assertEquals("Recent: “Add drag and drop of images…”", recentCard(RecentPrompt("Add drag\nand  drop of images onto the composer", 1, now), now).title)
    assertEquals("Recent: “" + "a".repeat(27) + "…”", recentCard(RecentPrompt("a".repeat(40), 1, now), now).title)
    assertEquals("Recent: “" + "b".repeat(28) + "”", recentCard(RecentPrompt("b".repeat(28), 1, now), now).title)
  }

  @Test
  fun `a prompt that holds the first line of a handed-over conversation is not offered`() {
    val now = 1_000_000_000_000L
    val firsts = listOf(FirstPrompt("Fix the paste", now - 5), FirstPrompt("see\n${j3.sessions.HANDOFF_START}\n> User: x", now - 1))
    assertEquals(listOf("Fix the paste"), recentPrompts(firsts, box = "", now = now).map { it.text })
  }

  @Test
  fun `the first prompt that is kept is what was typed, cut at 2000 characters without half a character`() {
    assertEquals("Fix the paste", keptFirstPrompt("  Fix the paste \n"))
    assertEquals("a".repeat(2_000), keptFirstPrompt("a".repeat(2_500)))
    assertEquals("a" + "\uD83D\uDE00".repeat(999), keptFirstPrompt("a" + "\uD83D\uDE00".repeat(1_200)))
    val comment = j3.review.ReviewComment("c1", "src/Box.kt", 3, 3, "val a = 1", "rename this")
    assertEquals("Write the doc", keptFirstPrompt(j3.review.formatReview(listOf(comment), "Write the doc")))
    // The first line of a handed-over conversation anywhere in what was typed, also behind the cut: nothing is kept.
    assertEquals("", keptFirstPrompt("a".repeat(2_100) + j3.sessions.HANDOFF_START))
  }

  @Test
  fun `of the prompts that were read, those of a thread that is gone or in another project by now are not offered`() {
    val read = listOf("a" to FirstPrompt("one", 1), "b" to FirstPrompt("two", 2), "c" to FirstPrompt("three", 3))
    val projects = mapOf("a" to "/code/app/", "b" to "/code/other")
    assertEquals(listOf(FirstPrompt("one", 1)), stillOffered(read, "/code/app") { projects[it] })
  }
}

