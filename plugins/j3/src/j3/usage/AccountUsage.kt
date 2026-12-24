package j3.usage

import j3.threads.J3Thread
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlin.math.roundToInt
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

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

/**
 * Reads Antigravity's `agy usage --json` output: `command.data.groups[].buckets[]`. A missing `remaining_fraction`
 * stays `null` (never 0% or 100%); an absent or epoch (`<= 0`) `reset_time` stays `null`. Group-prefixed kinds prevent
 * `3p-*` buckets from colliding with `gemini-*` buckets. Unknown bucket ids are skipped so arbitrary output is never
 * copied into `kind`. Returns `null` on a failed, wrong, or malformed response; returns `emptyList()` for a successful
 * response with no usable values (so callers clear stale percentages).
 */
fun antigravityLimits(json: String): List<UsageLimit>? {
  val root = runCatching { Json.parseToJsonElement(json) }.getOrNull() as? JsonObject ?: return null
  if ((root["status"] as? JsonPrimitive)?.takeIf { it.isString }?.content != "SUCCESS") return null
  val command = root["command"] as? JsonObject ?: return null
  if ((command["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content != "usage") return null
  val groups = (command["data"] as? JsonObject)?.get("groups") as? JsonArray ?: return null
  val out = mutableListOf<UsageLimit>()
  for (groupEl in groups) {
    val group = groupEl as? JsonObject ?: continue
    val buckets = group["buckets"] as? JsonArray ?: continue
    for (bucketEl in buckets) {
      val bucket = bucketEl as? JsonObject ?: continue
      val id = (bucket["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() } ?: continue
      val kind = when (id) {
        "gemini-5h" -> "five_hour"
        "gemini-weekly" -> "seven_day"
        "3p-5h" -> "agy_3p_five_hour"
        "3p-weekly" -> "agy_3p_seven_day"
        else -> continue
      }
      val remaining = (bucket["remaining_fraction"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
        ?.takeIf { it.isFinite() && it in 0.0..1.0 }
      val used = remaining?.let { ((1.0 - it) * 100.0).coerceIn(0.0, 100.0) }
      val resets = (bucket["reset_time"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?.let { runCatching { Instant.parse(it).epochSecond }.getOrNull() }
        ?.takeIf { it > 0 }
      if (used == null && resets == null) continue
      val status = if (remaining != null && remaining <= 0.0) "rejected" else null
      out += UsageLimit(kind, status, used, resets)
    }
  }
  return out
}

/** What the sessions of the agent [agentId] in [thread] reported: the one it has now, those of its closed segments, and the one that waits for a return. */
fun usagesOf(thread: J3Thread, agentId: String): List<ThreadUsage> =
  thread.segments.filter { it.agent.id == agentId }.mapNotNull { it.usage } +
  listOfNotNull(thread.previous?.takeIf { it.agent.id == agentId }?.usage, thread.usage?.takeIf { thread.agentId == agentId })

/** What the agent [agentId] cost in [thread], by currency, over all its sessions. */
fun costsOf(thread: J3Thread, agentId: String): Map<String, Double> = usagesOf(thread, agentId).fold(emptyMap()) { sum, usage -> added(sum, usage.costs) }

/** The newest limits any thread of this agent has reported; null when none has. */
fun reportedLimits(threads: List<J3Thread>, agentId: String, name: String): AgentLimits? =
  // By when the limits were reported, not by when the thread was last touched: renaming a thread is not news about limits.
  // A report saved before reports were dated has no time to show; the thread's next turn replaces it.
  // A thread that changed its agent keeps what each of them reported, as that agent's.
  threads.flatMap { usagesOf(it, agentId) }.filter { u -> u.limits.isNotEmpty() && u.limitsAt != null }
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

/** What to show after asking Antigravity (`agy usage --json`): the answer dated now, or what [afterFailedRead] keeps. */
fun afterAntigravityRead(known: AgentLimits?, limits: List<UsageLimit>?, now: Long): AgentLimits? =
  if (limits != null) AgentLimits("Antigravity", limits, now) else afterFailedRead(known, now)

/** One window in the detail popup: `5-hour limit`, 91, FULL, `resets in 38m`. [percent] is null when the agent gave none. */
data class UsageRow(val label: String, val percent: Int?, val level: MeterLevel, val detail: String)

/** One agent in the detail popup. [asOf] says how old the numbers are; [note] stands in for rows when there are none. */
data class UsagePanel(val agent: String, val asOf: String, val rows: List<UsageRow>, val note: String?)

/**
 * The detail popup: a panel for every agent in [agents], in that order, whether or not anything is known about it,
 * then any other agent that reported something. [now] is in seconds since 1970.
 */
fun usagePanels(
  usage: List<AgentLimits>, agents: List<String>, now: Long, zone: ZoneId = ZoneId.systemDefault(),
  /** The agents that are being asked at this moment: one of them nothing is known about says so, not that it did not answer. */
  asking: Set<String> = emptySet(),
): List<UsagePanel> {
  val names = agents + usage.map { it.agent }.filter { it !in agents }.distinct()
  return names.map { name ->
    // An agent with no window at all is one nothing is known about: no rows, no age, and the reason in words.
    val known = usage.firstOrNull { it.agent == name }?.takeIf { it.limits.isNotEmpty() }
      ?: return@map UsagePanel(name, "", emptyList(), if (name in asking) "Asking $name…" else nothingKnown(name))
    val rows = live(known.limits, now).map { limit ->
      val percent = limit.usedPercent?.roundToInt()?.coerceIn(0, 100)
      val reached = limit.status == "rejected"
      val level = when {
        reached -> MeterLevel.FULL
        // The agent's own warning counts whatever the number is; it never makes a full window look less full.
        limit.status?.contains("warning") == true -> maxOf(MeterLevel.HIGH, meterLevel(percent ?: 0))
        else -> meterLevel(percent ?: 0)
      }
      val reset = limit.resetsAt?.let { "resets in ${duration(it - now)}" }
      val label = if (limit.kind?.startsWith("minutes_") == true) "${shortName(limit.kind)} limit" else limitLabel(limit.kind)
      // The state in words, so that amber and red do not rest on the colour: for a row without a number too.
      val state = when {
        reached -> "reached"
        level == MeterLevel.FULL -> "almost reached"
        level == MeterLevel.HIGH -> "high"
        else -> null
      }
      UsageRow(label, percent, level, listOfNotNull(state, reset).joinToString(" · "))
    }
    UsagePanel(name, asOf(known.asOf, now, zone), rows, if (rows.isEmpty()) "The windows last reported have reset. Nothing newer is known." else null)
  }
}

private fun nothingKnown(agent: String) = when (agent) {
  // Claude tells its limits only with a turn; Codex and Antigravity are asked as the popup opens, so no numbers after that means no answer.
  "Claude" -> "Reported with Claude's next turn"
  "Codex" -> "Codex did not answer. Is it signed in?"
  "Antigravity" -> "Antigravity did not answer. Is it signed in?"
  else -> "Nothing reported yet"
}

/** `as of now` under a minute, then the time of day, with the date when that was another day. */
private fun asOf(at: Long, now: Long, zone: ZoneId): String {
  if (now - at < 60) return "as of now"
  val then = Instant.ofEpochSecond(at).atZone(zone)
  val sameDay = then.toLocalDate() == Instant.ofEpochSecond(now).atZone(zone).toLocalDate()
  return "as of " + (if (sameDay) TIME else DAY_TIME).format(then)
}

private val TIME = DateTimeFormatter.ofPattern("HH:mm")
private val DAY_TIME = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.ENGLISH)

/** A window in two or three characters, for the bottom bar. */
private fun shortName(kind: String?): String = when {
  kind == "five_hour" -> "5h"
  kind == "seven_day" -> "week"
  kind == "seven_day_opus" -> "week Opus"
  kind == "seven_day_sonnet" -> "week Sonnet"
  kind == "seven_day_overage_included" -> "week+"
  kind == "agy_3p_five_hour" -> "3p 5h"
  kind == "agy_3p_seven_day" -> "3p week"
  kind != null && kind.startsWith("minutes_") -> kind.removePrefix("minutes_").toLongOrNull()?.let { m ->
    when {
      m % 1440 == 0L -> "${m / 1440}d"
      m % 60 == 0L -> "${m / 60}h"
      else -> "${m}m"
    }
  } ?: "limit"
  else -> "limit"
}

/** A window in compact form for the icon-based bottom status bar (`5h`, `w`). */
internal fun compactShortName(kind: String?): String = when {
  kind == "five_hour" -> "5h"
  kind == "seven_day" -> "w"
  kind == "seven_day_opus" -> "w Opus"
  kind == "seven_day_sonnet" -> "w Sonnet"
  kind == "seven_day_overage_included" -> "w+"
  kind == "agy_3p_five_hour" -> "3p 5h"
  kind == "agy_3p_seven_day" -> "3p w"
  else -> shortName(kind)
}

/** One compact window segment in the bottom bar: label (`5h`/`w`), value (`42%`/`reached`), and alert level. */
data class UsageBarPart(val label: String, val value: String, val level: MeterLevel)

/** One agent group in the compact bottom bar: agent name (for its badge icon) and live window segments. */
data class UsageBarItem(val agent: String, val parts: List<UsageBarPart>)

private fun live(limits: List<UsageLimit>, now: Long) = limits.filter {
  (it.resetsAt == null || it.resetsAt > now) &&
    // Hide unused Antigravity 3rd-party pools until used or given a reset window.
    !(it.kind?.startsWith("agy_3p_") == true && (it.usedPercent == null || it.usedPercent <= 0.0) && it.resetsAt == null)
}

/** Compact model for the icon-based bottom status bar: `[C] w 47%  [X] w 65%  [A] 5h 42% · w 11%`. */
fun usageBarItems(usage: List<AgentLimits>, now: Long): List<UsageBarItem> = usage.mapNotNull { agent ->
  val parts = live(agent.limits, now).mapNotNull { limit ->
    val reached = limit.status == "rejected"
    val percent = limit.usedPercent?.roundToInt()?.coerceIn(0, 100)
    val level = when {
      reached -> MeterLevel.FULL
      limit.status?.contains("warning") == true -> maxOf(MeterLevel.HIGH, meterLevel(percent ?: 0))
      else -> meterLevel(percent ?: 0)
    }
    when {
      reached -> UsageBarPart(compactShortName(limit.kind), "reached", MeterLevel.FULL)
      percent != null -> UsageBarPart(compactShortName(limit.kind), "$percent%", level)
      else -> null
    }
  }
  if (parts.isEmpty()) null else UsageBarItem(agent.agent, parts)
}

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

/** How long Codex is left alone after it was asked, while a thread of it works. */
const val CODEX_EVERY_MS: Long = 5 * 60_000L

/** Whether a thread of Codex works now: the only time Codex is asked for the account's limits without the user asking. */
fun codexWorking(threads: List<J3Thread>): Boolean = threads.any { it.agentId == "codex" && it.state == j3.threads.ThreadState.WORKING }

/** Whether a thread of Antigravity works now: the only time Antigravity is asked for its limits without the user asking. */
fun antigravityWorking(threads: List<J3Thread>): Boolean = threads.any { it.agentId == "antigravity" && it.state == j3.threads.ThreadState.WORKING }

/**
 * How long from [nowMs] until Codex may be asked by itself again: [everyMs] after it was last asked ([lastAskedMs];
 * null for never, and then at once). Never longer than [everyMs], whatever the clock did.
 */
fun codexAskIn(lastAskedMs: Long?, nowMs: Long, everyMs: Long = CODEX_EVERY_MS): Long =
  if (lastAskedMs == null) 0 else (lastAskedMs + everyMs - nowMs).coerceIn(0, everyMs)

/**
 * Calls [ask] while [working] says a thread of Codex works: each time [everyMs] have passed since Codex was last
 * asked ([lastAsked], by whoever asked: an ask of the user's counts). Nothing is asked while none works, however long.
 * It never returns by itself.
 */
suspend fun askWhileWorking(working: kotlinx.coroutines.flow.Flow<Boolean>, everyMs: Long, lastAsked: () -> Long?, now: () -> Long, ask: suspend () -> Unit) {
  working.distinctUntilChanged().collectLatest { works ->
    if (!works) return@collectLatest
    while (true) {
      // Asked of the clock again after each wait: an ask of the user's meanwhile moves this one.
      val wait = codexAskIn(lastAsked(), now(), everyMs)
      if (wait > 0) {
        kotlinx.coroutines.delay(wait)
        continue
      }
      ask()
      // An ask that was passed over noted no time: it is not made again at once.
      if (codexAskIn(lastAsked(), now(), everyMs) <= 0) kotlinx.coroutines.delay(everyMs)
    }
  }
}

/**
 * Whether an ask for a working thread is still to be made when its turn has come: a thread of Codex still works,
 * and nobody asked meanwhile. The user's own asks are not held to this.
 */
fun codexAutoAskDue(working: Boolean, lastAskedMs: Long?, nowMs: Long, everyMs: Long = CODEX_EVERY_MS): Boolean =
  working && codexAskIn(lastAskedMs, nowMs, everyMs) <= 0
