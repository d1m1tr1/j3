package j3.agents

import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/*
 * How the program of an agent was installed, told from its real path (spec 2026-12-11, "The look online"). Only
 * Claude Code and Codex have a known place, and a path that fits no place is not known: no answer is better than a
 * wrong one.
 */

enum class InstallWay { CLAUDE_INSTALLER, HOMEBREW, NPM }

/** How the program of an agent was installed: the way, and for Homebrew the cask, for npm the package. */
data class Install(val way: InstallWay, val name: String? = null)

private val CASKS: Map<String, List<String>> = mapOf("claude" to listOf("claude-code", "claude-code@latest"), "codex" to listOf("codex"))
private val PACKAGES: Map<String, String> = mapOf("claude" to "@anthropic-ai/claude-code", "codex" to "@openai/codex")
private val BREW_PREFIXES: List<String> = listOf("/opt/homebrew", "/usr/local")

/** Folders of package managers whose global packages can come from another registry or another tool: not known. */
private val OTHER_MANAGERS: Set<String> = setOf(".pnpm", "pnpm", ".bun", "bun", ".volta", "volta")

/**
 * The install of [agentId]'s program at [realPath], its real path; null when the path fits none of the known places.
 * On [windows] a `\` counts as a `/`, and letters are compared in one case.
 */
fun installOf(agentId: String, realPath: String, home: String, brewPrefix: String? = null, windows: Boolean = ON_WINDOWS): Install? {
  if (agentId != "claude" && agentId != "codex") return null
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
  if (!windows) {
    val prefixes = (listOfNotNull(brewPrefix?.trimEnd('/')?.takeIf { it.startsWith("/") && it.length > 1 }) + BREW_PREFIXES).distinct()
    for (prefix in prefixes) for (cask in CASKS[agentId].orEmpty()) {
      val top = "$prefix/Caskroom/$cask/"
      if (path.startsWith(top) && path.length > top.length) return Install(InstallWay.HOMEBREW, cask)
    }
  }
  val pkg = PACKAGES[agentId] ?: return null
  // A Homebrew formula keeps an npm package under Cellar: its version comes from the formula, not from npm.
  if (parts.any { it.lowercase() in OTHER_MANAGERS || it == "Cellar" }) return null
  val inside = if (windows) "/npm/node_modules/$pkg/" else "/lib/node_modules/$pkg/"
  val at = path.indexOf(if (windows) inside.lowercase() else inside)
  if (at >= 0 && path.length > at + inside.length) return Install(InstallWay.NPM, pkg)
  return null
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
  InstallWay.CLAUDE_INSTALLER -> "Installed by its own installer"
  InstallWay.NPM -> "Installed with npm"
  InstallWay.HOMEBREW -> "Installed with Homebrew"
}
