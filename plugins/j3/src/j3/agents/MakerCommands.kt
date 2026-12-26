package j3.agents

import j3.settings.installPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * The commands by which the makers of the agents install them (spec 2026-12-23, "Install"). They are fixed here, word
 * for word as the makers' pages gave them: no part of one comes from a file, an agent, a setting or the network. j3 adds
 * nothing to them, and leaves out each way that needs an administrator.
 */

/** A way to install an agent. [label] is its word in the window. */
enum class MakerWay(val label: String) { INSTALLER("Installer"), WINGET("WinGet"), HOMEBREW("Homebrew"), NPM("npm") }

/** The systems that a command is for. */
enum class MakerSystem { UNIX, WINDOWS, BOTH }

/** One command of a maker, as its [page] gives it. */
data class MakerCommand(
  val way: MakerWay, val command: String, val page: String,
  /** The maker says that this way is the one to take. */
  val recommended: Boolean = false,
  /** Homebrew has it for a Mac only. */
  val cask: Boolean = false,
  /** The lowest major version of Node.js. */
  val node: Int? = null,
  /** The program that the text of a script is handed to behind a pipe: `bash` or `sh`; null: no pipe. */
  val pipedTo: String? = null,
  /** The host that the script comes from; empty when none is downloaded by the command itself. */
  val from: String = "",
  /** The script can add a line to the settings of the user's shell. */
  val editsShell: Boolean = false,
  /** The key of a sentence of the maker's that the window shows ([versionWord]). */
  val note: String? = null,
  val system: MakerSystem = MakerSystem.UNIX,
  /** It is a line of Windows PowerShell. */
  val powershell: Boolean = false,
  /** The script adds the folder of the program to the user's PATH. */
  val addsPath: Boolean = false,
  /** The day on which [page] was read. */
  val readOn: String = COMMANDS_READ_ON,
)

/** What Google says of Gemini CLI stands with each of its ways, and when there is none. */
private const val GEMINI_NOTE = "install.note.gemini"

/** The day on which the makers' pages were read for Mac and Linux, and for npm. The window shows it. */
const val COMMANDS_READ_ON: String = "2026-12-26"

/** The version of j3 for which the makers' pages were last compared with this list. */
const val COMMANDS_CHECKED_FOR: String = "0.1.9"

/** The day on which they were read for Windows. */
private const val WINDOWS_READ_ON = "2026-12-26"

private const val CLAUDE_PAGE = "https://code.claude.com/docs/en/setup"
private const val CODEX_PAGE = "https://github.com/openai/codex"
private const val ANTIGRAVITY_PAGE = "https://antigravity.google/docs/getting-started?tab=cli"
private const val GEMINI_PAGE = "https://geminicli.com/docs/get-started/installation/"
private const val OPENCODE_PAGE = "https://opencode.ai/docs/"
private const val COPILOT_PAGE = "https://docs.github.com/en/copilot/how-tos/copilot-cli/set-up-copilot-cli/install-copilot-cli"

/** A script for PowerShell, which its text is handed to. */
private fun windowsScript(command: String, page: String, from: String, recommended: Boolean = false, note: String? = null) = MakerCommand(
  MakerWay.INSTALLER, command, page, recommended, pipedTo = "iex", from = from, note = note, system = MakerSystem.WINDOWS, powershell = true, readOn = WINDOWS_READ_ON,
)

