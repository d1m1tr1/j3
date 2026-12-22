package j3.dev

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.intellij.openapi.application.EDT
import j3.J3Paths
import j3.agents.AgentDefinition
import j3.agents.AgentState
import j3.agents.ModelChoice
import j3.permissions.PermissionMode
import j3.sessions.SwitchCommand
import j3.sessions.SwitchSeen
import j3.sessions.SwitchSent
import j3.sessions.switchWord
import j3.settings.AgentCheck
import j3.threads.AgentIdentity
import j3.threads.AgentSegment
import j3.threads.J3Thread
import j3.threads.PreviousAgent
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import j3.ui.ThreadRow
import j3.ui.agentsBefore
import j3.ui.details.DetailsFacts
import j3.ui.details.DetailsView
import j3.ui.details.threadRows
import j3.ui.details.usage
import j3.ui.kit.Kit
import j3.ui.kit.KitThreadCard
import j3.ui.kit.KitThreadRow
import j3.ui.threadAgents
import j3.ui.threadsPanelState
import j3.ui.tipLines
import j3.usage.ThreadUsage
import j3.usage.UsageLimit
import j3.ui.LocalShown
import j3.ui.Shown
import j3.ui.chat.ChatState
import j3.ui.chat.NewThreadChoices
import j3.ui.chat.PickerSections
import j3.ui.chat.SwitchDialogSize
import j3.ui.chat.SwitchQuestion
import j3.ui.chat.SwitchQuestionView
import j3.ui.chat.SwitchRan
import j3.ui.chat.ranBy
import j3.ui.chat.switchQuestion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.image.BufferedImage
import javax.imageio.ImageIO

/** One picture of `switch-shots`: the [frame] of the board and its [variant], [width] wide, and what draws it. */
internal class SwitchShot(val frame: String, val variant: String, val width: Int, val draw: @Composable () -> Unit)

/**
 * `switch-shots` (#82): the frames of board `SwitchAgent` from the views of the app and made-up states, in j3 Light and
 * j3 Dark, as `dev-frame-switch-<frame>-<variant>-<width>-<light|dark>.png`. No thread, no agent.
 */
internal suspend fun switchShotsDev(): String {
  val made = ArrayList<String>()
  inBothThemes { theme ->
    suspend fun write(frame: String, variant: String, width: Int, image: BufferedImage) {
      withContext(Dispatchers.IO) { ImageIO.write(image, "png", J3Paths.home().resolve("dev-frame-switch-$frame-$variant-$width-$theme.png").toFile()) }
      made += "$frame-$variant-$width-$theme=${image.width}x${image.height}"
    }
    for (shot in switchShots()) {
      write(shot.frame, shot.variant, shot.width, withContext(Dispatchers.EDT) { StatesSheet.compose(shot.width, 1400) { Box(Modifier.width(shot.width.dp)) { shot.draw() } } })
    }
    switchChatShots(::write)
  }
  return "pictures=${made.size} $made"
}

private fun switchShots(): List<SwitchShot> = pickerShots() + questionShots() + detailsShots()

/** S1: the picker in a thread with messages. */
private fun pickerShots(): List<SwitchShot> {
  val agents = listOf("claude" to "Claude Code", "codex" to "Codex")
  val checks = (agents.associate { it.first to true } + ("opencode" to false)).mapValues { (_, signed) -> AgentCheck.Known(AgentState(true, "1", signed, "")) as AgentCheck }
  val models = listOf("opus" to "Opus 5.5", "sonnet" to "Sonnet 4.6", "haiku" to "Haiku 4.5").map { ModelChoice(it.first, it.second) }
  val efforts = listOf("low" to "Low", "medium" to "Medium", "high" to "High").map { ModelChoice(it.first, it.second) }
  fun shot(variant: String, refused: Map<String, String> = emptyMap(), added: Boolean = false, focused: Boolean = false, typed: String = ""): SwitchShot {
    val listed = agents + listOf("opencode" to "OpenCode") + if (added) listOf("custom:mine" to "My agent") else emptyList()
    val state = ChatState(
      "Round the cart totals", emptyList(), emptyList(), running = false, canSend = true, models = models, modelId = "opus", agentName = "Claude Code",
      permissionMode = PermissionMode.SUPERVISED, permissionModes = listOf(PermissionMode.SUPERVISED), efforts = efforts, effortId = "medium",
      newThread = NewThreadChoices(emptyList(), null, false, false, emptyList(), null, listed, "claude", locked = true), refusedAgents = refused,
    )
    return SwitchShot("s1", variant, PICKER_WIDTH) {
      CompositionLocalProvider(LocalShown provides if (focused) Shown(focused = true) else null) {
        PickerSections(state, checks, onAgent = {}, onModel = {}, onEffort = {}, onSetUp = {}, typed = typed)
      }
    }
  }
  return listOf(
    shot("normal"),
    shot("plan", mapOf("codex" to switchWord("fit.plan", "Codex")), focused = true),
    shot("review", mapOf("custom:mine" to switchWord("fit.review", "My agent")), added = true),
    shot("typed", typed = "claude-opus-5-6"),
  )
}

