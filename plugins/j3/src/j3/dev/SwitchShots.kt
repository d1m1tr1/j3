package j3.dev

import androidx.compose.foundation.layout.Box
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
    for (shot in switchShots()) {
      val image: BufferedImage = withContext(Dispatchers.EDT) { StatesSheet.compose(shot.width, 1400) { Box(Modifier.width(shot.width.dp)) { shot.draw() } } }
      withContext(Dispatchers.IO) { ImageIO.write(image, "png", J3Paths.home().resolve("dev-frame-switch-${shot.frame}-${shot.variant}-${shot.width}-$theme.png").toFile()) }
      made += "${shot.frame}-${shot.variant}-${shot.width}-$theme=${image.width}x${image.height}"
    }
  }
  return "pictures=${made.size} $made"
}

private fun switchShots(): List<SwitchShot> = pickerShots() + questionShots()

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
