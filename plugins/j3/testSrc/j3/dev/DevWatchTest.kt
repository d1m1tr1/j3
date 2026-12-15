package j3.dev

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

class DevWatchTest {
  @Test
  fun `a command that ends in time reports nothing`() = runBlocking {
    val said = CopyOnWriteArrayList<String>()
    withTimeout(10_000) { coroutineScope { watched(this, "quick", 5_000, { m, _ -> said.add(m) }) {} } }
    assertEquals(emptyList<String>(), said.toTypedArray().asList())
  }

  @Test
  fun `a command that throws is reported, an error too`() = runBlocking {
    val said = CopyOnWriteArrayList<String>()
    withTimeout(10_000) {
      coroutineScope {
        watched(this, "broken", 5_000, { m, e -> said.add("$m / ${e?.javaClass?.simpleName}") }) { throw NoClassDefFoundError("j3/Missing") }
      }
    }
    assertEquals(listOf("j3 dev broken: failed: j3/Missing / NoClassDefFoundError"), said.toTypedArray().asList())
  }

  @Test
  fun `a command that hangs is reported and the reader goes on`() = runBlocking {
    val said = CopyOnWriteArrayList<String>()
    val never = CompletableDeferred<Unit>()
    withTimeout(10_000) {
      val scope = launch {
        coroutineScope { watched(this, "stuck", 50, { m, _ -> said.add(m) }) { never.await() } }
      }
      while (said.isEmpty()) kotlinx.coroutines.delay(10)
      assertTrue(said.single().startsWith("j3 dev stuck: still running after"), said.toString())
      scope.cancelAndJoin()
    }
  }

  @Test
  fun `a dev command has a minute, and the commands that take longer have their own time`() {
    assertEquals(60_000L, devLimitMs("frame"))
    assertEquals(60_000L, devLimitMs("background"))
    assertEquals(180_000L, devLimitMs("background-shots"))
    assertEquals(240_000L, devLimitMs("background-real"))
    // The pictures of an own turn are of two themes. A real run waits for the command of the agent and for its own turn.
    assertEquals(60_000L, devLimitMs("own-turn"))
    assertEquals(180_000L, devLimitMs("own-turn-shots"))
    assertEquals(180_000L, devLimitMs("pictures"))
    assertEquals(300_000L, devLimitMs("own-turn-real"))
    assertEquals(300_000L, devLimitMs("own-turn-real-supervised"))
    assertEquals(60_000L, devLimitMs("subagents"))
    assertEquals(240_000L, devLimitMs("subagents-shots"))
    assertEquals(300_000L, devLimitMs("worklog-shots"))
    // The start of the agent, the subagent of 20 seconds and the last answer, each with its own limit.
    assertEquals(420_000L, devLimitMs("subagents-real"))
    // The six frames of #25 in two themes, with three started threads and a 30 s turn each: dev-clean waits for it.
    assertEquals(300_000L, devLimitMs("p25-start"))
    // `net-watch` has its seconds and a minute more.
    assertEquals(90_000L, devLimitMs("net-watch 30"))
  }

