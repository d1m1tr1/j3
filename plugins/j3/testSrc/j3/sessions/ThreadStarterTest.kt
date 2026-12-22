package j3.sessions

import j3.agents.AgentDefinitions
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.talk.Level
import j3.talk.REFUSED_BRANCHES_UNREAD
import j3.talk.REFUSED_NO_REPOSITORY
import j3.talk.StartAsk
import j3.talk.Started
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
      val talk = TalkService(store, home, agentName = { AgentDefinitions.orMissing(it).name }, deliverer = sessionDeliverer { registry.get(it) },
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
    // Codex on 6664f59: none named, the starter's agent only when it is offered now.
    assertEquals(null to listOf("Claude Code", "Codex"), startAgent(null, "gemini", offered))
    assertEquals(null to listOf("Codex"), startAgent(null, "claude", listOf("codex" to "Codex")))
  }

  @Test
  fun `a start that a card showed is for the program that the card named, also its first message`() = direct { store, project, facts ->
    val a = store.create(project, "replay", null, "Alpha").id
    var command: String? = "one"
    val starter = ThreadStarter(store, session = { null }, offered = { listOf("replay" to "Replay") }, defaults = { null }, identity = { j3.threads.AgentIdentity(it, command) })
    val would = starter.foresee(facts(a), StartAsk("count", "Changed", null, null), PermissionMode.SUPERVISED) as j3.talk.Foreseen.Would
    assertEquals(j3.threads.AgentIdentity("replay", "one"), would.ask.agentIs)
    command = "two"
    assertEquals(Started.Not(j3.talk.START_CHANGED), starter.start(facts(a), would.ask, PermissionMode.SUPERVISED, Call()))
    assertTrue(store.list().none { it.startedBy != null })
  }

  /** A call whose socket is [live], and the ids it was told were not taken. */
  private class Call(val live: Boolean = true, val afterMaking: () -> Unit = {}, val look: (j3.threads.J3Thread?) -> String? = { null }) : j3.talk.StartCall {
    val dropped = java.util.concurrent.CopyOnWriteArrayList<String>()
    override fun lastLook(starter: j3.threads.J3Thread?): String? = look(starter)
    override fun <T> ifLive(make: () -> T): T? = if (live) make().also { afterMaking() } else null
    override fun notTaken(id: String) {
      dropped += id
    }
  }

  /** Git as the starter reads it: [read] for any folder, [there] for any branch. */
  private class Git(val read: j3.worktrees.RepositoryRead, val there: Boolean?) : StartGit {
    override fun repositoryRead(folder: String) = read
    override fun branchThere(repository: String, branch: String): Boolean? = there
  }

  private fun direct(block: (store: ThreadStore, project: String, facts: (String) -> j3.talk.ThreadFacts) -> Unit) = withHome(home.toString()) {
    val project = Files.createDirectories(home.resolve("shop")).toString()
    val store = ThreadStore()
    block(store, project) { id -> store.get(id)!!.let { j3.talk.ThreadFacts(it.id, it.title, "Replay", it.projectPath, it.state, it.branch, false) } }
  }

  @Test
  fun `Codex on 6664f59 - a socket opened anew before the making makes nothing`() = direct { store, project, facts ->
    val a = store.create(project, "replay", null, "Alpha").id
    val starter = ThreadStarter(store, session = { error("no session is reached") }, offered = { listOf("replay" to "Replay") }, defaults = { null })
    assertEquals(Started.Not(j3.talk.TOOLS_CLOSED), starter.start(facts(a), StartAsk("count", "Late", null, null), PermissionMode.SUPERVISED, Call(live = false)))
    assertEquals(1, store.list().size)
  }

  @Test
  fun `Codex on 6664f59 - branches that git could not read start no worktree from another base`() = direct { store, project, facts ->
    val a = store.create(project, "replay", null, "Alpha").id
    store.update(a) { it.copy(branch = "feature") }
    val unread = ThreadStarter(store, session = { error("no session is reached") }, offered = { listOf("replay" to "Replay") }, defaults = { null },
                               git = Git(j3.worktrees.RepositoryRead.REPOSITORY, there = null))
    assertEquals(Started.Not(REFUSED_BRANCHES_UNREAD), unread.start(facts(a), StartAsk("count", "Tree", null, true), PermissionMode.SUPERVISED, Call()))
    // The starter's branch is not there, and the default base cannot be read either.
    store.update(a) { it.copy(branch = null) }
    val base = j3.ui.chat.NewThreadStart(project, "replay", wantsWorktree = true, baseBranch = "main")
    val unreadBase = ThreadStarter(store, session = { error("no session is reached") }, offered = { listOf("replay" to "Replay") }, defaults = { base },
                                   git = Git(j3.worktrees.RepositoryRead.REPOSITORY, there = null))
    assertEquals(Started.Not(REFUSED_BRANCHES_UNREAD), unreadBase.start(facts(a), StartAsk("count", "Tree", null, null), PermissionMode.SUPERVISED, Call()))
    assertEquals(1, store.list().size)
  }

  @Test
  fun `Codex on 6664f59 - a failure after the thread was made leaves it made and not taken`() = direct { store, project, facts ->
    val a = store.create(project, "replay", null, "Alpha").id
    val starter = ThreadStarter(store, session = { throw IllegalStateException("no session") }, offered = { listOf("replay" to "Replay") }, defaults = { null })
    val call = Call()
    val result = starter.start(facts(a), StartAsk("count", "Made", null, null), PermissionMode.SUPERVISED, call)
    val made = store.list().single { it.id != a }
    assertEquals(Started.Made(made.id, "Made", taken = false), result)
    assertEquals(listOf(made.id), call.dropped.toList())
    assertEquals(a, made.startedBy?.threadId)
  }

  @Test
  fun `Codex on aeac2a6 - the thread is made and marked in the one step that checks the socket, and a failure before it makes nothing`() = direct { store, project, facts ->
    val a = store.create(project, "replay", null, "Alpha").id
    val seen = java.util.concurrent.CopyOnWriteArrayList<String?>()
    val call = Call(afterMaking = { seen += store.list().singleOrNull { it.id != a }?.startedBy?.threadId })
    val starter = ThreadStarter(store, session = { null }, offered = { listOf("replay" to "Replay") }, defaults = { null })
    assertTrue(starter.start(facts(a), StartAsk("count", "One step", null, null), PermissionMode.SUPERVISED, call) is Started.Made)
    assertEquals(listOf<String?>(a), seen.toList())
    // Before the thread exists: no exception, a reply, and nothing made.
    val failing = ThreadStarter(store, session = { error("no session is reached") }, offered = { throw IllegalStateException("settings") }, defaults = { null })
    assertEquals(Started.Not(j3.talk.START_NOT_MADE), failing.start(facts(a), StartAsk("count", "Never", null, null), PermissionMode.SUPERVISED, Call()))
    assertEquals(2, store.list().size)
  }

  @Test
  fun `issue 25 task 5 - the card foresees the agent, the place and the mode that Start makes, and makes nothing`() = direct { store, project, facts ->
    val a = store.create(project, "replay", null, "Alpha").id
    store.update(a) { it.copy(branch = "feature") }
    val starter = ThreadStarter(store, session = { error("no session is reached") }, offered = { listOf("replay" to "Replay") }, defaults = { null },
                                git = Git(j3.worktrees.RepositoryRead.REPOSITORY, there = true))
    val folder = StartAsk("Look.", "Here", null, null)
    assertEquals(j3.talk.Foreseen.Would("Replay", "replay", "shop · this folder", PermissionMode.SUPERVISED, folder.copy(agent = "replay", worktree = false, mode = PermissionMode.SUPERVISED, agentIs = j3.threads.AgentIdentity("replay"))),
                 starter.foresee(facts(a), folder, PermissionMode.SUPERVISED))
    val tree = StartAsk("Look.", "Tree", "REPLAY", true)
    assertEquals(j3.talk.Foreseen.Would("Replay", "replay", "shop · worktree of its own, from feature", PermissionMode.SUPERVISED,
                                        tree.copy(agent = "replay", base = "feature", mode = PermissionMode.SUPERVISED, agentIs = j3.threads.AgentIdentity("replay"))),
                 starter.foresee(facts(a), tree, PermissionMode.FULL_ACCESS))
    assertEquals(j3.talk.Foreseen.Not(noSuchAgent(listOf("Replay"))), starter.foresee(facts(a), StartAsk("Look.", "Who", "gemini", null), PermissionMode.SUPERVISED))
    val none = ThreadStarter(store, session = { error("no session is reached") }, offered = { listOf("replay" to "Replay") }, defaults = { null },
                             git = Git(j3.worktrees.RepositoryRead.NONE, there = null))
    assertEquals(j3.talk.Foreseen.Not(REFUSED_NO_REPOSITORY), none.foresee(facts(a), tree, PermissionMode.SUPERVISED))
    assertEquals(1, store.list().size, "nothing made")
  }

  @Test
  fun `Codex on 35d5bd2 - Start makes what the card said or nothing, when its base is gone or unread or its mode differs`() = direct { store, project, facts ->
    val a = store.create(project, "replay", null, "Alpha").id
    store.update(a) { it.copy(branch = "main") }
    val pinned = StartAsk("Look.", "Tree", "replay", true, base = "feature", mode = PermissionMode.SUPERVISED)
    for (there in listOf(false, null)) {
      val starter = ThreadStarter(store, session = { error("no session is reached") }, offered = { listOf("replay" to "Replay") }, defaults = { null },
                                  git = Git(j3.worktrees.RepositoryRead.REPOSITORY, there = there))
      assertEquals(Started.Not(j3.talk.START_CHANGED), starter.start(facts(a), pinned, PermissionMode.SUPERVISED, Call()), "base there: $there")
    }
    val starter = ThreadStarter(store, session = { null }, offered = { listOf("replay" to "Replay") }, defaults = { null },
                                git = Git(j3.worktrees.RepositoryRead.REPOSITORY, there = true))
    // Pinned to Plan, the agent would now get Supervised: not what the card said.
    assertEquals(Started.Not(j3.talk.START_CHANGED), starter.start(facts(a), pinned.copy(mode = PermissionMode.PLAN), PermissionMode.SUPERVISED, Call()))
    assertEquals(1, store.list().size, "nothing made")
    assertTrue(starter.start(facts(a), pinned, PermissionMode.SUPERVISED, Call()) is Started.Made)
    assertEquals("feature", store.list().single { it.id != a }.baseBranch)
  }

  @Test
  fun `Codex on 950fdd9 - the last look at the starter is in the store's step that makes the thread`() = direct { store, project, facts ->
    val a = store.create(project, "replay", null, "Alpha").id
    val starter = ThreadStarter(store, session = { null }, offered = { listOf("replay" to "Replay") }, defaults = { null })
    val seen = java.util.concurrent.CopyOnWriteArrayList<String?>()
    val call = Call(look = { now -> seen += now?.id; j3.talk.START_CHANGED })
    assertEquals(Started.Not(j3.talk.START_CHANGED), starter.start(facts(a), StartAsk("count", "Never", null, null), PermissionMode.SUPERVISED, call))
    assertEquals(listOf<String?>(a), seen.toList())
    assertEquals(1, store.list().size, "nothing made")
  }
}
