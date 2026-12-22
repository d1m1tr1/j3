package j3.dev

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import com.intellij.openapi.application.EDT
import j3.J3Paths
import j3.agents.AgentConnection
import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.agents.AgentEvent
import j3.agents.KnownModels
import j3.agents.Message
import j3.agents.ModelChoice
import j3.agents.SessionInfo
import j3.agents.StartTooLong
import j3.agents.ToolStatus
import j3.sessions.ThreadSession
import j3.sessions.switchText
import j3.threads.AgentIdentity
import j3.threads.AgentSegment
import j3.threads.HandoverState
import j3.threads.J3Thread
import j3.threads.PreviousAgent
import j3.threads.SentHandover
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.ui.chat.ChatView
import j3.ui.chat.ChatViewModel
import j3.ui.kit.Kit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path

private const val CLAUDE_SAID = "Done. The totals are rounded once per order. 12 tests pass. The tax line still uses the old rounding."

/** An agent of a picture: it starts no program. [fails] is what its start throws. Its replies are [answer], or run until they are stopped. */
private class PictureAgent(private val answer: String? = null, private val fails: () -> Exception?) : AgentConnection {
  private val over = CompletableDeferred<Unit>()
  override suspend fun start(cwd: Path, resumeSessionId: String?, onStatus: (String) -> Unit): SessionInfo {
    fails()?.let { throw it }
    return SessionInfo("picture", emptyList(), null, modeIds = listOf("default"), currentModeId = "default")
  }
  override fun prompt(text: String): Flow<AgentEvent> = flow {
    if (answer != null) {
      emit(AgentEvent.MessageChunk(answer))
      emit(AgentEvent.TurnEnded("end_turn"))
      return@flow
    }
    emit(AgentEvent.MessageChunk("I look at the totals."))
    over.await()
    emit(AgentEvent.TurnEnded("cancelled"))
  }
  override suspend fun answerPermission(requestId: String, choiceId: String?) {}
  override suspend fun selectModel(modelId: String) {}
  override suspend fun selectEffort(effortId: String) {}
  override suspend fun selectMode(modeId: String): Boolean = true
  override suspend fun cancel() { over.complete(Unit) }
  override fun close() { over.complete(Unit) }
}

/** A thread of a store of its own, with its session and its view, for one picture. */
private class PictureThread(val store: ThreadStore, val id: String, val session: ThreadSession, val model: ChatViewModel) {
  suspend fun until(what: () -> Boolean) = withTimeout(10_000) { while (!what()) delay(20) }
}

/**
 * The frames of the chat for `switch-shots` (S3 to S6): the whole chat of a thread with its box, from the view of the
 * app over a store in the dev home that is removed afterwards. The states are made by the session itself where it can.
 * Gives each picture to [write] with its frame, variant and width. No program is started.
 */