  @Test
  fun `what a thread shows of an own turn is said in words of j3 only`() {
    val user = j3.threads.TranscriptItem.UserMessage("t1-u", "go")
    val started = j3.threads.TranscriptItem.AgentMessage("t1-m1", "started")
    val notice = j3.threads.TranscriptItem.CommandEnded("bg-end-t1-tool-b", "sleep 15; echo x", "finished", 0, 15)
    val call = j3.threads.TranscriptItem.ToolCall("t1-o1-tool-w", "echo woke > woke.txt", "execute", j3.agents.ToolStatus.DONE)
    val ended = j3.threads.TranscriptItem.AgentMessage("t1-o1-m1", "ended")
    val seen = ownTurnSeen(listOf(user, started, notice, call, ended), "echo woke > woke.txt")
    assertEquals(OwnTurnSeen(notice = "finished", noticeFirst = true, continued = true, command = true, answer = "ended", card = false), seen)
    assertEquals("notice=finished noticeFirst=true continued=true command=true answer=ended card=false", seen.words())
    // The notice after the work, another command, and an answer of many words: the answer is not said.
    val other = call.copy(title = "rm -rf x")
    val late = ownTurnSeen(listOf(user, started, other, ended.copy(text = "I ran it. All good."), notice), "echo woke > woke.txt")
    assertEquals(OwnTurnSeen("finished", noticeFirst = false, continued = true, command = false, answer = "other", card = false), late)
    // No own turn, and no notice.
    assertEquals(OwnTurnSeen(null, noticeFirst = false, continued = false, command = false, answer = "none", card = false), ownTurnSeen(listOf(user, started), "x"))
    // A request of the own turn that the user answered is a card. One that the mode answered is none.
    val asked = j3.threads.TranscriptItem.Permission("perm-r2", "t1-o1-tool-w", "echo woke > woke.txt", emptyList(), chosenId = "allow", resolved = true)
    assertEquals(true, ownTurnSeen(listOf(user, started, notice, call, asked, ended), "echo woke > woke.txt").card)
    assertEquals(false, ownTurnSeen(listOf(user, started, notice, call, asked.copy(automatic = true), ended), "echo woke > woke.txt").card)
    assertEquals(false, ownTurnSeen(listOf(user, started, notice, asked.copy(key = "perm-r1", toolCallKey = "t1-tool-w"), call, ended), "echo woke > woke.txt").card)
  }

  @Test
  fun `final review - the summary of an own turn says no word of the agent, only fixed words of j3`() {
    val user = j3.threads.TranscriptItem.UserMessage("t1-u", "go")
    val notice = j3.threads.TranscriptItem.CommandEnded("bg-end-t1-tool-b", "sleep 15; echo x", "finished", 0, 15)
    fun answer(text: String) = ownTurnSeen(listOf(user, j3.threads.TranscriptItem.AgentMessage("t1-o1-m1", text)), "x").answer
    assertEquals("ended", answer("ended"))
    assertEquals("ended", answer(" ended\n"))
    // A short word of letters can be a name of the account. It is not said.
    for (word in listOf("Dmitri", "acme", "Ended", "started", "ok")) assertEquals("other", answer(word), word)
    assertEquals("none", answer(""))
    // The state of a notice is said only when it is a word of j3.
    fun state(word: String) = ownTurnSeen(listOf(user, notice.copy(state = word)), "x").notice
    for (word in listOf("finished", "failed", "stopped", "gone")) assertEquals(word, state(word))
    for (word in listOf("Dmitri", "acme", "a b", "")) assertEquals("other", state(word), word)
  }

  @Test
  fun `Codex on ee0018c7179e - the command of a call counts and not its title, and work of a prompt is no own turn`() {
    val user = j3.threads.TranscriptItem.UserMessage("t1-u", "go")
    val asked = "echo woke > woke.txt"
    // The call has another title. Its command is the one that was asked for.
    val named = j3.threads.TranscriptItem.ToolCall("t1-o1-tool-w", "Terminal", "execute", j3.agents.ToolStatus.DONE, command = asked)
    assertEquals(true, ownTurnSeen(listOf(user, named), asked).command)
    // The title is the command that was asked for. The command that ran is another one.
    val other = j3.threads.TranscriptItem.ToolCall("t1-o1-tool-w", asked, "execute", j3.agents.ToolStatus.DONE, command = "rm -rf x")
    assertEquals(false, ownTurnSeen(listOf(user, other), asked).command)
    // Work of the prompt that a notice split is continued for the chat. It is no own turn.
    val first = j3.threads.TranscriptItem.ToolCall("t1-tool-1", "a", "execute", j3.agents.ToolStatus.DONE)
    val notice = j3.threads.TranscriptItem.Notice("t1-n1", "A notice.", false)
    val second = j3.threads.TranscriptItem.ToolCall("t1-tool-2", "b", "execute", j3.agents.ToolStatus.DONE)
    val split = listOf(user, first, notice, second)
    assertEquals(true, j3.ui.chat.chatBlocks(split, turnRunning = false).any { it is j3.ui.chat.ChatBlock.Activity && it.continued })
    assertEquals(false, ownTurnSeen(split, asked).continued)
  }
}
