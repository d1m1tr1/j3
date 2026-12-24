package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.agents.AgentEvent
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.permissions.label
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList

/** The modes of an agent the user added: they belong to its session, and the menu says only what the agent confirmed. */
class ThreadSessionCustomModesTest {
  /** An agent that reports the modes [modes], is in [current], and refuses to go to the modes in [refuses]. */
  private class ModeAgent(
    val modes: List<String>, @Volatile var current: String?, val names: Map<String, String> = emptyMap(), @Volatile var refuses: Set<String> = emptySet(),
    /** What the agent says about its mode during a turn, by the text of the message. */
    val announces: Map<String, String> = emptyMap(),
  ) : AgentConnection {
    /** Each message with the mode the agent was in when it came. */
    val prompts = CopyOnWriteArrayList<Pair<String, String?>>()
    val selected = CopyOnWriteArrayList<String>()

    /** Set to hold each switch until it is completed. [reached] says that a switch waits. */
    @Volatile var gate: CompletableDeferred<Unit>? = null
    val reached = CompletableDeferred<Unit>()

    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) =
      SessionInfo("s", emptyList(), null, modeIds = modes, currentModeId = current, modeNames = names)

    override fun prompt(text: String): Flow<AgentEvent> = flow {
      prompts += text to current
      announces[text]?.let { current = it; emit(AgentEvent.ModeChanged(it)) }
      emit(AgentEvent.MessageChunk("hi"))
      emit(AgentEvent.TurnEnded("end_turn"))
    }