internal suspend fun switchChatShots(write: suspend (frame: String, variant: String, width: Int, BufferedImage) -> Unit) {
  val root = Files.createDirectories(J3Paths.home().resolve("dev-switch-states"))
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  try {
    var fails: () -> Exception? = { null }
    val modes = AgentDefinitions.claude.modeIds
    val claude = AgentDefinition("claude", "Claude Code", modeIds = modes) { PictureAgent { null } }
    val codex = AgentDefinition("codex", "Codex", modeIds = modes) { PictureAgent { fails() } }
    val agents = listOf(claude, codex)
    val known = KnownModels(root.resolve("models.json"))
    known.put("codex", null, listOf(ModelChoice("gpt", "GPT-5.5")), listOf(ModelChoice("medium", "Medium")), "gpt", "medium")
    known.put("claude", null, listOf(ModelChoice("opus", "Opus 5.5")), listOf(ModelChoice("medium", "Medium")), "opus", "medium")

    fun user(turn: Int, text: String, agent: String?, seconds: Long? = 30, handover: SentHandover? = null) = TranscriptItem.UserMessage("t$turn-u", text, seconds = seconds, agentId = agent, handover = handover)
    fun said(turn: Int, text: String) = TranscriptItem.AgentMessage("t$turn-m0", text)
    fun steps(turn: Int, count: Int) = (1..count).map { TranscriptItem.ToolCall("t$turn-c$it", "src/$it", if (it % 2 == 0) "read" else "execute", ToolStatus.DONE, null, null) }
    val firstTurn = listOf(user(1, "Round the totals per order, not per line.", null, 72)) + steps(1, 9) + said(1, CLAUDE_SAID)

    fun thread(items: List<TranscriptItem>, change: (J3Thread) -> J3Thread = { it }): PictureThread {
      val home = root.resolve("threads-${System.nanoTime()}")
      val store = ThreadStore(home)
      val id = store.create(root.toString(), "claude", null, "Round the cart totals").id
      for (item in items) store.append(id, item)
      store.update(id) { change(it.copy(modelId = "opus", effortId = "medium", finishedAt = System.currentTimeMillis())) }
      val session = ThreadSession(id, store, agents.first { it.id == store.get(id)!!.agentId }, scope, currentAgent = { wanted -> agents.firstOrNull { it.id == wanted } }, knownModels = known,
                                  claudeConfig = { root.resolve("no-claude") })
      val model = ChatViewModel(id, store, session, "Claude Code", claude.modes, scope, comments = j3.review.ReviewComments(home), drafts = j3.ui.chat.Drafts(home),
                                agents = agents, known = known, signIns = j3.settings.SignIns(find = { wanted -> agents.firstOrNull { it.id == wanted } }, offered = { true }, open = { _, _ -> }))
      return PictureThread(store, id, session, model)
    }
    val closed = AgentSegment(0, AgentIdentity("claude"), "Claude Code")
    fun waits(thread: J3Thread) = thread.copy(agentId = "codex", segment = 1, opening = true, handoffDue = true, modelId = null, effortId = null, previous = PreviousAgent(AgentIdentity("claude"), "Claude Code", 0, sessionId = "s"))
    fun moved(thread: J3Thread) = thread.copy(agentId = "codex", segment = 1, segments = listOf(closed), modelId = "gpt", handoffSettled = "a")

    suspend fun draw(frame: String, variant: String, shown: PictureThread, vararg sizes: Pair<Int, Int>) {
      shown.until { !shown.model.state.value.loading && shown.model.state.value.newThread != null }
      for ((width, height) in sizes) {
        val image = withContext(Dispatchers.EDT) {
          // What the view reads by itself (the draft, the layout of its list) comes between the frames.
          StatesSheet.compose(width, height, whole = true, frames = 30, act = { scene -> repeat(20) { Thread.sleep(20); scene.render(it * 1_000_000L) } }) {
            Box(Modifier.fillMaxSize().background(Kit.colors.surfaceIsland)) { ChatView(shown.model, chooseFiles = { emptyList() }) }
          }
        }
        write(frame, variant, width, image)
      }
    }

    draw("s3", "chat", thread(firstTurn, ::waits), 672 to 420, 320 to 460)

    val carried = SentHandover(1, "a", "codex", "Codex", "OpenAI", switchText(firstTurn, j3.sessions.handoffMask(emptyList()))!!.text, HandoverState.TAKEN)
    val later = listOf(user(2, "Fix the tax line too.", "codex", 28, carried)) + steps(2, 4) + said(2, "The tax line now uses `Order.total`. I ran the 12 tests again and they pass.") +
                listOf(user(3, "Is the change in the changelog?", "codex"), said(3, "Not yet. Shall I add it?"))
    draw("s4", "closed", thread(firstTurn + later, ::moved), 672 to 760, 320 to 860)
    draw("s4", "open", thread(firstTurn + later, ::moved).also { j3.ui.chat.WorkLogDev.open.value = it.id to setOf("switched:t2-u") }, 672 to 1000, 320 to 1300)
    j3.ui.chat.WorkLogDev.open.value = null

    // The failures are the session's own: the message goes, and comes back to the box.
    suspend fun failed(variant: String, why: () -> Exception) {
      fails = why
      val shown = thread(firstTurn, ::waits)
      shown.until { shown.model.state.value.newThread != null }
      shown.model.send("Fix the tax line too.")
      shown.until { shown.model.state.value.switchLine?.warns == true && !shown.session.busy }
      j3.ui.chat.DraftWrites.await(shown.id)
      draw("s5", variant, shown, 672 to 420, 320 to 520)
      fails = { null }
    }
    failed("sign-in") { com.agentclientprotocol.protocol.JsonRpcException(j3.agents.AUTH_REQUIRED_CODE, "Authentication required") }
    failed("time") { StartTooLong("Codex did not start within 120 s.", "120 s") }

    val queued = thread(firstTurn)
    queued.session.submit("Show the tax per rate.")
    queued.until { queued.store.transcript(queued.id).any { it.key.startsWith("t2-m") } }
    for (text in listOf("Fix the tax line too.", "Then add it to the changelog.")) queued.session.submit(Message(text))
    queued.session.deliverFromThread(j3.talk.ThreadFacts("other", "Plan the release", "Claude Code", root.toString(), ThreadState.IDLE, null, false), "Are the totals done?", onDropped = {})
    queued.session.switchAgent(codex, queued.session.switchSeen(codex)!!)
    queued.until { queued.model.state.value.switchLine != null && queued.model.state.value.approvedForOther.isNotEmpty() }
    queued.model.pickerOpened().join()
    draw("s5", "queue", queued, 672 to 520, 320 to 640)

    val cut = firstTurn + listOf(user(2, "Show the tax per rate", "codex", 28, carried), said(2, "Here they are.")) + TranscriptItem.Cut("cut-1", "t2-u", 1)
    draw("s5", "rewind", thread(cut) { moved(it).copy(handoffDue = true) }, 672 to 460, 320 to 520)
    draw("before", "one-agent", thread(firstTurn), 672 to 420)
  }
  finally {
    scope.cancel()
    runCatching { root.toFile().deleteRecursively() }
  }
}

