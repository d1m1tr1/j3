package j3.agents

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * The public place that names the newest version of an agent, for the way it was installed (spec 2026-12-11, the
 * table of "What the trial showed"). An address is made only of the constants below and an enum: nothing of a file or
 * of an agent's output goes into it.
 */

/** How an answer names its version: the first line of plain text, or the string field `version` of JSON. */
enum class AnswerKind { PLAIN, JSON_VERSION }

/** The [address] that names the newest version, its [host], how it answers ([kind]) and its [channel] (null: none). */
data class Place(val address: String, val host: String, val kind: AnswerKind, val channel: Channel?)

private const val CLAUDE_HOST = "downloads.claude.ai"
private const val NPM_HOST = "registry.npmjs.org"
private const val BREW_HOST = "formulae.brew.sh"

/** All hosts j3 can ask, in order, for the line under the switch. */
val NEWEST_HOSTS: List<String> = listOf(CLAUDE_HOST, NPM_HOST, BREW_HOST)

private val NPM_PACKAGES: Map<String, String> = mapOf("claude" to "@anthropic-ai/claude-code", "codex" to "@openai/codex")
private val BREW_CASKS: Map<String, List<String>> = mapOf("claude" to listOf("claude-code", "claude-code@latest"), "codex" to listOf("codex"))

/**
 * Where the newest version of [install] stands; null when no public place is known. [channel] counts only for
 * Claude's own installer; there a null channel (not known) gives no place.
 */
fun placeOf(agentId: String, install: Install?, channel: Channel?): Place? {
  install ?: return null
  return when (install.way) {
    InstallWay.CLAUDE_INSTALLER -> {
      if (agentId != "claude" || channel == null) null
      else Place("https://$CLAUDE_HOST/claude-code-releases/${channel.word}", CLAUDE_HOST, AnswerKind.PLAIN, channel)
    }
    InstallWay.NPM -> NPM_PACKAGES[agentId]?.takeIf { it == install.name }?.let { pkg ->
      Place("https://$NPM_HOST/$pkg/latest", NPM_HOST, AnswerKind.JSON_VERSION, null)
    }
    InstallWay.HOMEBREW -> BREW_CASKS[agentId]?.firstOrNull { it == install.name }?.let { cask ->
      Place("https://$BREW_HOST/api/cask/$cask.json", BREW_HOST, AnswerKind.JSON_VERSION, null)
    }
  }
}

private const val ANSWER_VERSION_MAX = 40

private fun versionWord(word: String?): String? =
  word?.trim()?.removePrefix("v")?.takeIf { it.isNotEmpty() && it.length <= ANSWER_VERSION_MAX && VERSION.matches(it) }

/**
 * The version an answer of [kind] names; null for a strange answer. Plain text: its first line, trimmed. JSON: the
 * string field `version`, the part before a `,` (Homebrew writes `2.1.332,abc`).
 */
fun versionOfAnswer(body: String, kind: AnswerKind): String? = when (kind) {
  AnswerKind.PLAIN -> versionWord(body.lineSequence().firstOrNull())
  AnswerKind.JSON_VERSION -> {
    val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject
    val field = (root?.get("version") as? JsonPrimitive)?.takeIf { it.isString }?.content
    versionWord(field?.substringBefore(','))
  }
}
