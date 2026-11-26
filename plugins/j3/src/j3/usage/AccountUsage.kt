package j3.usage

import j3.threads.J3Thread
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlin.math.roundToInt

/** What is known about one agent's account limits, and when it was learned ([asOf], seconds since 1970). */
data class AgentLimits(val agent: String, val limits: List<UsageLimit>, val asOf: Long)

/**
 * Reads Codex's answer to `account/rateLimits/read`: a primary and a secondary window, each with the share used, its
 * length in minutes and when it resets. Windows are named by their length, in the same words Claude uses, so both
 * agents draw the same. Anything that is not such an answer gives nothing.
 */
fun codexLimits(json: String): List<UsageLimit> {
  val root = runCatching { Json.parseToJsonElement(json) }.getOrNull() as? JsonObject ?: return emptyList()
  val limits = ((root["result"] as? JsonObject)?.get("rateLimits") as? JsonObject) ?: return emptyList()
  val reached = (limits["rateLimitReachedType"] as? JsonPrimitive)?.takeIf { it.isString }?.content
  return listOf("primary", "secondary").mapNotNull { name ->
    val window = limits[name] as? JsonObject ?: return@mapNotNull null
    fun number(key: String) = (window[key] as? JsonPrimitive)?.takeIf { !it.isString }
    val used = number("usedPercent")?.doubleOrNull?.takeIf { it.isFinite() && it >= 0 }?.coerceAtMost(100.0)
    val resets = number("resetsAt")?.longOrNull?.takeIf { it > 0 }
    if (used == null && resets == null) return@mapNotNull null
    val kind = when (val minutes = number("windowDurationMins")?.longOrNull) {
      300L -> "five_hour"
      10_080L -> "seven_day"
      null -> null
      else -> "minutes_$minutes"
    }
    UsageLimit(kind, if (reached == name) "rejected" else null, used, resets)
  }
}

/** The newest limits any thread of this agent has reported; null when none has. */
fun reportedLimits(threads: List<J3Thread>, agentId: String, name: String): AgentLimits? =
  // By when the limits were reported, not by when the thread was last touched: renaming a thread is not news about limits.
  // A report saved before reports were dated has no time to show; the thread's next turn replaces it.
  threads.mapNotNull { it.takeIf { t -> t.agentId == agentId }?.usage?.takeIf { u -> u.limits.isNotEmpty() && u.limitsAt != null } }
    .maxByOrNull { it.limitsAt ?: 0 }?.let { AgentLimits(name, it.limits, it.limitsAt ?: 0) }

/** Whether [line] is the answer to request [id]: a JSON-RPC response whose own id is exactly that, not text that merely contains it. */
fun isAnswerTo(line: String, id: Int): Boolean {
  val root = runCatching { Json.parseToJsonElement(line) }.getOrNull() as? JsonObject ?: return false
  if ("method" in root || ("result" !in root && "error" !in root)) return false
  return (root["id"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull == id.toLong()
}

/**
 * What to show after a refresh that got no answer (not signed in any more, Codex gone, no reply in time): the last
 * numbers for a while, since one missed answer is not news, and then nothing rather than numbers nobody can vouch for.
 */
fun afterFailedRead(known: AgentLimits?, now: Long, keepSeconds: Long = 20 * 60): AgentLimits? =
  known?.takeIf { now - it.asOf <= keepSeconds }

/**
 * What to show after asking Codex: the answer, dated now; or, when there was none (Codex removed from the PATH counts:
 * it is a read that gave nothing), what [afterFailedRead] keeps.
 */
fun afterCodexRead(known: AgentLimits?, limits: List<UsageLimit>?, now: Long): AgentLimits? =
  if (limits != null) AgentLimits("Codex", limits, now) else afterFailedRead(known, now)

/** A window in two or three characters, for the bottom bar. */
private fun shortName(kind: String?): String = when {
  kind == "five_hour" -> "5h"
  kind == "seven_day" -> "week"
  kind == "seven_day_opus" -> "week Opus"
  kind == "seven_day_sonnet" -> "week Sonnet"
  kind == "seven_day_overage_included" -> "week+"
  kind != null && kind.startsWith("minutes_") -> kind.removePrefix("minutes_").toLongOrNull()?.let { m ->
    when {
      m % 1440 == 0L -> "${m / 1440}d"
      m % 60 == 0L -> "${m / 60}h"
      else -> "${m}m"
    }
  } ?: "limit"
  else -> "limit"
}

private fun live(limits: List<UsageLimit>, now: Long) = limits.filter { it.resetsAt == null || it.resetsAt > now }

/**
 * One line for the bottom bar: `Claude 5h 42% · week 18%     Codex week 10%`. A window that has reset since it was
 * reported is left out, and so is an agent nothing is known about: the bar never shows a number nobody measured.
 */
fun usageBarText(usage: List<AgentLimits>, now: Long): String = usage.mapNotNull { agent ->
  val parts = live(agent.limits, now).mapNotNull { limit ->
    when {
      limit.status == "rejected" -> shortName(limit.kind) + " reached" + (limit.resetsAt?.let { ", resets in ${duration(it - now)}" } ?: "")
      limit.usedPercent != null -> "${shortName(limit.kind)} ${limit.usedPercent.roundToInt()}%"
      else -> null
    }
  }
  if (parts.isEmpty()) null else "${agent.agent} ${parts.joinToString(" · ")}"
}.joinToString("     ")

/** The same, spelled out: for each agent how old the numbers are, then a line per window with its reset. */
fun usageTooltip(usage: List<AgentLimits>, now: Long): String = usage.mapNotNull { agent ->
  val lines = live(agent.limits, now).mapNotNull { limitLine(it, now) }
  if (lines.isEmpty()) return@mapNotNull null
  val age = now - agent.asOf
  (listOf("${agent.agent} · as of " + if (age < 60) "now" else "${duration(age)} ago") + lines).joinToString("\n")
}.joinToString("\n\n")
