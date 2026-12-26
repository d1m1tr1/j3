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
  val limits: List<UsageLimit> = emptyList(),
  /** When the agent last reported limits, in seconds since 1970: what "as of" means for them. */
  val limitsAt: Long? = null,
  /** What the sessions before this one cost, of the same agent in the same thread, by currency. */
  val earlier: Map<String, Double> = emptyMap(),
  /** Tokens spent in the latest turn, summed across prompts of a steered turn when reported. */
  val turnTokens: Long? = null,
) {
  /** What the sessions cost together, by currency. Costs in two currencies are not added. */
  val costs: Map<String, Double> get() = if (cost == null) earlier else added(earlier, mapOf((currency ?: "USD") to cost))

  /** What stays of this when the session is over: the limits of the account, with their time, and what was spent. Null for nothing. */
  fun afterSession(): ThreadUsage? = if (limits.isEmpty() && costs.isEmpty()) null else ThreadUsage(0, 0, limits = limits, limitsAt = limitsAt, earlier = costs)
}

/** Two sums of costs as one, by currency. */
internal fun added(one: Map<String, Double>, other: Map<String, Double>): Map<String, Double> =
  (one.keys + other.keys).associateWith { (one[it] ?: 0.0) + (other[it] ?: 0.0) }

/** One account limit as an agent reports it. [resetsAt] is in seconds since 1970. */
@Serializable
data class UsageLimit(val kind: String?, val status: String?, val usedPercent: Double?, val resetsAt: Long?)

/** How full something is: normal under 80%, high from 80%, full from 95%. */
enum class MeterLevel { NORMAL, HIGH, FULL }

fun meterLevel(percent: Int): MeterLevel = when {
  percent >= 95 -> MeterLevel.FULL
  percent >= 80 -> MeterLevel.HIGH
  else -> MeterLevel.NORMAL
}

/**
 * The lines the Thread panel shows for [usage]. [nowSeconds] is the current time, for "resets in". Without [context]
 * the line about the context is left out: for where that is drawn as a meter.
 */
fun usageLines(usage: ThreadUsage?, nowSeconds: Long, context: Boolean = true): List<String> {
  if (usage == null) return emptyList()
  val lines = mutableListOf<String>()
  if (context && usage.size > 0) {
    val percent = (usage.used * 100.0 / usage.size).roundToInt()
    lines += "Context: $percent% used (${tokens(usage.used)} of ${tokens(usage.size)})"
  }
  costText(usage)?.let { lines += "Cost of this session: $it" }
  for (limit in usage.limits) limitLine(limit, nowSeconds)?.let { lines += it }
  return lines
}

/** A window by its name: `5-hour limit`, `Weekly limit`; `Limit` for one j3 has no name for. */
internal fun limitLabel(kind: String?): String = when (kind) {
  "five_hour" -> "5-hour limit"
  "seven_day" -> "Weekly limit"
  "seven_day_opus" -> "Weekly Opus limit"
  "seven_day_sonnet" -> "Weekly Sonnet limit"
  "seven_day_overage_included" -> "Weekly limit with extra usage"
  "agy_3p_five_hour" -> "Claude/GPT 5h"
  "agy_3p_seven_day" -> "Claude/GPT wk"
  else -> "Limit"
}

internal fun limitLine(limit: UsageLimit, now: Long): String? {
  val label = limitLabel(limit.kind)
  // Once the window has reset, what was reported about it is about the past: nothing is shown until the agent says more.
  if (limit.resetsAt != null && limit.resetsAt <= now) return null
  val reset = limit.resetsAt?.let { "resets in ${duration(it - now)}" }
  if (limit.status == "rejected") return listOfNotNull("$label reached", reset).joinToString(" · ")
  val used = limit.usedPercent?.let { "${it.roundToInt()}% used" }
  if (used == null && reset == null) return null
  return "$label: " + listOfNotNull(used, reset).joinToString(" · ")
}

internal fun duration(seconds: Long): String {
  val minutes = (seconds + 59) / 60
  val hours = minutes / 60
  return when {
    hours >= 24 -> "${hours / 24}d ${hours % 24}h"
    hours >= 1 -> "${hours}h ${minutes % 60}m"
    else -> "${minutes}m"
  }
}