/** By agent id, in the order in which they are offered: the way that the maker recommends, else the order of its page. */
val MAKER_COMMANDS: Map<String, List<MakerCommand>> = mapOf(
  "claude" to listOf(
    MakerCommand(MakerWay.INSTALLER, "curl -fsSL https://claude.ai/install.sh | bash", CLAUDE_PAGE, recommended = true, pipedTo = "bash", from = "claude.ai", note = "install.note.claudeInstaller"),
    MakerCommand(MakerWay.HOMEBREW, "brew install --cask claude-code", CLAUDE_PAGE, cask = true, note = "install.note.claudeHomebrew"),
    windowsScript("irm https://claude.ai/install.ps1 | iex", CLAUDE_PAGE, "claude.ai", recommended = true, note = "install.note.claudeWindows"),
    MakerCommand(MakerWay.WINGET, "winget install Anthropic.ClaudeCode", CLAUDE_PAGE, note = "install.note.claudeWinGet", system = MakerSystem.WINDOWS, readOn = WINDOWS_READ_ON),
    MakerCommand(MakerWay.NPM, "npm install -g @anthropic-ai/claude-code@latest", CLAUDE_PAGE, node = 18, system = MakerSystem.BOTH),
  ),
  "codex" to listOf(
    MakerCommand(MakerWay.INSTALLER, "curl -fsSL https://chatgpt.com/codex/install.sh | sh", CODEX_PAGE, pipedTo = "sh", from = "chatgpt.com", editsShell = true, note = "install.note.codexInstaller"),
    // It starts PowerShell itself.
    windowsScript("powershell -ExecutionPolicy ByPass -c \"irm https://chatgpt.com/codex/install.ps1 | iex\"", CODEX_PAGE, "chatgpt.com", note = "install.note.codexInstaller").copy(powershell = false, addsPath = true),
    // The number is from its package, not from its page.
    MakerCommand(MakerWay.NPM, "npm install -g @openai/codex", CODEX_PAGE, node = 16, system = MakerSystem.BOTH),
    MakerCommand(MakerWay.HOMEBREW, "brew install --cask codex", CODEX_PAGE, cask = true),
  ),
  "antigravity" to listOf(
    MakerCommand(MakerWay.INSTALLER, "curl -fsSL https://antigravity.google/cli/install.sh | bash", ANTIGRAVITY_PAGE, pipedTo = "bash", from = "antigravity.google", editsShell = true),
    windowsScript("irm https://antigravity.google/cli/install.ps1 | iex", ANTIGRAVITY_PAGE, "antigravity.google"),
  ),
  "gemini" to listOf(
    MakerCommand(MakerWay.NPM, "npm install -g @google/gemini-cli", GEMINI_PAGE, node = 20, note = GEMINI_NOTE),
    MakerCommand(MakerWay.HOMEBREW, "brew install gemini-cli", GEMINI_PAGE, note = GEMINI_NOTE),
  ),
  "opencode" to listOf(
    MakerCommand(MakerWay.INSTALLER, "curl -fsSL https://opencode.ai/v2/install | bash", OPENCODE_PAGE, pipedTo = "bash", from = "opencode.ai", editsShell = true),
    MakerCommand(MakerWay.HOMEBREW, "brew install anomalyco/tap/opencode-v2", OPENCODE_PAGE),
    MakerCommand(MakerWay.NPM, "npm install -g @opencode/cli", OPENCODE_PAGE),
  ),
  "copilot" to listOf(
    MakerCommand(MakerWay.NPM, "npm install -g @github/copilot", COPILOT_PAGE, node = 22),
    MakerCommand(MakerWay.HOMEBREW, "brew install --cask copilot-cli", COPILOT_PAGE, cask = true),
    MakerCommand(MakerWay.INSTALLER, "curl -fsSL https://gh.io/copilot-install | bash", COPILOT_PAGE, pipedTo = "bash", from = "gh.io", editsShell = true),
  ),
)

/** What this computer has for the makers' commands. [system] is `mac`, `linux`, `windows`, or anything else; [node] the major version of Node.js, null when it is not there or says none. */
data class ToolsHere(
  val system: String, val curl: Boolean, val shells: Set<String>, val brew: Boolean, val npm: Boolean, val node: Int?, val powershell: Boolean = false, val winget: Boolean = false,
)

/** Why a way is left out. */
sealed interface NotOffered {
  data class Missing(val tool: String) : NotOffered

  /** [has] null: the version of Node.js could not be read. */
  data class NodeTooOld(val has: Int?, val needs: Int) : NotOffered

  data object OtherSystem : NotOffered
}

/** The ways to install an agent on this computer, and those that are [left] out. A command that is made for the other systems is in neither. */
data class Ways(val offered: List<MakerCommand>, val left: List<Pair<MakerCommand, NotOffered>>)

fun waysFor(agentId: String, tools: ToolsHere, commands: Map<String, List<MakerCommand>> = MAKER_COMMANDS): Ways {
  val left = ArrayList<Pair<MakerCommand, NotOffered>>()
  val other = if (tools.system == WINDOWS) MakerSystem.UNIX else MakerSystem.WINDOWS
  val offered = commands[agentId].orEmpty().filter { it.system != other }.filter { command ->
    val why = notOffered(command, tools) ?: return@filter true
    left += command to why
    false
  }
  return Ways(offered, left)
}