private const val PICKER_WIDTH = 300
private const val DETAILS_HEIGHT = 420

/** S2: the question. */
private fun questionShots(): List<SwitchShot> {
  fun agent(id: String, name: String, custom: Boolean = false) =
    AgentDefinition(id, name, custom = if (custom) j3.settings.CustomAgent(id, name, listOf("my-agent")) else null) { error("A picture starts no agent") }
  val codex = agent("codex", "Codex")
  val whole = SwitchSent(any = true, omitted = false, first = false, plan = false, notes = false)
  fun seen(sent: SwitchSent = whole, reply: Long? = null, subagents: Int = 0, commands: List<SwitchCommand> = emptyList(), note: String? = null) =
    SwitchSeen(0, AgentIdentity("codex"), PermissionMode.SUPERVISED, reply, emptyMap(), sent, subagents = subagents, commands = commands, modeNote = note)
  fun asked(seen: SwitchSeen, to: AgentDefinition = codex, ran: SwitchRan = SwitchRan.NOTHING) = switchQuestion(to, seen, ranBy(seen, ran))
  val dev = SwitchCommand("npm run dev", true)
  val running = seen(reply = 1, subagents = 2, commands = listOf(dev))
  fun shot(variant: String, question: SwitchQuestion, narrow: Boolean = false) =
    SwitchShot("s2", variant, if (narrow) SwitchDialogSize.narrow else SwitchDialogSize.width) { SwitchQuestionView(question, pressed = false, narrow = narrow, onCancel = {}, onSwitch = {}) }
  return listOf(
    shot("idle", asked(seen())),
    shot("running", asked(running)),
    shot("long", asked(seen(whole.copy(omitted = true, first = true, plan = true)))),
    shot("mode", asked(seen(note = "Auto becomes Supervised. OpenCode has no Auto."), agent("opencode", "OpenCode"))),
    shot("ended", asked(seen(), ran = SwitchRan.REPLY)),
    shot("added", asked(seen(), agent("custom:mine", "My agent", true))),
    shot("notes", asked(seen(whole.copy(notes = true)))),
    shot("other", asked(seen(whole.copy(continues = "x", continuesTitle = "Plan the release")))),
    shot("keeps", asked(seen(reply = 1, commands = listOf(SwitchCommand("npm run dev", false))))),
    shot("running", asked(running), narrow = true),
    shot("keeps", asked(seen(reply = 1, commands = listOf(SwitchCommand("npm run dev", false)))), narrow = true),
  )
}

/** S3 and S6: the thread row, its card, and the blocks of Details that name the agents. */
private fun detailsShots(): List<SwitchShot> {
  val now = System.currentTimeMillis()
  val names = mapOf("claude" to "Claude Code", "codex" to "Codex")
  val one = J3Thread("t1", "Round the cart totals", "/x/shop", "claude", "Opus 5.5", ThreadState.IDLE, null, createdAt = now - 5_400_000, updatedAt = now, finishedAt = now - 240_000, readAt = now, lastSaid = "The totals are rounded once per order.")
  val limits = listOf(UsageLimit("five_hour", null, 12.0, now / 1000 + 13_260))
  val two = one.copy(
    agentId = "codex", segment = 1, modelId = "GPT-5.5", effortId = "Medium", state = ThreadState.WORKING, turnStartedAt = now - 28_000, usage = ThreadUsage(18_000, 272_000, limits = limits, limitsAt = now / 1000),
    segments = listOf(AgentSegment(0, AgentIdentity("claude"), "Claude Code", ThreadUsage(90_000, 200_000, cost = 0.42, currency = "USD"))),
  )
  val waits = one.copy(agentId = "codex", segment = 1, opening = true, modelId = null, previous = PreviousAgent(AgentIdentity("claude"), "Claude Code", 0))
  val plan = one.copy(id = "t2", title = "Plan the release", lastSaid = "The plan has 6 steps.", finishedAt = now - 3_600_000)
  val items = (1..5).map { TranscriptItem.UserMessage("t$it-u", "m$it", agentId = if (it > 3) "codex" else null) }
  fun rows(threads: List<J3Thread>, selected: String? = null) =
    threadsPanelState(threads, nowMs = now, selectedId = selected, before = { if (it.id == "t1") agentsBefore(two, items, names::get) else emptyList() }).groups.flatMap { it.rows }
  fun row(row: ThreadRow): @Composable () -> Unit = { KitThreadRow(row, buttons = {}) }
  fun list(variant: String, frame: String, width: Int, rows: List<ThreadRow>) = SwitchShot(frame, variant, width) { Column(Modifier.background(Kit.colors.surfaceIsland)) { for (r in rows) row(r)() } }
  val agents = threadAgents(two, items, names::get)
  val facts = DetailsFacts(
    title = two.title, threadId = two.id, usage = usage(two.usage, now / 1000, "/status", 5, agents), started = true,
    thread = threadRows(two, "Codex", 5, now, java.time.ZoneId.systemDefault(), true, agents = agents),
  )
  return listOf(
    list("row-before", "s3", 328, rows(listOf(one))), list("row-after", "s3", 328, rows(listOf(waits), selected = "t1")),
    list("list", "s6", 328, rows(listOf(two, plan))), list("list", "s6", 200, rows(listOf(two))),
    SwitchShot("s6", "card", 262) { KitThreadCard(tipLines(rows(listOf(two)).single())) },
    SwitchShot("s6", "details", 328) { Box(Modifier.height(DETAILS_HEIGHT.dp)) { DetailsView(facts, emptySet()) } },
  )
}