/** What the session has cost, in its currency: `$0.42`, `1.50 EUR`. Null when the agent reports no cost. */
internal fun costText(usage: ThreadUsage): String? {
  val amount = String.format(Locale.US, "%.2f", usage.cost ?: return null)
  return if (usage.currency == null || usage.currency == "USD") "$$amount" else "$amount ${usage.currency}"
}

/** [costs] by currency, each on its own, as sums of two currencies say nothing: `$0.42`, `$2.00 + 1.50 EUR`. Null for none. */
internal fun costsText(costs: Map<String, Double>): String? =
  costs.entries.sortedWith(compareBy({ it.key != "USD" }, { it.key })).joinToString(" + ") { (currency, amount) -> costText(ThreadUsage(0, 0, cost = amount, currency = currency)).orEmpty() }.ifEmpty { null }

/** A number of tokens for a person: `850`, `68k`, `1.5M`. */
internal fun tokens(count: Long): String = when {
  count < 1_000 -> count.toString()
  count < 1_000_000 -> "${(count / 1000.0).roundToInt()}k"
  else -> String.format(Locale.US, "%.1f", count / 1_000_000.0).removeSuffix(".0") + "M"
}

/**
 * This update on top of what was known [before]. An update that carries no cost or no limits does not mean there are
 * none: the agent sends those only now and then. A limit replaces the earlier one of its own kind.
 */
fun ThreadUsage.after(before: ThreadUsage?): ThreadUsage {
  if (before == null) return this
  val kinds = limits.map { it.kind }.toSet()
  return copy(
    cost = cost ?: before.cost,
    limitsAt = if (limits.isNotEmpty()) limitsAt ?: before.limitsAt else before.limitsAt,
    currency = currency ?: before.currency,
    earlier = before.earlier,
    turnTokens = turnTokens ?: before.turnTokens,
    limits = before.limits.filter { it.kind !in kinds }.plus(limits).sortedBy { ORDER.indexOf(it.kind).let { i -> if (i < 0) ORDER.size else i } },
  )
}

private val ORDER = listOf("five_hour", "seven_day", "seven_day_opus", "seven_day_sonnet", "seven_day_overage_included")

/**
 * Claude's adapter attaches the account limits it was last told about to a usage update, under `_claude/rateLimit`.
 * The shape is Claude Code's own (read from its schema on 2026-11-26): `status`, `rateLimitType`, `resetsAt` in
 * seconds, `utilization` as a share of one, and `unifiedWindows` with the same per window. It is not part of the
 * protocol, so every field is optional here and anything unexpected gives fewer limits instead of an error.
 */
fun limitsFromMeta(meta: String?): List<UsageLimit> {
  if (meta == null) return emptyList()
  val root = runCatching { Json.parseToJsonElement(meta) }.getOrNull() as? JsonObject ?: return emptyList()
  val info = root["_claude/rateLimit"] as? JsonObject ?: return emptyList()
  val type = text(info, "rateLimitType")
  val status = text(info, "status")
  val windows = (info["unifiedWindows"] as? JsonObject).orEmpty().mapNotNull { (kind, value) ->
    val window = value as? JsonObject ?: return@mapNotNull null
    // The note's own status is about the window it names.
    // What the note says at the top is about the window it names, and fills in whatever that window leaves out.
    val named = kind == type
    UsageLimit(
      kind, text(window, "status") ?: status.takeIf { named },
      percent(window) ?: percent(info).takeIf { named }, seconds(window) ?: seconds(info).takeIf { named },
    )
  }
  if (windows.isNotEmpty()) return windows
  if (type == null && status == null && percent(info) == null && seconds(info) == null) return emptyList()
  return listOf(UsageLimit(type, status, percent(info), seconds(info)))
}

private fun text(o: JsonObject, name: String) = (o[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

/** `utilization` is a share of one. Anything that is not a real, non-negative number is no percentage at all. */
private fun percent(o: JsonObject): Double? {
  val value = (o["utilization"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull ?: return null
  if (!value.isFinite() || value < 0) return null
  return (value * 100).coerceAtMost(100.0)
}

private fun seconds(o: JsonObject): Long? = (o["resetsAt"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it > 0 }
