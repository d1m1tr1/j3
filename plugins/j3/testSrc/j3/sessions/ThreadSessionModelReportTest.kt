package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.KnownModels
import j3.agents.ModelChoice
import j3.agents.ModelsListed
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.agents.replay.ReplayAgent
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** #81: the thread's model and effort follow what its agent reports. */
class ThreadSessionModelReportTest {
  private val one = ModelChoice("m1", "One")
  private val two = ModelChoice("m2", "Two")
  private val levels = listOf(ModelChoice("low", "Low"), ModelChoice("high", "High"))

  /** An agent whose reports the test sends. [current] is the model it starts with, [refuses] the models it does not take. */
  private inner class Reporting(private val current: String = "m1", private val refuses: Set<String> = emptySet(), private val resumed: Boolean = false,
                                private val models: List<ModelChoice> = listOf(one, two), private val letGo: CompletableDeferred<Unit> = CompletableDeferred(Unit)) : AgentConnection {
    val starting = CompletableDeferred<Unit>()
    val reports = Channel<ModelsListed>(Channel.UNLIMITED)
    val told = CopyOnWriteArrayList<String>()
    val picking = CompletableDeferred<Unit>()
    @Volatile var answer: CompletableDeferred<Unit> = CompletableDeferred(Unit)
    var turnEnds: CompletableDeferred<Unit> = CompletableDeferred(Unit)

    fun report(model: String, effort: String = "low", models: List<ModelChoice> = this.models, outdated: () -> Boolean = { false }) {
      reports.trySend(ModelsListed(models, model, levels, effort).also { it.outdated = outdated })
    }

    override val modelAnnouncements: Flow<ModelsListed> = reports.receiveAsFlow()
    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit): SessionInfo {
      starting.complete(Unit)
      letGo.await()
      return SessionInfo("s", models, current.takeIf { models.isNotEmpty() }, levels, "low", resumed = resumed)
    }
    override fun prompt(text: String): Flow<AgentEvent> = flow {
      emit(AgentEvent.MessageChunk("Hm."))
      turnEnds.await()
      emit(AgentEvent.TurnEnded("end_turn"))
    }
    override suspend fun answerPermission(requestId: String, choiceId: String?) {}
    override suspend fun selectModel(modelId: String) {
      told += modelId
      picking.complete(Unit)
      answer.await()
      if (modelId in refuses) throw IllegalStateException("Model '$modelId' not found")
    }
    override suspend fun selectEffort(effortId: String) {
      told += effortId
    }
    override suspend fun selectMode(modeId: String) = true
    override suspend fun cancel() {}
    override fun close() {}
  }

  private class Fixture(val store: ThreadStore, val id: String, val session: ThreadSession) {
    val model get() = store.get(id)!!.modelId
    val effort get() = store.get(id)!!.effortId
    val notices get() = store.transcript(id).filterIsInstance<TranscriptItem.Notice>().map { it.text }
    suspend fun until(what: () -> Boolean) = withTimeout(10_000) { while (!what()) delay(5) }
  }

  private val nine = ModelChoice("m9", "m9")

  private fun fixture(background: CoroutineScope, store: ThreadStore = ThreadStore(), id: String = store.create("/tmp", "fake", null, "New thread").id,
                      known: KnownModels? = null, connect: (CoroutineScope) -> AgentConnection) =
    Fixture(store, id, ThreadSession(id, store, AgentDefinition("fake", "Fake", connect = connect), background, knownModels = known))

  @Test
  fun `a model and an effort that the agent reports are the thread's, in a turn and between turns`() = withTempHome {
    agentTest { background ->
      val agent = Reporting().also { it.turnEnds = CompletableDeferred() }
      val f = fixture(background) { agent }
      val turn = launch { f.session.send("go") }
      f.until { f.store.transcript(f.id).any { it is TranscriptItem.AgentMessage } }
      agent.report("m2", "high")
      f.until { f.model == "m2" && f.effort == "high" }
      agent.turnEnds.complete(Unit)
      turn.join()
      agent.report("m1")
      f.until { f.model == "m1" && f.effort == "low" }
      assertEquals(emptyList<String>(), agent.told.toList())
    }
  }

  @Test
  fun `a model command typed in a turn of a real protocol agent moves the thread, and a pick after it wins`() = withTempHome {
    agentTest { background ->
      val f = fixture(background) { scope -> ReplayAgent.connect(scope, modelsAsConfigOption = true) }
      f.session.send("/model ${ReplayAgent.SLOW}")
      f.until { f.model == ReplayAgent.SLOW }
      f.session.selectModel(ReplayAgent.FAST)
      f.session.send("model")
      assertEquals(ReplayAgent.FAST, f.model)
      assertEquals(ReplayAgent.FAST, (f.store.transcript(f.id).last { it is TranscriptItem.AgentMessage } as TranscriptItem.AgentMessage).text)
    }
  }

  @Test
  fun `a report from before a pick does not undo the pick`() = withTempHome {
    agentTest { background ->
      val agent = Reporting()
      val f = fixture(background) { agent }
      f.session.send("go")
      agent.answer = CompletableDeferred()
      var sent = false
      val pick = launch { f.session.selectModel("m2") }
      withTimeout(10_000) { agent.picking.await() }
      sent = true
      agent.report("m1", outdated = { sent })
      agent.answer.complete(Unit)
      pick.join()
      // The next report is read after the outdated one.
      agent.report("m2", "high")
      f.until { f.effort == "high" }
      assertEquals("m2", f.model)
    }
  }

  @Test
  fun `a report of a connection that was dropped changes nothing`() = withTempHome {
    agentTest { background ->
      val agents = ArrayDeque(listOf(Reporting(), Reporting()))
      val made = CopyOnWriteArrayList<Reporting>()
      val f = fixture(background) { agents.removeFirst().also { made += it } }
      f.session.send("go")
      f.session.close()
      f.session.send("again")
      made[0].report("m2")
      made[1].report("m1", "high")
      f.until { f.effort == "high" }
      assertEquals("m1", f.model)
    }
  }

  @Test
  fun `after a reconnect the thread stays on the model it was on, also on one that the agent does not list`() = withTempHome {
    agentTest { background ->
      val agents = ArrayDeque(listOf(Reporting(), Reporting(resumed = true), Reporting(refuses = setOf("m9"), resumed = true)))
      val made = CopyOnWriteArrayList<Reporting>()
      val f = fixture(background) { agents.removeFirst().also { made += it } }
      f.session.send("go")
      made[0].report("m9", models = listOf(one, two, ModelChoice("m9", "m9")))
      f.until { f.model == "m9" }
      f.session.close()
      f.session.send("again")
      assertEquals(listOf("m9"), made[1].told.toList())
      assertEquals("m9", f.model)
      assertEquals(emptyList<String>(), f.notices)
      // The agent does not take it any more: the thread says so.
      f.session.close()
      f.session.send("and again")
      assertEquals("m1", f.model)
      assertEquals(listOf("Fake did not take the model m9. It runs One. It said: Model 'm9' not found"), f.notices)
    }
  }

  @Test
  fun `a model set in the agent stays with its thread and does not join the list that is kept for new threads`() = withTempHome { home ->
    agentTest { background ->
      val known = KnownModels(home.resolve("agent-models.json"))
      val agents = ArrayDeque(listOf(Reporting(), Reporting(current = "m9", resumed = true, models = listOf(one, two, nine))))
      val made = CopyOnWriteArrayList<Reporting>()
      val f = fixture(background, known = known) { agents.removeFirst().also { made += it } }
      f.session.send("go")
      made[0].reports.trySend(ModelsListed(listOf(one, two, nine), "m9", emptyList(), null))
      f.until { f.model == "m9" }
      assertEquals(listOf(one, two, nine), f.session.models.value)
      assertEquals(true, f.store.get(f.id)!!.modelUnlisted)
      // A new list of the agent joins, the thread's own model does not.
      val three = ModelChoice("m3", "Three")
      made[0].report("m9", models = listOf(one, two, three, nine))
      f.until { known.of("fake", null)?.models?.contains(three) == true }
      // The efforts and the agent's own choice are of the model that the agent takes by itself.
      assertEquals(j3.agents.Known(listOf(one, two, three), levels, "m1", currentEffort = "low"), known.of("fake", null))
      // A resumed session lists the model that it runs.
      f.session.close()
      f.session.send("again")
      assertEquals("m9", f.model)
      assertEquals(emptyList<String>(), made[1].told.toList())
      assertEquals(listOf(one, two), known.of("fake", null)?.models)
      assertEquals("m1", known.of("fake", null)?.current)
      // Back on a listed model, nothing of it is left.
      made[1].report("m2")
      f.until { f.model == "m2" }
      assertEquals(false, f.store.get(f.id)!!.modelUnlisted)
    }
  }

  @Test
  fun `an ID that the agent refuses leaves the thread on its model, and the thread says why`() = withTempHome {
    agentTest { background ->
      val f = fixture(background) { scope -> ReplayAgent.connect(scope, modelsAsConfigOption = true) }
      f.session.send("count")
      f.session.selectModel("claude-x")
      assertEquals(ReplayAgent.FAST, f.model)
      assertEquals(listOf("Fake did not take the model claude-x. It runs Replay Fast. It said: Invalid value for config option model: claude-x. Model 'claude-x' not found"), f.notices)
      // One that it takes runs from the next message on.
      f.session.selectModel("replay-next")
      f.session.send("model")
      assertEquals("replay-next", f.model)
      assertEquals("replay-next", (f.store.transcript(f.id).last { it is TranscriptItem.AgentMessage } as TranscriptItem.AgentMessage).text)
    }
  }

  @Test
  fun `an ID picked before the start goes to the agent at the start, and a refusal is said`() = withTempHome { home ->
    agentTest { background ->
      val known = KnownModels(home.resolve("agent-models.json"))
      known.put("fake", null, listOf(one, two), levels, "m1")
      for (refused in listOf(false, true)) {
        val agent = Reporting(refuses = if (refused) setOf("m9") else emptySet())
        val f = fixture(background, known = known) { agent }
        f.session.selectModel("m9")
        assertEquals("m9" to true, f.store.get(f.id)!!.let { it.modelId to it.modelUnlisted })
        f.session.send("go")
        assertEquals(listOf("m9"), agent.told.toList())
        assertEquals(if (refused) "m1" else "m9", f.model)
        assertEquals(!refused, f.store.get(f.id)!!.modelUnlisted)
        assertEquals(if (refused) listOf("Fake did not take the model m9. It runs One. It said: Model 'm9' not found") else emptyList(), f.notices)
        assertEquals(listOf(one, two), known.of("fake", null)?.models)
      }
    }
  }

  @Test
  fun `the agent's own id for a typed one is the thread's`() = withTempHome {
    agentTest { background ->
      val agent = Reporting()
      val f = fixture(background) { agent }
      f.session.send("go")
      f.session.selectModel("two-long-id")
      assertEquals("two-long-id" to true, f.store.get(f.id)!!.let { it.modelId to it.modelUnlisted })
      agent.report("m2")
      f.until { f.model == "m2" }
      assertEquals(false, f.store.get(f.id)!!.modelUnlisted)
    }
  }

  @Test
  fun `Codex on fca080e - a pick goes to an agent that lists no models at its start`() = withTempHome { home ->
    agentTest { background ->
      val known = KnownModels(home.resolve("agent-models.json"))
      known.put("fake", null, listOf(one, two), levels, "m1")
      for (refused in listOf(false, true)) {
        val agent = Reporting(models = emptyList(), refuses = if (refused) setOf("m9") else emptySet())
        // The check of the first round: the start of an agent that lists nothing does not count here.
        known.put("fake", null, listOf(one, two), levels, "m1")
        val f = fixture(background, known = known) { agent }
        f.session.selectModel("m9")
        f.session.send("go")
        assertEquals(listOf("m9"), agent.told.toList())
        assertEquals(if (refused) null else "m9", f.model)
        assertEquals(if (refused) listOf("Fake did not take the model m9. It said: Model 'm9' not found") else emptyList(), f.notices)
      }
    }
  }

  @Test
  fun `Codex on fca080e - a pick made during the start is told also when the agent started on it, so an older report does not undo it`() = withTempHome {
    agentTest { background ->
      val letGo = CompletableDeferred<Unit>()
      val agent = Reporting(letGo = letGo)
      val f = fixture(background) { agent }
      val turn = launch { f.session.send("go") }
      withTimeout(10_000) { agent.starting.await() }
      // The agent reports another model and effort, then the user picks the ones that it started with.
      agent.report("m2", "high", outdated = { "m1" in agent.told && "low" in agent.told })
      f.session.selectModel("m1")
      f.session.selectEffort("low")
      letGo.complete(Unit)
      turn.join()
      assertEquals(listOf("m1", "low"), agent.told.toList())
      agent.report("m1", "low", models = listOf(one, two, ModelChoice("m3", "Three")))
      f.until { f.session.models.value.size == 3 }
      assertEquals("m1" to "low", f.model to f.effort)
    }
  }

  @Test
  fun `Codex on fca080e - a model of the thread that comes with a new one of the agent stays the thread's`() = withTempHome { home ->
    agentTest { background ->
      val known = KnownModels(home.resolve("agent-models.json"))
      val agent = Reporting()
      val f = fixture(background, known = known) { agent }
      f.session.send("go")
      val three = ModelChoice("m3", "Three")
      agent.report("m9", models = listOf(one, two, three, nine))
      f.until { f.model == "m9" && known.of("fake", null)?.models?.contains(three) == true }
      assertEquals(listOf(one, two, three), known.of("fake", null)?.models)
      assertEquals(true, f.store.get(f.id)!!.modelUnlisted)
    }
  }

  @Test
  fun `a resumed session of a newer agent does not keep the agent's new models from new threads`() = withTempHome { home ->
    agentTest { background ->
      val known = KnownModels(home.resolve("agent-models.json"))
      known.put("fake", null, listOf(one, two), levels, "m1")
      // Two models are new in the list, and the session runs one of them: a new list of the agent, not a model of this thread.
      val newer = listOf(one, two, ModelChoice("m3", "Three"), ModelChoice("m4", "Four"))
      val f = fixture(background, known = known) { Reporting(current = "m3", resumed = true, models = newer) }
      f.store.update(f.id) { it.copy(modelId = "m1", sessionId = "s") }
      f.session.send("go")
      assertEquals(newer, known.of("fake", null)?.models)
      assertEquals("m1", f.model)
    }
  }
}