/**
 * `switch-run` (#82): one whole pass through the view and the session of a thread, with two agents that start no program:
 * a reply, the question, Switch, Back, Switch, a message, the text that was sent, a rewind and its Undo. Gives what the
 * thread showed after each step, and the chat after the message and after the rewind as pictures. No window is used.
 */
internal suspend fun switchRunDev(): String {
  val root = Files.createDirectories(J3Paths.home().resolve("dev-switch-run"))
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  val said = ArrayList<String>()
  try {
    val modes = AgentDefinitions.claude.modeIds
    val claude = AgentDefinition("claude", "Claude Code", modeIds = modes) { PictureAgent(CLAUDE_SAID) { null } }
    val codex = AgentDefinition("codex", "Codex", modeIds = modes) { PictureAgent("The tax line now uses `Order.total`.") { null } }
    val agents = listOf(claude, codex)
    val store = ThreadStore(root.resolve("threads"))
    val id = store.create(root.toString(), "claude", null, "New thread").id
    val session = ThreadSession(id, store, claude, scope, currentAgent = { wanted -> agents.firstOrNull { it.id == wanted } }, claudeConfig = { root.resolve("no-claude") })
    val asker = j3.ui.chat.SwitchAsker { asking, _ ->
      said += "asked='${asking.question.value?.sent}'"
      asking.question.value?.let(asking::press)
      asking.over.await()
    }
    val model = ChatViewModel(id, store, session, "Claude Code", claude.modes, scope, comments = j3.review.ReviewComments(root.resolve("threads")), drafts = j3.ui.chat.Drafts(root.resolve("threads")),
                              agents = agents, askSwitch = asker)
    val run = PictureThread(store, id, session, model)
    fun shows(step: String) {
      val state = model.state.value
      val blocks = state.blocks.map { block ->
        when (block) {
          is j3.ui.chat.ChatBlock.TurnHead -> block.agent.name
          is j3.ui.chat.ChatBlock.Switched -> "[${j3.ui.chat.continuesLine(block.handover)}, ${j3.ui.chat.sentHead(block.handover)}]"
          is j3.ui.chat.ChatBlock.Single -> block.item::class.simpleName.orEmpty()
          else -> block::class.simpleName.orEmpty()
        }
      }
      said += "$step: agent=${state.agentName} line='${state.switchLine?.text.orEmpty()}' chat=$blocks"
    }
    suspend fun picture(name: String) {
      val image = withContext(Dispatchers.EDT) {
        StatesSheet.compose(672, 620, whole = true, frames = 30, act = { scene -> repeat(20) { Thread.sleep(20); scene.render(it * 1_000_000L) } }) {
          Box(Modifier.fillMaxSize().background(Kit.colors.surfaceIsland)) { ChatView(model, chooseFiles = { emptyList() }) }
        }
      }
      withContext(Dispatchers.IO) { javax.imageio.ImageIO.write(image, "png", J3Paths.home().resolve("dev-frame-switch-run-$name.png").toFile()) }
    }
    suspend fun sends(text: String) {
      model.send(text)
      run.until { !session.busy && store.transcript(id).any { it is TranscriptItem.UserMessage && it.text == text } && !model.state.value.running }
    }
    run.until { model.state.value.newThread != null }
    sends("Round the totals per order, not per line.")
    run.until { model.state.value.newThread?.locked == true }
    shows("a reply")
    model.pickAgent("codex")
    run.until { model.state.value.switchLine != null }
    shows("Switch")
    // The view takes the next pick when the question is over, a moment after the line shows.
    delay(300)
    model.switchBack()
    run.until { model.state.value.agentName == "Claude Code" && model.state.value.switchLine == null }
    shows("Back")
    delay(300)
    model.pickAgent("codex")
    run.until { model.state.value.switchLine != null }
    sends("Fix the tax line too.")
    run.until { model.state.value.blocks.any { it is j3.ui.chat.ChatBlock.Switched } }
    shows("a message")
    picture("message")
    val message = store.transcript(id).last { it is TranscriptItem.UserMessage } as TranscriptItem.UserMessage
    session.rewind(message.key, restoreFiles = false)
    run.until { model.state.value.switchLine != null }
    shows("a rewind")
    picture("rewind")
    session.undoRewind(store.transcript(id).last { it is TranscriptItem.Cut }.key)
    run.until { model.state.value.blocks.any { it is j3.ui.chat.ChatBlock.Switched } }
    shows("Undo")
  }
  catch (e: kotlinx.coroutines.TimeoutCancellationException) {
    said += "ERROR: a step did not come"
  }
  finally {
    scope.cancel()
    runCatching { root.toFile().deleteRecursively() }
  }
  return said.joinToString("; ")
}