/** Why this computer cannot run [command]; null: it can. */
private fun notOffered(command: MakerCommand, tools: ToolsHere): NotOffered? {
  if (tools.system !in setOf(MAC, LINUX, WINDOWS)) return NotOffered.OtherSystem
  return when (command.way) {
    MakerWay.INSTALLER -> if (command.system == MakerSystem.WINDOWS) NotOffered.Missing("PowerShell").takeIf { !tools.powershell } else when {
      !tools.curl -> NotOffered.Missing("curl")
      command.pipedTo != null && command.pipedTo !in tools.shells -> NotOffered.Missing(command.pipedTo)
      else -> null
    }
    MakerWay.WINGET -> NotOffered.Missing("winget").takeIf { !tools.winget }
    MakerWay.HOMEBREW -> when {
      command.cask && tools.system != MAC -> NotOffered.OtherSystem
      !tools.brew -> NotOffered.Missing("brew")
      else -> null
    }
    MakerWay.NPM -> when {
      !tools.npm -> NotOffered.Missing("npm")
      // npm runs on Node.js: one that says no version does not count, whatever the maker asks for.
      tools.node == null || (command.node != null && tools.node < command.node) -> NotOffered.NodeTooOld(tools.node, command.node ?: 0)
      else -> null
    }
  }
}

/** What a place that offers to install an agent shows: the welcome page, Settings, a thread and the window. */
sealed interface InstallOffer {
  data class Can(val ways: Ways) : InstallOffer
  data class ToolsMissing(val left: List<Pair<MakerCommand, NotOffered>>) : InstallOffer

  /** `How to install` alone. */
  data object PageOnly : InstallOffer
  data object Nothing : InstallOffer
}

fun installOffer(agentId: String, tools: ToolsHere, commands: Map<String, List<MakerCommand>> = MAKER_COMMANDS): InstallOffer {
  val ways = waysFor(agentId, tools, commands)
  return when {
    ways.offered.isNotEmpty() -> InstallOffer.Can(ways)
    // Another system is nothing that the user can add.
    ways.left.any { it.second != NotOffered.OtherSystem } -> InstallOffer.ToolsMissing(ways.left)
    installPage(agentId) != null -> InstallOffer.PageOnly
    else -> InstallOffer.Nothing
  }
}

/** Whether j3 can help to install [agentId] on this [system]: it knows a command that can run there once its tools are there. */
fun canInstallHere(agentId: String, system: String = systemHere()): Boolean {
  val whole = ToolsHere(system, curl = true, shells = setOf("bash", "sh"), brew = true, npm = true, node = Int.MAX_VALUE, powershell = true, winget = true)
  return waysFor(agentId, whole).offered.isNotEmpty()
}

private const val MAC = "mac"
private const val LINUX = "linux"
private const val WINDOWS = "windows"

private fun systemHere(): String = System.getProperty("os.name").orEmpty().let {
  when {
    it.startsWith("Mac", ignoreCase = true) -> MAC
    it.startsWith("Linux", ignoreCase = true) -> LINUX
    it.startsWith("Windows", ignoreCase = true) -> WINDOWS
    else -> it.lowercase()
  }
}

/** What stands on the PATH of [env] now. `node --version` is asked, for 5 s at most; nothing else is started. */
suspend fun toolsHere(env: Map<String, String>): ToolsHere = withContext(Dispatchers.IO) {
  val path = pathOf(env)
  fun has(name: String) = resolveCommand(name, path) != null
  val node = resolveCommand("node", path)?.let { AgentProbe().versionOf(it, env) }?.substringBefore('.')?.toIntOrNull()
  ToolsHere(systemHere(), curl = has("curl"), shells = setOf("bash", "sh").filterTo(HashSet(), ::has), brew = has("brew"), npm = has("npm"), node = node,
            powershell = ON_WINDOWS && java.nio.file.Files.exists(java.nio.file.Path.of(windowsPowerShell(env))), winget = ON_WINDOWS && hasWinGet(env))
}
