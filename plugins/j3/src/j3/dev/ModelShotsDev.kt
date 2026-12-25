package j3.dev

import j3.ui.kit.Kit
import j3.ui.kit.KitSpace.dp as S
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.intellij.openapi.application.EDT
import j3.J3Paths
import j3.agents.AgentState
import j3.agents.ModelChoice
import j3.permissions.PermissionMode
import j3.ui.LocalShown
import j3.ui.Shown
import j3.ui.chat.ChatState
import j3.ui.chat.GonePick
import j3.ui.chat.ModelsNote
import j3.ui.chat.NewThreadChoices
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.imageio.ImageIO

private const val CHANGED_MODEL_WIDTH = 560

/**
 * `model-shots` (part 46): the picker of a new thread in the states of board `ModelAtStart`, drawn off screen from
 * made-up states in J3 Light and J3 Dark (`dev-frame-model-start-<light|dark>.png`): 1 looking and filled, 2 no
 * models, 3 a pick no longer offered with the line over the box, 4 Claude Code then Codex. A typed model ID that is not in the list (board `SwitchAgent`, S1) goes to
 * `dev-frame-model-id-<light|dark>.png`, the list of an older adapter (#111) to `dev-frame-model-adapter-<light|dark>.png`. No thread, no agent.
 */
