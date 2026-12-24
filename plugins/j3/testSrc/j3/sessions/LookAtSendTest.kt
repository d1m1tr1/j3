package j3.sessions

import j3.agents.AgentDefinitions
import j3.agents.AgentLooks
import j3.agents.Answer
import j3.agents.Install
import j3.agents.InstallWay
import j3.agents.LOOK_EVERY_MS
import j3.agents.agentTest
import j3.agents.replay.ReplayAgent
import j3.settings.AgentNotices
import j3.settings.AgentVersions
import j3.settings.CliInfo
import j3.settings.MessageLooks
import j3.settings.ProgramFacts
import j3.settings.offerOf
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/** One look for a new version when the user sends a message (#90, Task 15): how often, for which agent, and who says it. No address is asked. */
class LookAtSendTest {
  private val installs = mapOf("claude" to Install(InstallWay.CLAUDE_INSTALLER), "codex" to Install(InstallWay.NPM, "@openai/codex"), "gemini" to null)

  /** What a j3 has: with the same [file] another one is a new start. */
  private inner class App(val scope: CoroutineScope, file: Path) {
    @Volatile var clock = 1_800_000_000_000L
    @Volatile var on = true
    @Volatile var answer: Answer = Answer.Body("2.1.357\n")
    @Volatile var gate: CompletableDeferred<Unit>? = null
    @Volatile var claude: j3.agents.ClaudeUpdates? = j3.agents.ClaudeUpdates(j3.agents.Channel.LATEST, null, null, null, null, null, false, emptyList())
    val asked: MutableList<String> = Collections.synchronizedList(ArrayList())
    val looks = AgentLooks(file, { clock }, {})
    val clis = installs.keys.associateWith { CliInfo("/c/$it", "2.1.352", false, true) }
    val versions = AgentVersions(scope, { address -> asked += address; gate?.await(); answer }, { clock }, { on }, { id, _ -> ProgramFacts(installs[id], claude.takeIf { id == "claude" }) }, days = { looks })
    val notices: AgentNotices = AgentNotices(scope, { looks }) { "2.1.352" }
    val sent = AtomicInteger()
    private val messages = MessageLooks(scope, versions, { clis[it] }, { id -> notices.offered(id, offerOf(clis[id], versions.newest.value[id], on), "2.1.352") }) { notices }

    fun press(agentId: String = "claude", threadId: String = "a") {
      sent.incrementAndGet()
      notices.viewOpened(threadId, this)
      messages.sent(agentId, threadId)
    }

    suspend fun notice(agentId: String = "claude") = withTimeout(5_000) { notices.notices.first { agentId in it }.getValue(agentId) }

    /** Time for a request that must not come. */
    suspend fun quiet() = delay(250)
    suspend fun asks(count: Int) { withTimeout(5_000) { while (asked.size < count) delay(5) }; quiet(); assertEquals(count, asked.size, asked.toString()) }
  }

  private fun app(body: suspend App.(file: Path) -> Unit) = withTempHome { home -> agentTest { scope -> home.resolve("versions.json").let { App(scope, it).body(it) } } }

  @Test
  fun `the first message of the day asks once, the second not, and the thread says it`() = app {
    press()
    asks(1)
    assertEquals("2.1.357" to "a", notice().let { it.version to it.threadId })
    press(threadId = "b")
    clock += LOOK_EVERY_MS - 1
    press()
    asks(1)
    assertEquals("a", notice().threadId)
    clock += 1
    press()
    asks(2)
    assertEquals("a", notice().threadId)
  }

  @Test
  fun `two threads that send at once ask once, and the first press has the notice`() = app {
    gate = CompletableDeferred()
    press(threadId = "a")
    press(threadId = "b")
    asks(1)
    gate!!.complete(Unit)
    assertEquals("a", notice().threadId)
    asks(1)
  }

  @Test
  fun `only the agent of that thread is asked about, and one whose place is not known is not`() = app {
    press("codex")
    asks(1)
    assertTrue("codex" in asked.single(), asked.toString())
    press("gemini")
    press("added-by-the-user")
    asks(1)
    assertEquals(setOf("codex"), looks.all.value.keys, "no day is used up without a request")
  }

  @Test
  fun `nothing is asked with the switch off, with Claude's updates off, and with settings that cannot be read`() = app {
    val good = claude!!
    on = false
    press()
    quiet()
    on = true
    claude = good.copy(updatesOff = j3.agents.Found.Environment)
    quiet()
    press()
    quiet()
    claude = good.copy(channel = null)
    press()
    asks(0)
    assertTrue(looks.all.value.isEmpty())
  }

  @Test
  fun `an answer that names no version is said nowhere, and is not asked again on that day`() = app {
    for ((n, each) in listOf(Answer.Body("<html><body>Sign in to the network</body></html>"), Answer.Failed("downloads.claude.ai")).withIndex()) {
      answer = each
      press()
      asks(n + 1)
      press()
      asks(n + 1)
      assertNull(notices.notices.value["claude"])
      clock += LOOK_EVERY_MS
    }
  }

  @Test
  fun `a place that does not answer takes nothing away from what it said before`() = app {
    press()
    notice()
    clock += LOOK_EVERY_MS
    answer = Answer.Failed("downloads.claude.ai")
    press()
    asks(2)
    assertEquals("2.1.357", notice().version)
  }

