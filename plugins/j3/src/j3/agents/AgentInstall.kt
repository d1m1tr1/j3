package j3.agents

import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/*
 * How the program of an agent was installed, told from its real path (specs 2026-12-11, "The look online", and 2026-12-23,
 * "The places"). A path that fits no place is not known: no answer is better than a wrong one.
 */

enum class InstallWay {
  CLAUDE_INSTALLER, HOMEBREW, NPM,

  /** WinGet of Windows. Such a program does not update itself, and its own `update` says that it is the newest. */
  WINGET,

  /** The maker's own installer of another agent than Claude Code. */
  VENDOR,
}

/** How the program of an agent was installed: the way, and for Homebrew the cask or the [formula], for npm the package. */
data class Install(val way: InstallWay, val name: String? = null, val formula: Boolean = false)

/** What the public lists of Homebrew and npm name each agent. OpenCode 1 and 2 are two packages. */
internal val BREW_CASKS: Map<String, List<String>> = mapOf(
  "claude" to listOf("claude-code", "claude-code@latest"), "codex" to listOf("codex"), "copilot" to listOf("copilot-cli"), "antigravity" to listOf("antigravity-cli"),
)
internal val BREW_FORMULAS: Map<String, List<String>> = mapOf("gemini" to listOf("gemini-cli"), "opencode" to listOf("opencode"))
internal val NPM_PACKAGES: Map<String, List<String>> = mapOf(
  "claude" to listOf("@anthropic-ai/claude-code"), "codex" to listOf("@openai/codex"), "gemini" to listOf("@google/gemini-cli"),
  "opencode" to listOf("@opencode/cli", "opencode-ai"), "copilot" to listOf("@github/copilot"),
)
private val BREW_PREFIXES: List<String> = listOf("/opt/homebrew", "/usr/local")

/** Folders of package managers whose global packages can come from another registry or another tool: not known. */
private val OTHER_MANAGERS: Set<String> = setOf(".pnpm", "pnpm", ".bun", "bun", ".volta", "volta")

/**
 * The install of [agentId]'s program at [realPath], its real path; null when the path fits none of the known places.
 * On [windows] a `\` counts as a `/`, and letters are compared in one case. [codexHome]: `CODEX_HOME` of the agent's
 * environment; null or empty: Codex keeps its files in `~/.codex`.
 */
fun installOf(agentId: String, realPath: String, home: String, brewPrefix: String?, windows: Boolean, codexHome: String?): Install? {
  val path = slashed(realPath, windows)
  val whole = if (windows) isWholeWindowsPath(realPath) else path.startsWith("/")
  if (!whole) return null
  val parts = path.split('/')
  // A real path has no `.` or `..`; one that has is not trusted to be where it seems.
  if (parts.any { it == "." || it == ".." }) return null
  val folder = slashed(home, windows).trimEnd('/')
  if (agentId == "claude" && folder.isNotEmpty() && path.startsWith("$folder/.local/share/claude/versions/") && !path.endsWith("/")) {
    return Install(InstallWay.CLAUDE_INSTALLER)
  }
  if (windows && agentId == "claude" && WINGET_CLAUDE_PATH in path && !path.endsWith("/")) return Install(InstallWay.WINGET)
  if (!windows) {
    if (folder.isNotEmpty() && ofVendor(agentId, path, folder, codexHome)) return Install(InstallWay.VENDOR)
    val prefixes = (listOfNotNull(brewPrefix?.trimEnd('/')?.takeIf { it.startsWith("/") && it.length > 1 }) + BREW_PREFIXES).distinct()
    for (prefix in prefixes) {
      fun inside(top: String) = path.startsWith(top) && path.length > top.length
      BREW_CASKS[agentId]?.firstOrNull { inside("$prefix/Caskroom/$it/") }?.let { return Install(InstallWay.HOMEBREW, it) }
      BREW_FORMULAS[agentId]?.firstOrNull { inside("$prefix/Cellar/$it/") }?.let { return Install(InstallWay.HOMEBREW, it, formula = true) }
    }
  }
  // A Homebrew formula keeps an npm package under Cellar: its version comes from the formula, not from npm.
  if (parts.any { it.lowercase() in OTHER_MANAGERS || it == "Cellar" }) return null
  return NPM_PACKAGES[agentId]?.firstOrNull { pkg ->
    val inside = if (windows) "/npm/node_modules/$pkg/" else "/lib/node_modules/$pkg/"
    val at = path.indexOf(if (windows) inside.lowercase() else inside)
    at >= 0 && path.length > at + inside.length
  }?.let { Install(InstallWay.NPM, it) }
}

/** In the real path of a Claude Code that WinGet installed, as [slashed] writes it. */
private const val WINGET_CLAUDE_PATH = "/microsoft/winget/packages/anthropic.claudecode_"

/** Whether [path] is where the maker's own installer of [agentId] puts the program, under the user's folder [home]. */
private fun ofVendor(agentId: String, path: String, home: String, codexHome: String?): Boolean = when (agentId) {
  "antigravity" -> path == "$home/.local/bin/agy"
  "opencode" -> path == "$home/.opencode/bin/opencode"
  "codex" -> {
    val top = "${codexHome?.trimEnd('/')?.takeIf { it.startsWith("/") } ?: "$home/.codex"}/packages/standalone/releases/"
    // A folder for each release, with the program somewhere in it.
    path.startsWith(top) && path.removePrefix(top).split('/').let { rest -> rest.size > 1 && rest.none { it.isEmpty() } }
  }
  else -> false
}

/**
 * The folders that tell how the program of [agentId] was installed, as the agent's environment had them, and this computer.
 * With them the place can be told again for a program that was looked for since, without a look at a file.
 */
data class InstallPlaces(val agentId: String, val home: String, val brewPrefix: String?, val codexHome: String?, val windows: Boolean, val machine: Machine?) {
  fun install(realPath: String): Install? = installOf(agentId, realPath, home, brewPrefix, windows, codexHome)

  /** Where the newest version of the program at [realPath] with the version [installed] stands. */
  fun place(realPath: String, installed: String?, channel: Channel?): Place? = placeOf(agentId, install(realPath), channel, installed, machine)
}

/** [path] with `\` written `/` and in lower case on [windows]; as it is elsewhere. */
private fun slashed(path: String, windows: Boolean): String = if (windows) path.replace('\\', '/').lowercase() else path

/** The real path of [path], with each link followed; null when it cannot be resolved or is no regular file. Not on the UI thread. */
internal fun realProgram(path: String): String? {
  if (path.isBlank()) return null
  return try {
    val real = Path.of(path).toRealPath()
    real.toString().takeIf { Files.isRegularFile(real) }
  }
  catch (_: InvalidPathException) {
    null
  }
  catch (_: java.io.IOException) {
    null
  }
  catch (_: SecurityException) {
    null
  }
}

/** Words of the source line: `Installed by its own installer`, `Installed with npm`, `Installed with Homebrew`. */
fun installWords(install: Install): String = when (install.way) {
  InstallWay.CLAUDE_INSTALLER, InstallWay.VENDOR -> "Installed by its own installer"
  InstallWay.NPM -> "Installed with npm"
  InstallWay.HOMEBREW -> "Installed with Homebrew"
  InstallWay.WINGET -> "Installed with WinGet"
}
