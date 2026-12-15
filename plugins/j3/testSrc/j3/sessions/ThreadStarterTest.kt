package j3.sessions

import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.talk.Level
import j3.talk.REFUSED_NO_REPOSITORY
import j3.talk.StartAsk
import j3.talk.TalkService
import j3.talk.noSuchAgent
import j3.talk.startAgent
import j3.talk.startedReply
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withHome
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/**
 * The real [ThreadStarter] behind `start_thread` under Allowed (issue 25): a Replay thread in a folder of its own
 * starts a Replay thread. No real agent gets a prompt: an agent other than Replay is only picked by name, never started.
 */
@OptIn(ExperimentalPathApi::class)
class ThreadStarterTest {
  private val home: Path = Files.createTempDirectory(Path.of("/tmp"), "j3t")

  @AfterEach
  fun after() {
    home.deleteRecursively()
  }

  @Test
  fun `the new thread is of the starter's project, in its mode or a stricter one, and its first item is a message of the starter's`() = withHome(home.toString()) {
    agentTest { background ->
      val project = Files.createDirectories(home.resolve("shop")).toString()
      val store = ThreadStore()
      lateinit var registry: SessionRegistry<ThreadSession>
      val starter = ThreadStarter(store, session = { registry.get(it) }, offered = { listOf("replay" to "Replay") }, defaults = { null })
      val talk = TalkService(store, home, agentName = { AgentDefinitions.orMissing(it).name }, deliverer = { to, from, text, dropped -> registry.get(to)?.deliverFromThread(from, text, dropped) },
                             levels = { Level.OFF }, startLevels = { Level.ALLOWED }, starting = true, starter = starter)
      registry = SessionRegistry { id -> ThreadSession(id, store, AgentDefinitions.replay, background, talk = talk) }
      try {
        suspend fun until(what: String, check: () -> Boolean) = try {
          withTimeout(20_000) { while (!check()) delay(20) }
        }
        catch (e: kotlinx.coroutines.TimeoutCancellationException) {
          throw AssertionError("Not reached: $what", e)
        }
        fun starterIn(mode: PermissionMode): String = store.create(project, "replay", null, "Alpha $mode", permissionMode = mode).id.also {
          store.append(it, TranscriptItem.UserMessage("t0-u", "earlier"))
        }
        val modes = listOf(PermissionMode.AUTO to PermissionMode.AUTO, PermissionMode.FULL_ACCESS to PermissionMode.SUPERVISED,
                           PermissionMode.AUTO_ACCEPT_EDITS to PermissionMode.AUTO_ACCEPT_EDITS, PermissionMode.PLAN to PermissionMode.PLAN)
        for ((mode, expected) in modes) {
          val a = starterIn(mode)
          val reply = talk.start(talk.facts(a)!!, StartAsk("count", "Count for $mode", null, null))
          val made = store.list().single { it.startedBy?.threadId == a }
          assertEquals(startedReply("Count for $mode", made.id), reply)
          assertEquals(expected, made.permissionMode, "from $mode")
          if (expected == PermissionMode.PLAN) assertEquals(PermissionMode.SUPERVISED, made.modeBeforePlan)
          assertEquals(project, made.projectPath)
          assertEquals("replay", made.agentId)
          assertFalse(made.wantsWorktree)
          assertEquals("Count for $mode", made.title)
          until("the first message in the new thread") { store.transcript(made.id).isNotEmpty() }
          val first = store.transcript(made.id).first()
          assertTrue(first is TranscriptItem.FromThread, first.toString())
          first as TranscriptItem.FromThread
          assertEquals(listOf(a, "Alpha $mode", "Replay", "count"), listOf(first.fromThread, first.fromTitle, first.fromAgent, first.text))
          assertTrue(store.transcript(made.id).none { it is TranscriptItem.UserMessage }, "never the user's message")
          until("the new thread idle") { !registry.get(made.id)!!.busy && store.get(made.id)?.state != ThreadState.WORKING }
          // The title stays the one asked for: a message of another thread does not name the thread.
          assertEquals("Count for $mode", store.get(made.id)!!.title)
        }
        // A worktree in a folder that is no repository: refused, nothing made.
        val b = starterIn(PermissionMode.SUPERVISED)
        assertEquals(REFUSED_NO_REPOSITORY, talk.start(talk.facts(b)!!, StartAsk("count", "Tree", null, true)))
        assertNull(store.list().firstOrNull { it.startedBy?.threadId == b })
        // An agent j3 does not offer: refused with the names it offers.
        assertEquals(noSuchAgent(listOf("Replay")), talk.start(talk.facts(b)!!, StartAsk("count", "Who", "Nobody", null)))
        assertEquals("Started", talk.start(talk.facts(b)!!, StartAsk("count", "By name", "REPLAY", null)).substringBefore(' '))
        val byName = store.list().single { it.startedBy?.threadId == b }
        until("the named one idle") { store.transcript(byName.id).isNotEmpty() && !registry.get(byName.id)!!.busy && store.get(byName.id)?.state != ThreadState.WORKING }
        // The project folder gone: nothing made.
        val c = starterIn(PermissionMode.SUPERVISED)
        Files.move(Path.of(project), home.resolve("moved"))
        assertEquals(j3.talk.REFUSED_PROJECT_GONE, talk.start(talk.facts(c)!!, StartAsk("count", "Gone", null, null)))
        assertNull(store.list().firstOrNull { it.startedBy?.threadId == c })
      }
      finally {
        talk.close()
        closeEvery(registry)
      }
    }
  }

  @Test
  fun `the agent is named by id or shown name, case aside, among those offered, and Replay only for a Replay starter`() {
    val offered = listOf("claude" to "Claude Code", "codex" to "Codex", "replay" to "Replay")
    assertEquals("claude", startAgent("claude code", "replay", offered).first)
    assertEquals("codex", startAgent("CODEX", "claude", offered).first)
    assertEquals("claude", startAgent(null, "claude", offered).first)
    assertEquals("replay", startAgent("Replay", "replay", offered).first)
    // A starter of another agent never starts Replay, and is not told of it.
    assertEquals(null to listOf("Claude Code", "Codex"), startAgent("replay", "claude", offered))
    assertEquals(null to listOf("Claude Code", "Codex"), startAgent("gemini", "codex", offered))
  }
}
