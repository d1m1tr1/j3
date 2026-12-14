package j3.palette

import j3.agents.ToolStatus
import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MessageIndexTest {
  private fun user(key: String, text: String) = TranscriptItem.UserMessage(key, text)
  private fun agent(key: String, text: String) = TranscriptItem.AgentMessage(key, text)

  @Test
  fun `messages of the user and of the agent are found, whatever the case`() {
    val index = MessageIndex()
    index.put("A", "Share links", listOf(user("t1-u", "Add expiring share links"), agent("t1-a", "I added the ShareLink class.")))
    assertEquals(
      listOf(PaletteItem.MessageItem("A", "t1-a", "I added the ShareLink class.", "Share links"), PaletteItem.MessageItem("A", "t1-u", "Add expiring share links", "Share links")),
      index.search("SHARE"),
    )
    assertEquals(emptyList<PaletteItem.MessageItem>(), index.search("nothing like this"))
  }

  @Test
  fun `thoughts, tool calls, output and notices are not searched`() {
    val index = MessageIndex()
    index.put("A", "T", listOf(
      TranscriptItem.Thought("t1-t", "needle in a thought"),
      TranscriptItem.ToolCall("t1-tool", "needle tool", "execute", ToolStatus.DONE, output = "needle output"),
      TranscriptItem.Notice("t1-n", "needle notice", false),
    ))
    assertEquals(emptyList<PaletteItem.MessageItem>(), index.search("needle"))
  }

  @Test
  fun `a query of fewer than two characters searches no messages`() {
    val index = MessageIndex()
    index.put("A", "T", listOf(user("t1-u", "a b c")))
    assertEquals(0, index.search("").size)
    assertEquals(0, index.search("a").size)
    assertEquals(0, index.search(" a ").size)
    assertEquals(1, index.search("a b").size)
  }

  @Test
  fun `the snippet is about 80 characters around the first match, on one line`() {
    val index = MessageIndex()
    val before = "word ".repeat(40)
    val after = " tail".repeat(40)
    index.put("A", "T", listOf(agent("t1-a", "${before}the NEEDLE is here\nand a second needle$after")))
    val snippet = index.search("needle").single().snippet
    assertTrue(snippet.contains("NEEDLE"), snippet)
    assertTrue(snippet.startsWith("…") && snippet.endsWith("…"), snippet)
    assertFalse(snippet.contains("\n"), snippet)
    assertTrue(snippet.length in 60..82, "${snippet.length}: $snippet")
    // The match is near the start of what is shown, with some of what comes before it.
    assertTrue(snippet.indexOf("NEEDLE") in 10..40, snippet)
    // A short message is shown whole, and a match at the very start or end has no dots on that side.
    index.put("B", "T", listOf(user("t1-u", "needle"), agent("t1-a", "needle first, " + "then much more text ".repeat(10)), agent("t2-a", "much text first ".repeat(10) + "last needle")))
    val byKey = index.search("needle", limit = 10).filter { it.threadId == "B" }.associate { it.itemKey to it.snippet }
    assertEquals("needle", byKey["t1-u"])
    assertTrue(byKey["t1-a"]!!.startsWith("needle first") && byKey["t1-a"]!!.endsWith("…"), byKey["t1-a"])
    assertTrue(byKey["t2-a"]!!.startsWith("…") && byKey["t2-a"]!!.endsWith("last needle"), byKey["t2-a"])
  }

  @Test
  fun `results are capped, the thread put last first and its newest message first`() {
    val index = MessageIndex()
    index.put("A", "Old", (1..5).map { agent("t$it-a", "needle $it") })
    index.put("B", "New", (1..5).map { agent("t$it-a", "needle $it") })
    assertEquals(listOf("B" to "t5-a", "B" to "t4-a", "B" to "t3-a"), index.search("needle", limit = 3).map { it.threadId to it.itemKey })
    assertEquals(8, index.search("needle").size)
    assertEquals(listOf("B", "B", "B", "B", "B", "A", "A", "A"), index.search("needle").map { it.threadId })
  }

  @Test
  fun `putting a thread again replaces its messages and its title`() {
    val index = MessageIndex()
    index.put("A", "Before", listOf(user("t1-u", "the old words"), agent("t1-a", "an answer")))
    index.put("A", "After", listOf(user("t1-u", "the new words"), agent("t1-a", "an answer")))
    assertEquals(emptyList<PaletteItem.MessageItem>(), index.search("old words"))
    assertEquals(listOf(PaletteItem.MessageItem("A", "t1-u", "the new words", "After")), index.search("new words"))
    assertEquals("After", index.search("answer").single().threadTitle)
  }

  @Test
  fun `a removed thread is not found`() {
    val index = MessageIndex()
    index.put("A", "T", listOf(user("t1-u", "needle")))
    index.put("B", "T", listOf(user("t1-u", "needle")))
    index.remove("A")
    assertEquals(listOf("B"), index.search("needle").map { it.threadId })
    index.remove("unknown")
    assertEquals(1, index.size)
  }

  @Test
  fun `the index keeps a limited number of threads, the ones put last`() {
    val index = MessageIndex(maxThreads = 3)
    for (id in listOf("A", "B", "C", "D")) index.put(id, id, listOf(user("t1-u", "needle")))
    assertEquals(listOf("D", "C", "B"), index.search("needle").map { it.threadId })
    // Put again, a thread counts as put last.
    index.put("B", "B", listOf(user("t1-u", "needle")))
    index.put("E", "E", listOf(user("t1-u", "needle")))
    assertEquals(listOf("E", "B", "D"), index.search("needle").map { it.threadId })
    assertEquals(3, index.size)
  }

  @Test
  fun `a search for threads gives each thread once, by its newest message, and counts only the threads asked about`() {
    val index = MessageIndex()
    index.put("A", "A", listOf(user("t1-u", "needle one"), user("t2-u", "needle two")))
    index.put("B", "B", (1..200).map { user("t$it-u", "needle $it") })
    index.put("C", "C", listOf(user("t1-u", "nothing")))
    index.put("D", "D", listOf(user("t1-u", "the needle")))
    assertEquals(listOf("D" to "t1-u", "B" to "t200-u", "A" to "t2-u"), index.searchThreads("needle", limit = 10).map { it.threadId to it.itemKey })
    // The limit is on threads: a thread with hundreds of hits does not use it up.
    assertEquals(listOf("D", "B"), index.searchThreads("needle", limit = 2).map { it.threadId })
    // Only the threads the list shows: the limit is not spent on the others.
    assertEquals(listOf("A"), index.searchThreads("needle", limit = 1, only = setOf("A", "C")).map { it.threadId })
    assertEquals(emptyList<PaletteItem.MessageItem>(), index.searchThreads("n", limit = 10))
    var asked = 0
    index.searchThreads("no such text", limit = 10) { ++asked <= 5 }
    assertTrue(asked <= 6, "asked $asked times")
  }

  @Test
  fun `a search can be given up between two messages, also in one long thread without a match`() {
    val index = MessageIndex()
    index.put("A", "T", (1..500).map { user("t$it-u", "needle") })
    var asked = 0
    assertTrue(index.search("needle", limit = 1000) { ++asked <= 10 }.size <= 10)
    index.put("B", "T", (1..500).map { user("t$it-u", "nothing") })
    asked = 0
    index.search("needle", limit = 1000) { ++asked <= 10 }
    assertTrue(asked <= 12, "asked $asked times: the search went on through the thread")
  }

  @Test
  fun `text whose lower case has another length is still found and shown`() {
    val index = MessageIndex()
    index.put("A", "T", listOf(user("t1-u", "İİİİİİİİ then the needle")))
    assertTrue(index.search("needle").single().snippet.contains("needle"))
  }

  @Test
  fun `a thread keeps a limited amount of text, its newest messages`() {
    val index = MessageIndex(maxThreadBytes = 200)
    index.put("A", "T", listOf(user("t1-u", "oldest needle " + "x".repeat(30)), user("t2-u", "middle needle " + "y".repeat(30)), agent("t2-a", "newest needle " + "z".repeat(30))))
    assertEquals(listOf("t2-a", "t2-u"), index.search("needle").map { it.itemKey })
    assertTrue(index.chars <= 100, "${index.chars}")
    // One message that is over the limit by itself is cut, and what is kept of it is found.
    index.put("B", "T", listOf(user("t1-u", "start needle " + "x".repeat(500) + " the end")))
    assertEquals(listOf("B"), index.search("start needle").map { it.threadId })
    assertEquals(emptyList<String>(), index.search("the end").map { it.threadId })
    assertTrue(index.chars <= 200, "${index.chars}")
  }

  @Test
  fun `the index keeps a limited amount of text in all, dropping whole threads, the ones put first`() {
    val index = MessageIndex(maxBytes = 500, maxThreadBytes = 200)
    for (id in listOf("A", "B", "C")) index.put(id, id, listOf(user("t1-u", "needle $id " + "x".repeat(80))))
    assertEquals(listOf("C", "B"), index.search("needle").map { it.threadId })
    assertEquals(2, index.size)
    assertTrue(index.chars <= 250, "${index.chars}")
    // Put again, a thread counts as put last, and its text is counted once.
    index.put("B", "B", listOf(user("t1-u", "needle B " + "x".repeat(80))))
    index.put("D", "D", listOf(user("t1-u", "needle D " + "x".repeat(80))))
    assertEquals(listOf("D", "B"), index.search("needle").map { it.threadId })
    assertTrue(index.chars <= 250, "${index.chars}")
    index.remove("B")
    index.remove("D")
    assertEquals(0, index.chars)
    // A search still finds text in a kept thread, whatever the case.
    index.put("E", "E", listOf(agent("t1-a", "The Link expires after seven days")))
    assertEquals("The Link expires after seven days", index.search("the link").single().snippet)
    assertEquals(listOf("E"), index.searchThreads("EXPIRES", 5).map { it.threadId })
  }

  @Test
  fun `the limits are 2 MB of text in all and 64 KB for a thread`() {
    val index = MessageIndex()
    index.put("A", "T", listOf(user("t1-u", "b".repeat(1000)), user("t2-u", "a".repeat(70_000))))
    // Counted as it is kept in memory, at two bytes a character.
    assertEquals(32_768, index.chars)
    for (n in 1..40) index.put("T$n", "T", listOf(user("t1-u", "c".repeat(32_768))))
    assertTrue(index.chars * 2 <= 2 * 1024 * 1024, "${index.chars}")
    assertEquals(32, index.size)
  }

  @Test
  fun `over the limit, the thread that was updated longest ago goes, in whatever order the threads were put`() {
    val index = MessageIndex(maxBytes = 500, maxThreadBytes = 200)
    index.put("A", "A", listOf(user("t1-u", "needle A " + "x".repeat(80))), updatedAt = 30)
    index.put("B", "B", listOf(user("t1-u", "needle B " + "x".repeat(80))), updatedAt = 10)
    index.put("C", "C", listOf(user("t1-u", "needle C " + "x".repeat(80))), updatedAt = 20)
    assertEquals(listOf("C", "A"), index.search("needle").map { it.threadId })
    // The thread just put stays, even when it is the oldest: it is the one that changed.
    index.put("D", "D", listOf(user("t1-u", "needle D " + "x".repeat(80))), updatedAt = 5)
    assertEquals(listOf("D", "A"), index.search("needle").map { it.threadId })
    // The same for the number of threads.
    val few = MessageIndex(maxThreads = 2)
    few.put("A", "A", listOf(user("t1-u", "needle")), updatedAt = 30)
    few.put("B", "B", listOf(user("t1-u", "needle")), updatedAt = 10)
    few.put("C", "C", listOf(user("t1-u", "needle")), updatedAt = 20)
    assertEquals(listOf("C", "A"), few.search("needle").map { it.threadId })
  }

  @Test
  fun `issue 10 - the search of messages gives no hit of a thread of a removed project`() {
    val index = MessageIndex()
    index.put("shop", "In shop", listOf(user("s-u", "fix the price feed")))
    index.put("web", "In web", listOf(user("w-u", "fix the price feed too")))
    val threads = listOf(
      j3.threads.J3Thread("shop", "In shop", "/w/shop", "replay", null, sessionId = null, createdAt = 0, updatedAt = 0),
      j3.threads.J3Thread("web", "In web", "/w/web", "replay", null, sessionId = null, createdAt = 0, updatedAt = 0),
    )
    val only = j3.projects.visibleThreads(threads, setOf("/w/shop")).map { it.id }.toSet()
    assertEquals(listOf("web"), index.searchThreads("price feed", 10, only).map { it.threadId })
  }
}
