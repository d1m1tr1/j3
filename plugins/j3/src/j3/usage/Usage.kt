package j3.usage

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.util.Locale
import kotlin.math.roundToInt

/**
 * What an agent last said about how much of its context a thread's session has used, what the session has cost, and
 * the account limit it is closest to. All of it is the agent's own report; j3 measures nothing itself.
 */
@Serializable
data class ThreadUsage(
  val used: Long,
  val size: Long,
  val cost: Double? = null,
  val currency: String? = null,
  val limit: UsageLimit? = null,
)

/** One account limit as an agent reports it. [resetsAt] is in seconds since 1970. */
@Serializable
data class UsageLimit(val kind: String?, val status: String?, val usedPercent: Double?, val resetsAt: Long?)

/** The lines the Thread panel shows for [usage]. [nowSeconds] is the current time, for "resets in". */
fun usageLines(usage: ThreadUsage?, nowSeconds: Long): List<String> {
  if (usage == null) return emptyList()
  val lines = mutableListOf<String>()
  if (usage.size > 0) {
    val percent = (usage.used * 100.0 / usage.size).roundToInt()
    lines += "Context: $percent% used (${tokens(usage.used)} of ${tokens(usage.size)})"
  }
  if (usage.cost != null) {
    val amount = String.format(Locale.US, "%.2f", usage.cost)
    lines += "Cost of this session: " + if (usage.currency == null || usage.currency == "USD") "$$amount" else "$amount ${usage.currency}"
  }
  usage.limit?.let { limitLine(it, nowSeconds) }?.let { lines += it }
  return lines
}

private fun limitLine(limit: UsageLimit, now: Long): String? {
  val label = when {
    limit.kind == "five_hour" -> "5-hour limit"
    limit.kind?.startsWith("seven_day") == true -> "Weekly limit"
    else -> "Limit"
  }
  val reset = limit.resetsAt?.takeIf { it > now }?.let { "resets in ${duration(it - now)}" }
  if (limit.status == "rejected") return listOfNotNull("$label reached", reset).joinToString(" · ")
  val used = limit.usedPercent?.let { "${it.roundToInt()}% used" }
  if (used == null && reset == null) return null
  return "$label: " + listOfNotNull(used, reset).joinToString(" · ")
}

private fun duration(seconds: Long): String {
  val minutes = (seconds + 59) / 60
  val hours = minutes / 60
  return when {
    hours >= 24 -> "${hours / 24}d ${hours % 24}h"
    hours >= 1 -> "${hours}h ${minutes % 60}m"
    else -> "${minutes}m"
  }
}

private fun tokens(count: Long): String = when {
  count < 1_000 -> count.toString()
  count < 1_000_000 -> "${(count / 1000.0).roundToInt()}k"
  else -> String.format(Locale.US, "%.1f", count / 1_000_000.0).removeSuffix(".0") + "M"
}

/**
 * Claude's adapter attaches the account limit it was last told about to a usage update, under `_claude/rateLimit`.
 * The shape is the agent's own and not part of the protocol, so every field is optional here and anything
 * unexpected gives null instead of an error.
 */
fun limitFromMeta(meta: String?): UsageLimit? {
  if (meta == null) return null
  val root = runCatching { Json.parseToJsonElement(meta) }.getOrNull() as? JsonObject ?: return null
  val info = root["_claude/rateLimit"] as? JsonObject ?: return null
  fun text(name: String) = (info[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
  val utilization = (info["utilization"] as? JsonPrimitive)?.doubleOrNull
  val resets = (info["resetsAt"] as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() }
  return UsageLimit(
    kind = text("rateLimitType"),
    status = text("status"),
    // Reported either as a share of 1 or as a percentage.
    usedPercent = utilization?.let { if (it <= 1.0) it * 100 else it },
    // Seconds, or milliseconds when the number is too large to be seconds.
    resetsAt = resets?.let { if (it > 100_000_000_000L) it / 1000 else it },
  )
}