internal suspend fun modelShotsDev(): String {
  val agents = listOf("claude" to "Claude Code", "codex" to "Codex", "antigravity" to "Antigravity")
  // Each agent as one that runs and is signed in: the picker lists them as the board does.
  val checks = agents.associate { it.first to readyForShots(it.first, signedIn = true) }
  val codex = listOf("gpt-6.2-sol" to "GPT-6.2 Sol", "gpt-6.2-astra" to "GPT-6.2 Astra", "gpt-6.1-terra" to "GPT-6.1 Terra", "gpt-6.1-sol" to "GPT-6.1 Sol", "gpt-6-astra" to "GPT-6 Astra")
    .map { ModelChoice(it.first, it.second) }
  val claude = listOf("default" to "Default (recommended)", "opus" to "Opus 5.5", "fable" to "Fable 5.2", "sonnet" to "Sonnet 5.5").map { ModelChoice(it.first, it.second) }
  val levels = listOf("low" to "Low", "medium" to "Medium", "high" to "High", "xhigh" to "Xhigh").map { ModelChoice(it.first, it.second) }
  fun state(agentId: String, models: List<ModelChoice>, modelId: String?, efforts: List<ModelChoice>, note: ModelsNote? = null, gone: GonePick? = null): ChatState {
    val name = agents.first { it.first == agentId }.second
    return ChatState(
      "New thread", emptyList(), emptyList(), running = false, canSend = true, models = models, modelId = modelId, agentName = name,
      permissionMode = PermissionMode.SUPERVISED, permissionModes = listOf(PermissionMode.SUPERVISED), efforts = efforts, effortId = efforts.getOrNull(2)?.id,
      newThread = NewThreadChoices(emptyList(), null, false, false, emptyList(), null, agents, agentId, locked = false),
      modelsNote = note, gonePick = gone,
    )
  }
  val gone = GonePick("gpt-6.2-astra", "GPT-6.2 Astra", "GPT-6.2 Sol")
  val scenes = listOf(
    "1 looking" to state("codex", emptyList(), null, emptyList(), ModelsNote.LOOKING),
    "1 filled" to state("codex", codex, "gpt-6.2-sol", levels),
    "2 none" to state("antigravity", emptyList(), null, emptyList(), ModelsNote.NONE),
    "3 gone" to state("codex", codex.filter { it.id != gone.id }, gone.id, levels, gone = gone),
    "4 before" to state("claude", claude, "opus", levels),
    "4 after" to state("codex", codex, "gpt-6.2-sol", levels),
  )
  val sizes = ArrayList<String>()
  inBothThemes { theme ->
    val pictures = withContext(Dispatchers.EDT) {
      scenes.map { (name, scene) ->
        StatesSheet.compose(330, 700) {
          Box(Modifier.background(Kit.colors.surfaceFrame).padding(S.s3)) {
            j3.ui.chat.PickerSections(scene, checks, onAgent = {}, onModel = {}, onEffort = {}, onSetUp = {})
          }
        }
      }
    }
    val line = withContext(Dispatchers.EDT) {
      StatesSheet.compose(600, 120) {
        Column(Modifier.background(Kit.colors.surfaceFrame).padding(S.s3).width(CHANGED_MODEL_WIDTH.dp)) {
          j3.ui.chat.GoneLine(j3.ui.chat.goneLine(gone, "Codex"))
        }
      }
    }
    // Board `SwitchAgent`, S1: a typed ID that is not in the list, the field in focus.
    val short = listOf("opus" to "Opus 5.5", "sonnet" to "Sonnet 4.6", "haiku" to "Haiku 4.5").map { ModelChoice(it.first, it.second) }
    val typed = withContext(Dispatchers.EDT) {
      listOf("", "claude-opus-5-6").map { words ->
        StatesSheet.compose(330, 500) {
          Box(Modifier.background(Kit.colors.surfaceFrame).padding(S.s3)) {
            CompositionLocalProvider(LocalShown provides if (words.isEmpty()) null else Shown(focused = true)) {
              j3.ui.chat.PickerSections(state("claude", short, "opus", levels.take(3)), checks, onAgent = {}, onModel = {}, onEffort = {}, onSetUp = {}, typed = words)
            }
          }
        }
      }
    }
    // Board `2026-12-25-adapters`, A4 (#111): while the new adapter downloads, and a moment after.
    val opus = { version: String -> listOf("default" to "Default (recommended)", "opus" to "Opus $version", "sonnet" to "Sonnet $version").map { ModelChoice(it.first, it.second) } }
    val adapter = withContext(Dispatchers.EDT) {
      listOf(state("claude", opus("5.5"), "default", emptyList()).copy(modelsKept = true, modelsOlder = true), state("claude", opus("5.6"), "default", emptyList())).map { scene ->
        StatesSheet.compose(330, 500) {
          Box(Modifier.background(Kit.colors.surfaceFrame).padding(S.s3)) {
            j3.ui.chat.PickerSections(scene, checks, onAgent = {}, onModel = {}, onEffort = {}, onSetUp = {})
          }
        }
      }
    }
    ImageIO.write(StatesSheet.beside(adapter), "png", J3Paths.home().resolve("dev-frame-model-adapter-$theme.png").toFile())
    ImageIO.write(StatesSheet.beside(typed), "png", J3Paths.home().resolve("dev-frame-model-id-$theme.png").toFile())
    val sheet = StatesSheet.stack(listOf(StatesSheet.beside(pictures.take(2)), pictures[2], StatesSheet.beside(listOf(pictures[3], line)), StatesSheet.beside(pictures.drop(4))),
                                  listOf("1 · The list is not known yet", "2 · The agent lists no models", "3 · A pick that the agent no longer offers", "4 · The agent changes before the first message"))
    ImageIO.write(sheet, "png", J3Paths.home().resolve("dev-frame-model-start-$theme.png").toFile())
    sizes += "$theme=${sheet.width}x${sheet.height}"
  }
  return "pictures=$sizes"
}

/** The agent [agentId] as one whose program is there and answered, for a picture or a test. No such program is looked for. */
internal fun readyForShots(agentId: String, signedIn: Boolean?): j3.agents.Readiness {
  val path = "/usr/local/bin/$agentId"
  val program = j3.agents.InstalledProgram(agentId, path, path, j3.agents.FileMark(path, 0, 0), located = false, script = false)
  return j3.agents.Readiness(agentId, j3.agents.ProgramFound.There(program), null, null, AgentState(true, null, signedIn, ""))
}
