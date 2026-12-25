package j3.agents

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * The public place that names the newest version of an agent, for the way it was installed (spec 2026-12-11, the
 * table of "What the trial showed", and spec 2026-12-23, "The places"). An address is made only of the constants below and an enum: nothing of a file or
 * of an agent's output goes into it.
 */

/** How an answer names its version. */
enum class AnswerKind {
  /** The first line of plain text. */
  PLAIN,

  /** The string field `version` of JSON. */
  JSON_VERSION,

  /** `versions.stable` of JSON: a formula of Homebrew. */
  JSON_FORMULA,

  /** `tag_name` of JSON, as `rust-v0.180.0`: Codex. */
  JSON_TAG,
}

/** A kind of computer, by the words of the makers' addresses: [system] `darwin` or `linux`, [processor] `arm64` or `amd64`. */
data class Machine(val system: String, val processor: String)

/** The computer that Java's `os.name` [system] and `os.arch` [processor] name; null for any other. */
fun machineOf(system: String, processor: String): Machine? {
  val known = when {
    system.startsWith("Mac", ignoreCase = true) -> "darwin"
    system.startsWith("Linux", ignoreCase = true) -> "linux"
    else -> return null
  }
  return when (processor.lowercase()) {
    "aarch64", "arm64" -> Machine(known, "arm64")
    "x86_64", "amd64" -> Machine(known, "amd64")
    else -> null
  }
}

/** This computer. */
val THIS_MACHINE: Machine? = machineOf(System.getProperty("os.name").orEmpty(), System.getProperty("os.arch").orEmpty())

/** The [address] that names the newest version, its [host], how it answers ([kind]) and its [channel] (null: none). */
data class Place(val address: String, val host: String, val kind: AnswerKind, val channel: Channel?) {
  /** The place as j3 says it: its host. Antigravity's is a name that says nothing, so it is told in words; the address is whole wherever it opens. */
  val said: String get() = if (host == ANTIGRAVITY_HOST) versionWord("look.antigravity") else host
}

private const val CLAUDE_HOST = "downloads.claude.ai"
private const val NPM_HOST = "registry.npmjs.org"
private const val BREW_HOST = "formulae.brew.sh"

// The three that follow are the addresses that the makers' own installers read. The makers' pages do not name them.
private const val CODEX_HOST = "releases.openai.com"
private const val OPENCODE_HOST = "opencode.ai"
private const val ANTIGRAVITY_HOST = "antigravity-cli-auto-updater-974169037036.us-central1.run.app"

/** The hosts j3 can ask, in order, for the line under the switch. It names Antigravity's in words: [antigravityAddress]. */
val NEWEST_HOSTS: List<String> = listOf(CLAUDE_HOST, CODEX_HOST, OPENCODE_HOST, NPM_HOST, BREW_HOST)

/** The address of Antigravity's update server for [machine]. Its answer names a download too: j3 reads the version only. */
fun antigravityAddress(machine: Machine): String = "https://$ANTIGRAVITY_HOST/manifests/${machine.system}_${machine.processor}.json"

/**
 * Where the newest version of [install] stands; null when no public place is known. [channel] counts only for
 * Claude's own installer; there a null channel (not known) gives no place. [installed] is the version of the program: OpenCode 1
 * and 2 from the installer lie in one folder, and only 2 has a place. Antigravity's place is one for each [machine].
 */
fun placeOf(agentId: String, install: Install?, channel: Channel?, installed: String?, machine: Machine?): Place? {
  install ?: return null
  return when (install.way) {
    InstallWay.CLAUDE_INSTALLER -> {
      if (agentId != "claude" || channel == null) null
      else Place("https://$CLAUDE_HOST/claude-code-releases/${channel.word}", CLAUDE_HOST, AnswerKind.PLAIN, channel)
    }
    InstallWay.NPM -> NPM_PACKAGES[agentId]?.firstOrNull { it == install.name }?.let { pkg ->
      Place("https://$NPM_HOST/$pkg/latest", NPM_HOST, AnswerKind.JSON_VERSION, null)
    }
    InstallWay.HOMEBREW -> (if (install.formula) BREW_FORMULAS else BREW_CASKS)[agentId]?.firstOrNull { it == install.name }?.let { name ->
      if (install.formula) Place("https://$BREW_HOST/api/formula/$name.json", BREW_HOST, AnswerKind.JSON_FORMULA, null)
      else Place("https://$BREW_HOST/api/cask/$name.json", BREW_HOST, AnswerKind.JSON_VERSION, null)
    }
    // Its list is no page that j3 could ask.
    InstallWay.WINGET -> null
    InstallWay.VENDOR -> when (agentId) {
      "codex" -> Place("https://$CODEX_HOST/codex/channels/latest", CODEX_HOST, AnswerKind.JSON_TAG, null)
      "opencode" -> if ((majorOf(installed) ?: 0) < 2) null else Place("https://$OPENCODE_HOST/update/api/latest/cli/npm", OPENCODE_HOST, AnswerKind.JSON_VERSION, null)
      "antigravity" -> machine?.let { Place(antigravityAddress(it), ANTIGRAVITY_HOST, AnswerKind.JSON_VERSION, null) }
      else -> null
    }
  }
}

private fun majorOf(version: String?): Int? = versionWord(version)?.substringBefore('.')?.substringBefore('-')?.toIntOrNull()

private const val ANSWER_VERSION_MAX = 40

/** Codex names its releases so. Any other tag, also one of a trial version, is not read. */
private val CODEX_TAG = Regex("rust-v(\\d+(?:\\.\\d+){1,3})")

private fun versionWord(word: String?): String? =
  word?.trim()?.removePrefix("v")?.takeIf { it.isNotEmpty() && it.length <= ANSWER_VERSION_MAX && VERSION.matches(it) }

/**
 * The version an answer of [kind] names; null for a strange answer. Plain text: its first line, trimmed. JSON: its
 * string field, of `version` the part before a `,` (Homebrew writes `2.1.332,abc`).
 */
fun versionOfAnswer(body: String, kind: AnswerKind): String? = when (kind) {
  AnswerKind.PLAIN -> versionWord(body.lineSequence().firstOrNull())
  AnswerKind.JSON_VERSION -> versionWord(field(jsonOf(body), "version")?.substringBefore(','))
  AnswerKind.JSON_FORMULA -> versionWord(field(jsonOf(body)?.get("versions") as? JsonObject, "stable"))
  AnswerKind.JSON_TAG -> versionWord(field(jsonOf(body), "tag_name")?.let { CODEX_TAG.matchEntire(it) }?.groupValues?.get(1))
}

private fun jsonOf(body: String): JsonObject? = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject

private fun field(of: JsonObject?, name: String): String? = (of?.get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