  @Test
  fun `after a new start of j3 the day holds, and what the address said is known with no request`() = app { file ->
    press()
    notice()
    // On the disk: what is known here is a moment ahead of it.
    withTimeout(5_000) { while ("2.1.357" !in java.nio.file.Files.readString(file)) delay(5) }
    val next = App(scope, file)
    next.press(threadId = "c")
    assertEquals("2.1.357" to "c", next.notice().let { it.version to it.threadId })
    next.asks(0)
  }

  @Test
  fun `j3 ended while it asked - no second request on that day`() = app { file ->
    gate = CompletableDeferred()
    press()
    asks(1)
    val next = App(scope, file)
    next.press()
    next.asks(0)
    assertNull(next.notices.notices.value["claude"])
  }

  @Test
  fun `the switch turned off while it asks - the answer is dropped, here and on the disk`() = app {
    gate = CompletableDeferred()
    press()
    asks(1)
    on = false
    versions.forget()
    gate!!.complete(Unit)
    quiet()
    assertTrue(versions.newest.value.isEmpty())
    assertNull(notices.notices.value["claude"])
    assertNull(looks.all.value["claude"]?.newest)
    on = true
    press()
    asks(1)
  }

  @Test
  fun `the switch turned off takes away what is on the disk`() = app {
    press()
    withTimeout(5_000) { looks.all.first { it["claude"]?.newest != null } }
    on = false
    versions.forget()
    withTimeout(5_000) { looks.all.first { it["claude"]?.newest == null } }
    assertTrue(looks.all.value["claude"]?.askedAt != null)
  }

  @Test
  fun `the settings move the day, and ask although a message did`() = app {
    press()
    asks(1)
    versions.look(clis.filterKeys { it == "claude" }, anew = true).join()
    asks(2)
    clock += LOOK_EVERY_MS - 1
    press()
    asks(2)
  }

  @Test
  fun `a message during a look of the settings waits for that one`() = app {
    gate = CompletableDeferred()
    versions.look(clis.filterKeys { it == "claude" })
    asks(1)
    press()
    quiet()
    gate!!.complete(Unit)
    assertEquals("a", notice().threadId)
    asks(1)
  }

  @Test
  fun `the settings that open while a message finds that it may not ask, ask themselves`() = app { file ->
    press()
    notice()
    val next = App(scope, file)
    next.press()
    next.versions.look(clis.filterKeys { it == "claude" }).join()
    next.asks(1)
  }

  @Test
  fun `the settings of a page of their own are no look of the app`() = app {
    versions.forPage().look(clis.filterKeys { it == "claude" }).join()
    asks(1)
    assertTrue(looks.all.value.isEmpty())
  }

  // The session: when it tells of a press.

  private class Thread(scope: CoroutineScope, slow: Boolean, agent: j3.agents.AgentDefinition = AgentDefinitions.replay, told: (String, String) -> Unit) {
    val store = ThreadStore()
    val id = store.create("/tmp", agent.id, if (slow) ReplayAgent.SLOW else null, "New thread").id
    val session = ThreadSession(id, store, agent, scope, onSent = told)
    suspend fun begun() = withTimeout(10_000) { while (store.transcript(id).none { it is TranscriptItem.AgentMessage }) delay(10) }
    suspend fun idle() = withTimeout(20_000) { while (session.busy || session.queued.value.isNotEmpty()) delay(20) }
  }

  @Test
  fun `a queued message tells at its press and not when it goes`() = withTempHome {
    agentTest { scope ->
      val told = Collections.synchronizedList(ArrayList<String>())
      val thread = Thread(scope, slow = true) { agent, id -> told += "$agent $id" }
      thread.session.submit("long")
      thread.begun()
      thread.session.submit("count")
      assertEquals(listOf("replay ${thread.id}", "replay ${thread.id}"), told)
      thread.idle()
      assertEquals(2, told.size)
    }
  }

  @Test
  fun `a steered message tells once, also when it falls back into the queue or starts a turn`() = withTempHome {
    agentTest { scope ->
      val told = AtomicInteger()
      val thread = Thread(scope, slow = true) { _, _ -> told.incrementAndGet() }
      // No turn runs: it is sent the ordinary way.
      thread.session.steer(j3.agents.Message("long")).join()
      assertEquals(1, told.get())
      thread.begun()
      thread.session.steer(j3.agents.Message("look at the tests")).join()
      thread.idle()
      assertEquals(2, told.get())
    }
  }

  @Test
  fun `messages of other threads, notes and automatic ones tell nothing, and neither does one that is not taken`() = withTempHome {
    agentTest { scope ->
      val told = AtomicInteger()
      val thread = Thread(scope, slow = false) { _, _ -> told.incrementAndGet() }
      val from = j3.talk.ThreadFacts("other", "Tidy routes", "Codex", "/tmp", ThreadState.IDLE, null, false)
      thread.session.deliverFromThread(from, "count", {})
      thread.idle()
      thread.session.deliverFromThread(from, "count", {}, note = true)
      thread.idle()
      thread.session.submitIfIdle("count")
      thread.idle()
      thread.session.submitIfIdle("count", control = true)
      thread.idle()
      thread.session.submit("  ")
      thread.store.update(thread.id) { it.copy(state = ThreadState.SETTLED) }
      thread.session.submit("count")
      thread.session.steer(j3.agents.Message("count")).join()
      assertEquals(0, told.get())
    }
  }
}