/**
 * `switch-dialog` (#82): the question in its own window, over a thread of a store of its own: its size as it opens, after
 * a row came and at 320, and that a cancel closes it. Written to `dev-frame-switch-window-<n>.png`. No agent is started.
 */
internal suspend fun switchDialogDev(project: com.intellij.openapi.project.Project): String {
  val root = java.nio.file.Files.createDirectories(J3Paths.home().resolve("dev-switch-dialog"))
  val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Default)
  val said = ArrayList<String>()
  try {
    val modes = j3.agents.AgentDefinitions.claude.modeIds
    fun agent(id: String, name: String) = AgentDefinition(id, name, modeIds = modes) { error("The dev run starts no agent") }
    val agents = listOf(agent("claude", "Claude Code"), agent("codex", "Codex"))
    val store = j3.threads.ThreadStore(root.resolve("threads"))
    val id = store.create(root.toString(), "claude", null, "Round the cart totals").id
    store.append(id, TranscriptItem.UserMessage("t1-u", "Round the totals per order, not per line."))
    val session = j3.sessions.ThreadSession(id, store, agents[0], scope, currentAgent = { wanted -> agents.firstOrNull { it.id == wanted } }, keepsNotes = true)
    for ((n, narrow) in listOf(false, true).withIndex()) {
      val asking = j3.ui.chat.SwitchAsking(session, { agents[1] }, "Codex", scope)
      asking.look()
      val dialog = withContext(Dispatchers.EDT) { j3.ui.chat.SwitchDialog(project, asking, null, narrow, modal = false).also { it.show() } }
      suspend fun picture(name: String) {
        kotlinx.coroutines.delay(1_500)
        val size = withContext(Dispatchers.EDT) {
          val pane = dialog.contentPane
          val image = BufferedImage(pane.width, pane.height, BufferedImage.TYPE_INT_RGB)
          image.createGraphics().let { pane.paint(it); it.dispose() }
          ImageIO.write(image, "png", J3Paths.home().resolve("dev-frame-switch-window-$n-$name.png").toFile())
          "${pane.width}x${pane.height} title='${dialog.title}' focus=${java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().let { "${it.focusedWindow?.javaClass?.simpleName}/${it.focusOwner?.javaClass?.simpleName} own=${it.focusedWindow === dialog.window}" }}"
        }
        said += "$n $name $size"
      }
      picture("opened")
      store.append(id, TranscriptItem.UserMessage("t${n + 2}-u", "x".repeat(30_000)))
      asking.look()
      picture("longer")
      // The keys of the user, to what has the focus: Enter cancels the first question; Tab, then Enter, switches in the second.
      suspend fun press(code: Int) = withContext(Dispatchers.EDT) {
        val owner = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner ?: return@withContext
        for (type in listOf(java.awt.event.KeyEvent.KEY_PRESSED, java.awt.event.KeyEvent.KEY_RELEASED)) {
          owner.dispatchEvent(java.awt.event.KeyEvent(owner, type, System.currentTimeMillis(), 0, code, java.awt.event.KeyEvent.CHAR_UNDEFINED))
        }
      }
      if (narrow) press(java.awt.event.KeyEvent.VK_TAB)
      kotlinx.coroutines.delay(300)
      press(java.awt.event.KeyEvent.VK_ENTER)
      kotlinx.coroutines.delay(1_500)
      said += "closed=${withContext(Dispatchers.EDT) { !dialog.isVisible }} over=${asking.over.isCompleted} agent=${store.get(id)?.agentId}"
    }
  }
  finally {
    (scope.coroutineContext[kotlinx.coroutines.Job])?.cancel()
    runCatching { root.toFile().deleteRecursively() }
  }
  return said.joinToString("; ")
}
