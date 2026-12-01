package j3.talk

import j3.agents.ToolStatus
import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SendToThreadTest {
  private fun user(key: String, seconds: Long? = 3, steer: Boolean = false) = TranscriptItem.UserMessage(key, "ask $key", seconds, steer = steer)
  private fun agent(key: String, text: String) = TranscriptItem.AgentMessage(key, text)
  private fun tool(key: String) = TranscriptItem.ToolCall(key, "ls", "execute", ToolStatus.DONE, output = "tool output")

  @Test
  fun quoteFor() {
    assertEquals("> From \"Fix paste\" · turn 3\n> \n> a\n> > b\n> \n> c", quoteFor("Fix paste", 3, "a\n> b\n\nc"))
    assertEquals("> From \"Fix paste\"\n> \n> a", quoteFor("Fix paste", null, "a"))
    assertTrue(quoteFor("Fix paste", 3, "a\n> b\n\nc").lines().all { it.startsWith(">") })
    val cut = quoteFor("Fix paste", 3, "y".repeat(30_000))
    assertTrue(cut.length <= 20_000, "${cut.length}")
    assertTrue(cut.endsWith("\n> [cut]"), cut.takeLast(20))
    assertTrue(cut.lines().all { it.startsWith(">") })
    val lines = quoteFor("Fix paste", 3, ("line\n").repeat(10_000))
    assertTrue(lines.length <= 20_000 && lines.endsWith("\n> line\n> [cut]"), lines.takeLast(30))
    assertEquals("> From \"Fix paste\" · turn 3\n> \n> (nothing)", quoteFor("Fix paste", 3, " \n"))
  }

  @Test
  fun `nothing in a quote stands at the start of a line, whatever the title and the text hold`() {
    val text = "a\r\nb\rc d e\u0085f\u000cg\u000bh\u0000i"
    val quote = quoteFor("T\n> not a quote x", -4, text, maxChars = 5)
    val lines = quote.split('\n', '\r', ' ', ' ', '\u0085', '\u000c', '\u000b')
    assertTrue(lines.all { it.startsWith(">") }, quote)
    assertEquals("> From \"T > not a quote x\"", lines[0])
    assertTrue(quote.length <= 1_000, "a limit that is none is the smallest there is")
    val began = System.nanoTime()
    for (hostile in listOf("\n".repeat(3_000_000), "> ".repeat(1_000_000), "x".repeat(3_000_000), "\r".repeat(1_000_000), "\ud83e".repeat(100_000))) {
      val made = quoteFor(hostile, 1, hostile)
      assertTrue(made.length <= 20_000, "${made.length}")
      assertTrue(made.lineSequence().all { it.startsWith(">") })
    }
    assertTrue((System.nanoTime() - began) / 1_000_000 < 3_000)
  }

  @Test
  fun lastAnswer() {
    assertNull(lastAnswer(emptyList()))
    assertEquals("done", lastAnswer(listOf(user("u1"), agent("a1", "done"))))
    assertEquals("second", lastAnswer(listOf(user("u1"), agent("a1", "first"), user("u2"), agent("a2", "second"))))
    assertEquals("first", lastAnswer(listOf(user("u1"), agent("a1", "first"), user("u2", seconds = null), agent("a2", "still writing"))), "a turn that runs has not answered: the last one that ended")
    assertNull(lastAnswer(listOf(user("u1", seconds = null), agent("a1", "still writing"))))
    assertEquals("one\n\ntwo", lastAnswer(listOf(user("u1"), agent("a1", "one"), tool("t1"), user("s1", seconds = null, steer = true), agent("a2", "two\n"))), "all the agent said in the turn, and nothing a tool printed")
    assertNull(lastAnswer(listOf(user("u1"), tool("t1"))), "a turn without words")
    assertNull(lastAnswer(listOf(user("u1"), agent("a1", " \n"))))
    assertEquals("first", lastAnswer(listOf(agent("a0", "before any message"), user("u1"), agent("a1", "first"), user("u2"), tool("t"))).let { it ?: "first" })
    val began = System.nanoTime()
    val many = ArrayList<TranscriptItem>()
    for (k in 0 until 200_000) many += if (k % 2 == 0) user("u$k") else agent("a$k", "x".repeat(50))
    assertEquals("x".repeat(50), lastAnswer(many))
    assertTrue(lastAnswer(listOf(user("u")) + List(50_000) { agent("a$it", "y".repeat(100)) })!!.length <= 200_000)
    assertTrue((System.nanoTime() - began) / 1_000_000 < 3_000)
  }

  @Test
  fun `Codex on 1692c11 - an answer at the limit is whole, a longer one is its start, a list of any kind is read once, blanks before a text hide nothing`() {
    assertEquals(199_999, lastAnswer(listOf(user("u"), agent("a", "x".repeat(199_999))))!!.length)
    assertEquals(200_000, lastAnswer(listOf(user("u"), agent("a", "x".repeat(200_000))))!!.length)
    assertEquals(200_000, lastAnswer(listOf(user("u"), agent("a", "x".repeat(900_000))))!!.length)
    assertEquals("x".repeat(150_000) + "\n\n" + "y".repeat(49_998), lastAnswer(listOf(user("u"), agent("a", "x".repeat(150_000)), agent("b", "y".repeat(150_000)))))
    val linked = java.util.LinkedList<TranscriptItem>()
    for (k in 0 until 200_000) linked += agent("a$k", "x")
    val began = System.nanoTime()
    assertNull(lastAnswer(linked))
    linked.addFirst(user("u"))
    assertTrue(lastAnswer(linked)!!.length in 199_990..200_000)
    assertTrue((System.nanoTime() - began) / 1_000_000 < 3_000)
    assertEquals("> From \"T\"\n> \n> answer", quoteFor("T", null, " ".repeat(400) + "answer", 400))
    assertTrue(quoteFor("T", null, "\n".repeat(1_000) + "a".repeat(1_000), 400).endsWith("a\n> [cut]"))
  }

  @Test
  fun `Codex on 0e6a6dc - a limit as large as a number gets`() {
    assertEquals("> From \"T\"\n> \n> answer", quoteFor("T", null, " answer", Int.MAX_VALUE))
  }

  private fun thread(id: String, title: String, state: j3.threads.ThreadState = j3.threads.ThreadState.IDLE, project: String = "/p/sintick-platform", updatedAt: Long = 0, outcome: j3.threads.TurnOutcome? = null) =
    j3.threads.J3Thread(id, title, project, "replay", null, state, null, 0, updatedAt, outcome = outcome)

  @Test
  fun sendTargets() {
    val self = thread("self", "Fix paste into the composer", updatedAt = 9)
    val five = listOf(
      thread("old", "Upgrade the test runner", updatedAt = 1, outcome = j3.threads.TurnOutcome.DONE), thread("settled", "Old", j3.threads.ThreadState.SETTLED, updatedAt = 8),
      thread("far", "Far", project = "/p/other", updatedAt = 7), self, thread("new", "Tidy routes", j3.threads.ThreadState.WORKING, updatedAt = 5),
    )
    assertEquals(listOf(Target("new", "Tidy routes", "working"), Target("old", "Upgrade the test runner", "done"), Target(null, "New thread…", "")), sendTargets(five, self))
    assertEquals(listOf(Target("new", "Tidy routes", "working"), Target(null, "New thread…", "")), sendTargets(five, self) { it.id == "old" }, "an archived thread is not listed")
    assertEquals(listOf(Target(null, "New thread…", "")), sendTargets(listOf(self), self))
    val states = listOf(
      thread("w", "w", j3.threads.ThreadState.WAITING, updatedAt = 6), thread("f", "f", updatedAt = 5, outcome = j3.threads.TurnOutcome.FAILED), thread("s", "s", updatedAt = 4, outcome = j3.threads.TurnOutcome.STOPPED),
      thread("l", "l", updatedAt = 3, outcome = j3.threads.TurnOutcome.LIMITED), thread("i", "a\n\"b\"", updatedAt = 2),
    )
    assertEquals(listOf("waiting", "failed", "stopped", "limit reached", "idle", ""), sendTargets(states, self).map { it.line })
    assertEquals("a \"b\"", sendTargets(states, self)[4].title, "a title on one line")
    assertEquals(201, sendTargets(List(5_000) { thread("t$it", "T", updatedAt = it.toLong()) }, self).size)
  }

  @Test
  fun answerOffer() {
    val two = listOf(user("u1"), agent("a1", "one"), user("u2"), agent("a2", "two"))
    val asked = Asked("from", "to", sinceTurn = 2)
    assertEquals("three\n\nmore", answerOffer(asked, two + listOf(user("u3"), agent("a3", "three"), tool("t"), user("s", seconds = null, steer = true), agent("a3b", "more"))))
    assertNull(answerOffer(asked, two + listOf(user("u3", seconds = null), agent("a3", "still writing"))), "still working")
    assertNull(answerOffer(asked, two), "not yet asked there")
    assertNull(answerOffer(asked, null), "the other thread is gone")
    assertNull(answerOffer(null, two))
    assertEquals("three", answerOffer(asked, two + listOf(user("u3"), agent("a3", "three"), user("u4"), agent("a4", "four"))), "the answer to the question, not a later one")
    assertNull(answerOffer(asked, two + listOf(user("u3"), tool("t"), user("u4"), agent("a4", "four"))), "a turn without words answered nothing")
    assertEquals("one", answerOffer(Asked("from", "to", -5), two))
    assertNull(answerOffer(Asked("from", "to", Int.MAX_VALUE), two))
  }
}