    override suspend fun answerPermission(requestId: String, choiceId: String?) {}
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String): Boolean {
      gate?.let {
        reached.complete(Unit)
        it.await()
      }
      if (modeId !in modes || modeId in refuses) return false
      current = modeId
      selected += modeId
      return true
    }

    override suspend fun cancel() {}
    override fun close() {}
  }

  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession, val definition: AgentDefinition) {
    fun shown() = shownModes(definition, emptyList(), session.reportedModes.value, store.get(id)!!.permissionMode)
    fun inForce() = shown().let { it.entries[it.selected] }
    fun labels() = shown().entries.map { it.label }
    fun notices() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text }
  }

  private fun custom(vararg agents: ModeAgent): AgentDefinition {
    val queue = ConcurrentLinkedQueue(agents.toList())
    return AgentDefinition("custom:x", "X", learnsModes = true) { queue.poll() ?: error("no agent left") }
  }

  private fun fixture(background: CoroutineScope, definition: AgentDefinition, mode: PermissionMode = PermissionMode.SUPERVISED): Fixture {
    val store = ThreadStore()
    val id = store.create("/tmp", definition.id, null, "Thread", permissionMode = mode).id
    return Fixture(store, id, ThreadSession(id, store, definition, background), definition)
  }

  @Test
  fun `the modes that a session of an added agent had are kept for its next thread`() = withTempHome { home ->
    agentTest { background ->
      val known = j3.agents.KnownModels(home.resolve("agent-models.json"))
      val store = ThreadStore()
      val definition = custom(ModeAgent(listOf("default", "full", "my-own"), "full"))
      val id = store.create("/tmp", definition.id, null, "Thread").id
      ThreadSession(id, store, definition, background, knownModels = known).send("hello")
      assertEquals(setOf(PermissionMode.SUPERVISED, PermissionMode.FULL_ACCESS), known.modesOf("custom:x", null))
      assertEquals(false, "my-own" in java.nio.file.Files.readString(home.resolve("agent-models.json")))
    }
  }

  @Test
  fun `a second session that reports no modes leaves the modes of the first as they are`() = withTempHome {
    agentTest { background ->
      val first = ModeAgent(listOf("default", "full"), "full")
      val definition = custom(first, ModeAgent(emptyList(), null))
      val one = fixture(background, definition)
      val two = fixture(background, definition)
      one.session.send("hello")
      two.session.send("hello")
      // j3's own answers hold for an agent with an asking mode; Auto is greyed until the agent says it has one (P15D).
      assertEquals(listOf("Supervised", "Auto-accept edits", "Full access", "Auto"), one.labels())
      one.session.selectPermissionMode(PermissionMode.FULL_ACCESS)
      assertEquals("full", first.current)
      one.session.selectPermissionMode(PermissionMode.SUPERVISED)
      // The agent was switched: the thread says Supervised and the agent is in its asking mode.
      assertEquals("default", first.current)
      assertEquals(ModeEntry("Supervised", PermissionMode.SUPERVISED), one.inForce())
      // The other thread's menu is its own.
      assertEquals(listOf("Supervised", "Auto-accept edits", "Full access", "Auto"), two.labels())
    }
  }

  @Test
  fun `an agent that has an asking mode is put in it before the message goes out`() = withTempHome {
    agentTest { background ->
      val agent = ModeAgent(listOf("default", "full"), "full")
      val f = fixture(background, custom(agent))
      f.session.send("hello")
      assertEquals(listOf("hello" to "default"), agent.prompts.toList())
      assertEquals(ModeEntry("Supervised", PermissionMode.SUPERVISED), f.inForce())
    }
  }

  @Test
  fun `a session of an agent that learns its modes offers Plan only when the agent lists a plan mode`() = withTempHome {
    agentTest { background ->
      val withPlan = ModeAgent(listOf("default", "plan"), "default")
      val f1 = fixture(background, custom(withPlan))
      f1.session.send("hello")
      val menu1 = j3.ui.chat.permissionEntries(f1.shown())
      assertTrue(menu1.entries.any { it.mode == PermissionMode.PLAN })
      assertTrue(j3.ui.chat.planAvailable(menu1, PermissionMode.SUPERVISED))
      f1.session.selectPermissionMode(PermissionMode.PLAN)
      assertEquals(PermissionMode.PLAN, f1.store.get(f1.id)!!.permissionMode)

      val withoutPlan = ModeAgent(listOf("default"), "default")
      val f2 = fixture(background, custom(withoutPlan))
      f2.session.send("hello")
      val menu2 = j3.ui.chat.permissionEntries(f2.shown())
      assertFalse(menu2.entries.any { it.mode == PermissionMode.PLAN })
      assertFalse(j3.ui.chat.planAvailable(menu2, PermissionMode.SUPERVISED))
      f2.session.selectPermissionMode(PermissionMode.PLAN)
      assertEquals(PermissionMode.SUPERVISED, f2.store.get(f2.id)!!.permissionMode)
    }
  }

  @Test
  fun `an agent with static modes that include Plan has Plan in the menu, which records the mode before Plan and restores it`() = withTempHome {
    agentTest { background ->
      val agent = ModeAgent(listOf("default", "acceptEdits", "plan"), "default")
      val definition = AgentDefinition(
        "static:x", "X", modeIds = mapOf(PermissionMode.SUPERVISED to "default", PermissionMode.AUTO_ACCEPT_EDITS to "acceptEdits", PermissionMode.PLAN to "plan"),
      ) { agent }
      val f = fixture(background, definition)
      f.session.send("hello")
      fun menu() = j3.ui.chat.permissionEntries(f.shown())
      assertTrue(menu().entries.any { it.mode == PermissionMode.PLAN })
      f.session.selectPermissionMode(PermissionMode.AUTO_ACCEPT_EDITS)
      f.session.selectPermissionMode(PermissionMode.PLAN)
      assertEquals(PermissionMode.PLAN, f.store.get(f.id)!!.permissionMode)
      assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, f.store.get(f.id)!!.modeBeforePlan)
      val offered = menu().entries.mapNotNull { it.mode }
      f.session.selectPermissionMode(j3.ui.chat.modeAfterToggle(PermissionMode.PLAN, f.store.get(f.id)!!.modeBeforePlan, offered))
      assertEquals(PermissionMode.AUTO_ACCEPT_EDITS, f.store.get(f.id)!!.permissionMode)
    }
  }

  @Test
  fun `an agent that reports only a mode without asking is never shown as Supervised`() = withTempHome {
    agentTest { background ->
      val agent = ModeAgent(listOf("full"), "full", names = mapOf("full" to "Full Auto"))
      val f = fixture(background, custom(agent, agent))
      // Ahead of a session: j3's own answers, and Auto greyed (P15D).
      assertEquals(listOf("Supervised", "Auto-accept edits", "Full access", "Auto"), f.labels())
      f.session.send("hello")
      // Supervised refuses to send while the agent is in full.
      assertEquals(emptyList<Pair<String, String?>>(), agent.prompts.toList())
      assertTrue(f.notices().any { "has no mode that j3 knows as Supervised" in it && "\"Full Auto\"" in it && "Nothing was sent" in it }, f.notices().toString())
      assertEquals(PermissionMode.SUPERVISED, f.store.get(f.id)!!.permissionMode)
      // Once the user picks Full access, sending connects and shows only what the agent supports.
      f.session.selectPermissionMode(PermissionMode.FULL_ACCESS)
      f.session.send("hello")
      assertEquals(ModeEntry("Full access", PermissionMode.FULL_ACCESS), f.inForce())
      assertFalse("Supervised" in f.labels())
      assertEquals(listOf("Full access"), f.labels())
      // Supervised is not on offer, and asking for it changes nothing.
      f.session.selectPermissionMode(PermissionMode.SUPERVISED)
      assertEquals(PermissionMode.FULL_ACCESS, f.store.get(f.id)!!.permissionMode)
    }
  }

  @Test
  fun `an agent that reports no modes is shown as going by its own permissions`() = withTempHome {
    agentTest { background ->
      val agent = ModeAgent(emptyList(), null)
      val f = fixture(background, custom(agent))
      f.session.send("hello")
      // j3's own answers apply its modes (P15D): they are offered, and Supervised is in force.
      assertEquals(listOf("Supervised", "Auto-accept edits", "Full access", "Auto"), f.labels())
      assertEquals(ModeEntry("Supervised", PermissionMode.SUPERVISED), f.inForce())
      assertEquals(1, agent.prompts.size)
      assertTrue(f.notices().none { "mode" in it }, f.notices().toString())
      f.session.selectPermissionMode(PermissionMode.FULL_ACCESS)
      assertEquals(PermissionMode.FULL_ACCESS, f.store.get(f.id)!!.permissionMode)
    }
  }

  @Test
  fun `P15D - a mode the session has no word for is j3's own answers - the agent asks, and j3 answers as the mode does`() = withTempHome {
    agentTest { background ->
      val agent = ModeAgent(listOf("default"), "default")
      val f = fixture(background, custom(agent), PermissionMode.FULL_ACCESS)
      assertEquals(ModeEntry("Full access", PermissionMode.FULL_ACCESS), f.inForce())
      f.session.send("hello")
      // Sent with the agent in its asking mode; the thread stays in Full access.
      assertEquals(listOf("hello" to "default"), agent.prompts.toList())
      assertEquals(PermissionMode.FULL_ACCESS, f.store.get(f.id)!!.permissionMode)
      assertTrue(f.notices().none { "has no Full access mode" in it }, f.notices().toString())
      assertEquals(ModeEntry("Full access", PermissionMode.FULL_ACCESS), f.inForce())
    }
  }

  @Test
  fun `a running session refuses Supervised sends after a learning agent switches itself to accept-edits, auto or full`() = withTempHome {
    agentTest { background ->
      for (target in listOf("accept-edits", "auto", "full")) {
        val agent = ModeAgent(listOf("plan", "accept-edits", "auto", "full"), "plan", announces = mapOf("shift" to target))
        val f = fixture(background, custom(agent), PermissionMode.SUPERVISED)
        f.session.send("shift")
        assertEquals(listOf("shift" to "plan"), agent.prompts.toList())
        // Agent moved itself into target while thread is Supervised; next send must be refused.
        f.session.send("must-not-go")
        assertEquals(listOf("shift" to "plan"), agent.prompts.toList(), "nothing sent while in $target")
        assertTrue(f.notices().any { "has no mode that j3 knows as Supervised" in it && "Nothing was sent" in it }, "$target: ${f.notices()}")
      }
      // Unknown mode announced mid-session keeps existing behavior.
      val unknown = ModeAgent(listOf("careful", "mystery"), "careful", names = mapOf("careful" to "Careful", "mystery" to "Mystery"), announces = mapOf("shift" to "mystery"))
      val fu = fixture(background, custom(unknown), PermissionMode.SUPERVISED)
      fu.session.send("shift")
      fu.session.send("goes")
      assertEquals(listOf("shift" to "careful", "goes" to "mystery"), unknown.prompts.toList())
    }
  }

  @Test
  fun `when no session runs, shownModes offers Auto from known modes without picking it for the user`() = withTempHome { home ->
    agentTest { background ->
      val known = j3.agents.KnownModels(home.resolve("agent-models.json"))
      val agent = ModeAgent(listOf("auto"), "auto")
      val definition = custom(agent)
      val store = ThreadStore()
      val id = store.create("/tmp", definition.id, null, "Thread", permissionMode = PermissionMode.SUPERVISED).id
      val session = ThreadSession(id, store, definition, background, knownModels = known)
      session.send("hello")
      // Supervised start was refused and connection closed (_reportedModes is null).
      assertEquals(emptyList<Pair<String, String?>>(), agent.prompts.toList())
      assertNull(session.reportedModes.value)
      assertEquals(PermissionMode.SUPERVISED, store.get(id)!!.permissionMode)
      val kept = known.modesOf(definition.id, null)
      assertEquals(setOf(PermissionMode.AUTO), kept)
      val menu = shownModes(definition, emptyList(), session.reportedModes.value, store.get(id)!!.permissionMode, known = kept)
      assertTrue(menu.entries.any { it.mode == PermissionMode.AUTO }, "Auto must be pickable: ${menu.entries}")
      assertEquals(PermissionMode.SUPERVISED, store.get(id)!!.permissionMode)
      // Selecting Auto succeeds when no session runs and known modes include Auto.
      session.selectPermissionMode(PermissionMode.AUTO)
      assertEquals(PermissionMode.AUTO, store.get(id)!!.permissionMode)
    }
  }

  @Test
  fun `a Supervised thread refuses to send when a learning agent has no Supervised mode and is in accept-edits, auto or full`() = withTempHome {
    agentTest { background ->
      for (current in listOf("accept-edits", "auto", "full")) {
        val agent = ModeAgent(listOf("plan", "accept-edits", "auto", "full"), current)
        val f = fixture(background, custom(agent), PermissionMode.SUPERVISED)
        f.session.send("hello")
        assertEquals(emptyList<Pair<String, String?>>(), agent.prompts.toList(), "nothing sent in $current")
        assertTrue(f.notices().any { "has no mode that j3 knows as Supervised" in it && "Nothing was sent" in it }, "$current: ${f.notices()}")
      }
      // Unknown modes keep existing behavior.
      val unknown = ModeAgent(listOf("careful"), "careful", names = mapOf("careful" to "Careful"))
      val fu = fixture(background, custom(unknown), PermissionMode.SUPERVISED)
      fu.session.send("hello")
      assertEquals(listOf("hello" to "careful"), unknown.prompts.toList())
    }
  }

  @Test
  fun `a mode the agent refuses is not shown, and j3 asks about everything again`() = withTempHome {
    agentTest { background ->
      val agent = ModeAgent(listOf("default", "full"), "default", refuses = setOf("full"))
      val f = fixture(background, custom(agent))
      f.session.send("hello")
      f.session.selectPermissionMode(PermissionMode.FULL_ACCESS)
      assertEquals(PermissionMode.SUPERVISED, f.store.get(f.id)!!.permissionMode)
      assertEquals(ModeEntry("Supervised", PermissionMode.SUPERVISED), f.inForce())
      assertTrue(f.notices().any { "could not be switched to its Full access mode" in it }, f.notices().toString())
    }
  }

  @Test
  fun `what the agent says about its own mode is what the menu shows when j3 did not put it in one`() = withTempHome {
    agentTest { background ->
      val agent = ModeAgent(listOf("careful", "fast"), "careful", names = mapOf("careful" to "Careful", "fast" to "Fast"), announces = mapOf("go" to "fast"))
      val f = fixture(background, custom(agent))
      f.session.send("hello")
      assertEquals(listOf("Agent's mode: Careful"), f.labels())
      f.session.send("go")
      assertEquals(listOf("Agent's mode: Fast"), f.labels())
      // Nothing claims that the agent was put back anywhere.
      assertTrue(f.notices().none { "told to go back" in it }, f.notices().toString())
      assertTrue(f.notices().any { "\"Fast\"" in it }, f.notices().toString())
    }
  }

  @Test
  fun `the id of a mode j3 does not know is in no notice and not in the menu`() = withTempHome {
    agentTest { background ->
      // An id is the agent's own word, and a word like this one can be a key.
      val agent = ModeAgent(listOf("tok-1", "tok-2"), "tok-1", announces = mapOf("go" to "tok-2"))
      val f = fixture(background, custom(agent))
      f.session.send("hello")
      assertEquals(listOf("Agent's own mode"), f.labels())
      f.session.send("go")
      assertEquals(listOf("Agent's own mode"), f.labels())
      assertTrue(f.notices().any { it == "The agent says it is now in a mode j3 does not know." }, f.notices().toString())
      f.session.selectPermissionMode(PermissionMode.FULL_ACCESS)
      assertTrue(f.notices().none { "tok-" in it }, f.notices().toString())
      assertTrue(f.notices().any { "It is in a mode j3 does not know." in it }, f.notices().toString())
    }
  }

  @Test
  fun `an agent that leaves the mode j3 put it in is put back, by the modes of its own session`() = withTempHome {
    agentTest { background ->
      val agent = ModeAgent(listOf("default", "full"), "full", announces = mapOf("go" to "full"))
      val f = fixture(background, custom(agent))
      f.session.send("hello")
      f.session.send("go")
      assertEquals("default", agent.current)
      assertEquals(ModeEntry("Supervised", PermissionMode.SUPERVISED), f.inForce())
    }
  }

  @Test
  fun `a switch that was overtaken still counts for where the agent is`() = withTempHome {
    agentTest { background ->
      val agent = ModeAgent(listOf("default", "full"), "full")
      val f = fixture(background, custom(agent))
      f.session.send("hello")
      assertEquals(ModeEntry("Supervised", PermissionMode.SUPERVISED), f.inForce())
      val gate = CompletableDeferred<Unit>()
      agent.gate = gate
      val loosening = launch { f.session.selectPermissionMode(PermissionMode.FULL_ACCESS) }
      withTimeout(10_000) { agent.reached.await() }
      // While the switch is on its way nothing says which mode the agent is in.
      assertEquals(ModeEntry(OWN_PERMISSIONS, null), f.inForce())
      val back = launch { f.session.selectPermissionMode(PermissionMode.SUPERVISED) }
      withTimeout(10_000) { while (f.store.get(f.id)!!.permissionMode != PermissionMode.SUPERVISED) delay(10) }
      // The agent takes the first switch and refuses the one back.
      agent.refuses = setOf("default")
      gate.complete(Unit)
      loosening.join()
      back.join()
      assertEquals("full", agent.current)
      assertEquals(ModeEntry("Agent's mode: full", null), f.inForce())
    }
  }

  @Test
  fun `a switch the agent refuses leaves the agent where it said it was`() = withTempHome {
    agentTest { background ->
      val agent = ModeAgent(listOf("default", "full"), "default", refuses = setOf("full"))
      val f = fixture(background, custom(agent))
      f.session.send("hello")
      f.session.selectPermissionMode(PermissionMode.FULL_ACCESS)
      assertEquals("default", f.session.reportedModes.value!!.current)
    }
  }

  @Test
  fun `an agent j3 knows ahead of a session has the menu of its definition`() {
    val replay = AgentDefinitions.replay
    val shown = shownModes(replay, emptyList(), null, PermissionMode.AUTO)
    assertEquals(replay.modes.map { ModeEntry(it.label, it) }, shown.entries)
    assertEquals(replay.modes.indexOf(PermissionMode.AUTO), shown.selected)
    // A view that knows no agent goes by the modes it was given.
    assertEquals(listOf(ModeEntry("Supervised", PermissionMode.SUPERVISED)), shownModes(null, listOf(PermissionMode.SUPERVISED), null, PermissionMode.SUPERVISED).entries)
    assertNull(shownModes(replay, emptyList(), null, PermissionMode.AUTO).entries.firstOrNull { it.mode == null })
  }

  @Test
  fun `a long or blank name of a mode does not take the menu over`() {
    assertEquals("Agent's own mode", ownModeLabel("x", mapOf("x" to "  ")))
    // An id j3 knows is j3's own word.
    assertEquals("Agent's mode: full", ownModeLabel("full", emptyMap()))
    assertEquals("Agent's mode: " + "a".repeat(40) + "…", ownModeLabel("x", mapOf("x" to "a".repeat(90))))
    assertEquals("Agent's mode: two lines", ownModeLabel("x", mapOf("x" to "two\nlines")))
  }
}
