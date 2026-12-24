package j3.sessions

import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentEvent
import j3.agents.PermissionChoice
import j3.agents.SessionInfo
import j3.agents.agentTest
import j3.permissions.PermissionMode
import j3.threads.ReviewMark
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** A plan in a review (#93): only an answer that goes on asking first, or that refuses, reaches the agent, and no file is written. */
class ReviewPlanGuardTest {
  private val refuse = PermissionChoice("keep", "Keep planning", allows = false)
  private val byHand = PermissionChoice("by-hand", "Yes, approve edits by hand", allows = true)
  private val asBefore = PermissionChoice("as-before", "Yes, as before", allows = true)
  private val edits = PermissionChoice("edits", "Yes, accept edits", allows = true, once = false)
  private val bypass = PermissionChoice("bypass", "Yes, bypass permissions", allows = true)
  private val unknown = PermissionChoice("new", "Yes, somehow", allows = true)
  private val all = listOf(bypass, edits, byHand, asBefore, unknown, refuse)

  /** An agent that shows a plan and waits for the answer. [late]: it says only after the request that it is about a plan. */
  private class Planner(private val choices: List<PermissionChoice>, private val late: Boolean) : AgentConnection {
    val answers = CopyOnWriteArrayList<String?>()
    private val answered = CompletableDeferred<Unit>()
    val more = CompletableDeferred<Unit>()
    override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit) = SessionInfo("s", emptyList(), null)
    override fun prompt(text: String): Flow<AgentEvent> = flow {
      emit(AgentEvent.ToolCallStarted("p1", "Ready to code?", if (late) "other" else "switch_mode"))
      emit(AgentEvent.PermissionAsked("r1", "p1", "Ready to code?", choices, toolKind = if (late) "other" else "switch_mode"))
      if (late) {
        more.await()
        emit(AgentEvent.ToolCallUpdated("p1", null, null, null, null, kind = "switch_mode"))
      }
      answered.await()
      emit(AgentEvent.TurnEnded("end_turn"))
    }
    override suspend fun answerPermission(requestId: String, choiceId: String?) { answers += choiceId; answered.complete(Unit) }
    override suspend fun selectModel(modelId: String) {}
    override suspend fun selectEffort(effortId: String) {}
    override suspend fun selectMode(modeId: String) = true
    override suspend fun confirmsMode(modeId: String) = true
    override fun isInMode(modeId: String) = true
    override suspend fun cancel() { answered.complete(Unit) }
    override fun close() { answered.complete(Unit) }
  }

  private class Rig(scope: CoroutineScope, val agent: Planner, folder: Path, review: Boolean, modes: Map<PermissionMode, String>) {
    val store = ThreadStore()
    private val definition = AgentDefinition(
      "planner", "Planner", modeIds = modes,
      planOptionModes = mapOf("edits" to PermissionMode.AUTO_ACCEPT_EDITS, "by-hand" to PermissionMode.SUPERVISED, "bypass" to PermissionMode.FULL_ACCESS), planOptionsAsBefore = setOf("as-before"),
    ) { agent }
    val id = store.create(folder.toString(), definition.id, null, "T", permissionMode = PermissionMode.PLAN, modeBeforePlan = PermissionMode.SUPERVISED,
                          review = if (review) ReviewMark(j3.review.ReviewOf("r", "T", ""), reviewer = identityOf(definition)) else null).id
    val session = ThreadSession(id, store, definition, scope)
    fun card() = store.transcript(id).filterIsInstance<TranscriptItem.Permission>().singleOrNull()
    suspend fun await(what: String, condition: () -> Boolean) = withTimeout(10_000) {
      try { while (!condition()) delay(5) }
      catch (e: kotlinx.coroutines.TimeoutCancellationException) { throw AssertionError("Waited too long for: $what. Card ${card()}, answers ${agent.answers}, ${store.transcript(id)}", e) }
    }
  }

  private val both = mapOf(PermissionMode.PLAN to "plan", PermissionMode.SUPERVISED to "ask", PermissionMode.AUTO_ACCEPT_EDITS to "edits", PermissionMode.FULL_ACCESS to "bypass")

  private fun rig(choices: List<PermissionChoice> = all, review: Boolean = true, late: Boolean = false, modes: Map<PermissionMode, String> = both, test: suspend CoroutineScope.(Rig, Path) -> Unit) = withTempHome { home ->
    agentTest { scope ->
      val folder = Files.createDirectories(home.resolve("work"))
      val r = Rig(scope, Planner(choices, late), folder, review, modes)
      val turn = launch { r.session.send("review it") }
      r.await("the card") { r.card() != null && r.session.revisionOf(r.card()!!.key) >= 0 && r.store.get(r.id)?.waitingOn != null }
      test(r, folder)
      r.session.planSave?.join()
      turn.join()
    }
  }

  @Test
  fun `only the answers that go on asking first and those that refuse are offered`() = rig { r, _ ->
    assertEquals(listOf(byHand, asBefore, refuse), r.card()!!.choices)
    r.session.answer(r.card()!!.key, "keep")
  }

  @Test
  fun `an answer that allows more does not reach the agent, also when it is given directly`() = rig { r, folder ->
    r.session.answer(r.card()!!.key, "bypass", r.session.revisionOf(r.card()!!.key))
    r.await("answered") { r.agent.answers.isNotEmpty() }
    assertEquals(listOf<String?>(null), r.agent.answers.toList())
    assertEquals(PermissionMode.PLAN, r.store.get(r.id)?.permissionMode)
    assertEquals(null, r.card()!!.chosenId)
    assertEquals(false, Files.exists(folder.resolve("docs")))
  }

  @Test
  fun `a request with the answers to a plan is one before the agent says so - bypass reaches it neither before nor after`() {
    rig(late = true) { r, _ ->
      assertEquals(listOf(byHand, asBefore, refuse), r.card()!!.choices)
      assertEquals("other", r.card()!!.kind)
      r.session.answer(r.card()!!.key, "bypass", r.session.revisionOf(r.card()!!.key))
      r.await("answered") { r.agent.answers.isNotEmpty() }
      assertEquals(listOf<String?>(null), r.agent.answers.toList())
      r.agent.more.complete(Unit)
    }
    // Answers that j3 has no word for are an ordinary request until the agent says what it asks about.
    val strange = listOf(unknown, refuse)
    rig(choices = strange, late = true) { r, _ ->
      assertEquals(strange, r.card()!!.choices)
      r.agent.more.complete(Unit)
      r.await("it is a plan") { r.card()!!.kind == "switch_mode" }
      assertEquals(listOf(refuse), r.card()!!.choices)
      r.session.answer(r.card()!!.key, "new", r.session.revisionOf(r.card()!!.key))
      r.await("answered") { r.agent.answers.isNotEmpty() }
      assertEquals(listOf<String?>(null), r.agent.answers.toList())
    }
  }

  @Test
  fun `an answer that was offered before it was a plan is looked at where it goes`() = rig(late = true) { r, _ ->
    r.agent.more.complete(Unit)
    r.await("it is a plan") { r.card()!!.kind == "switch_mode" }
    assertEquals(listOf(byHand, asBefore, refuse), r.card()!!.choices)
    r.session.answer(r.card()!!.key, "edits", r.session.revisionOf(r.card()!!.key))
    r.await("answered") { r.agent.answers.isNotEmpty() }
    assertEquals(listOf<String?>(null), r.agent.answers.toList())
  }

  @Test
  fun `with no answer that asks first the plan can only be refused, also where the agent has no word for it`() {
    rig(choices = listOf(bypass, edits, refuse)) { r, _ ->
      assertEquals(listOf(refuse), r.card()!!.choices)
      r.session.answer(r.card()!!.key, "keep")
    }
    rig(choices = listOf(bypass, unknown)) { r, _ ->
      val only = r.card()!!.choices.single()
      assertEquals(false, only.allows)
      r.session.answer(r.card()!!.key, only.id)
      r.await("answered") { r.agent.answers.isNotEmpty() }
      assertEquals(listOf<String?>(null), r.agent.answers.toList())
    }
    // An agent with a Plan mode and none that asks: whatever it answers to leads out of the review.
    rig(modes = mapOf(PermissionMode.PLAN to "plan")) { r, _ ->
      assertEquals(listOf(refuse), r.card()!!.choices)
      r.session.answer(r.card()!!.key, "keep")
    }
  }

  @Test
  fun `an accepted plan goes on in Supervised and is written to no file`() = rig { r, folder ->
    r.session.answer(r.card()!!.key, "by-hand")
    r.await("answered") { r.agent.answers.toList() == listOf("by-hand") }
    r.await("closed") { r.card()!!.resolved }
    r.session.planSave?.join()
    assertEquals(PermissionMode.SUPERVISED, r.store.get(r.id)?.permissionMode)
    assertEquals(false, Files.exists(folder.resolve("docs")))
    assertEquals(emptyList<String>(), r.store.transcript(r.id).filterIsInstance<TranscriptItem.Notice>().map { it.text })
  }

  @Test
  fun `a thread that is no review is offered all, and j3 goes to write its plan`() = rig(review = false) { r, _ ->
    assertEquals(all, r.card()!!.choices)
    r.session.answer(r.card()!!.key, "by-hand")
    r.await("closed") { r.card()!!.resolved }
    r.session.planSave?.join()
    assertEquals(listOf("The plan was not saved: the plan has no text."), r.store.transcript(r.id).filterIsInstance<TranscriptItem.Notice>().map { it.text })
  }
}
