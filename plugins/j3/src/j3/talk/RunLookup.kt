package j3.talk

import j3.agents.ToolStatus
import j3.changes.ChangesReader
import j3.threads.BackgroundKind
import j3.threads.BackgroundState
import j3.threads.J3Thread
import j3.threads.RunEvidence
import j3.threads.TranscriptItem
import j3.threads.backgroundState
import j3.threads.visibleItems
import j3.ui.chat.startsTurn
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

internal const val TOOL_LIST_RUNS = "list_runs"
internal const val TOOL_RUN_RESULT = "run_result"
private val runIdPattern = Regex("[a-f0-9]{32}")

/** Record the observed checkout HEAD. The command can also use uncommitted files. */
internal fun runHead(folder: String, command: String): String? {
  val directory = runDirectory(command) ?: return null
  val root = Path.of(folder).toAbsolutePath().normalize()
  val path = root.resolve(directory)
  if (!path.startsWith(root) || path.any { it.toString() == ".." }) return null
  var current = root
  for (part in root.relativize(path.normalize())) {
    current = current.resolve(part)
    if (Files.isSymbolicLink(current)) return null
  }
  if (!Files.isDirectory(current) || !current.toRealPath().startsWith(root.toRealPath())) return null
  return ChangesReader().head(current.toString())
}

/** The launcher key is stable when output arrives. It can repeat in a different thread. */
private fun runId(thread: String, key: String): String {
  val digest = MessageDigest.getInstance("SHA-256").digest("$thread\u0000$key".toByteArray())
  return HexFormat.of().formatHex(digest, 0, 16)
}

internal fun runCommand(command: String?, kind: String?, title: String?): String? =
  command ?: title?.takeIf { kind == "execute" }?.removePrefix("Run ")

/** Retain structured results from a late background packet. Keep the raw tail in session memory. */
internal fun runEvidence(call: TranscriptItem.ToolCall, tail: String): RunEvidence? {
  val command = runCommand(call.command, call.kind, call.title) ?: return null
  val result = runSummary(command, tail, call.exitCode, call.status, call.interrupted) { withoutSecrets(it, emptyList()) } ?: return null
  if (result.counts.isEmpty() && result.failures.isEmpty() && result.outcome !in setOf("build_failed", "no_tests", "failed")) return null
  val previous = call.runEvidence
  return RunEvidence(result.counts.ifEmpty { previous?.counts.orEmpty() },
                     (previous?.failures.orEmpty() + result.failures).distinct().take(8), result.outcome)
}

private fun describeRun(
  id: String, turn: Int, call: TranscriptItem.ToolCall, background: TranscriptItem.Background?, details: Boolean, mask: (String) -> String,
): JsonObject? {
  val command = runCommand(call.command, call.kind, call.title) ?: return null
  val state = background?.let { backgroundState(it.state) }
  val status = when (state) {
    BackgroundState.RUNNING -> ToolStatus.RUNNING
    BackgroundState.FINISHED -> ToolStatus.DONE
    BackgroundState.FAILED, BackgroundState.STOPPED, BackgroundState.GONE -> ToolStatus.FAILED
    null -> call.status
  }
  val cancelled = if (state == null) call.interrupted else state == BackgroundState.STOPPED
  val exit = if (background == null) call.exitCode else background.exit
  val summary = runSummary(command, call.output, exit, status, cancelled, mask) ?: return null
  val saved = call.runEvidence
  val counts = saved?.counts?.ifEmpty { null } ?: summary.counts
  val failures = (saved?.failures.orEmpty() + summary.failures).distinct().filter { mask(it) == it }
  val outcome = when {
    state == BackgroundState.GONE -> "unknown"
    summary.outcome == "running" || summary.outcome == "cancelled" -> summary.outcome
    (counts["failed"] ?: 0) > 0 || failures.isNotEmpty() -> "failed"
    saved?.outcome == "failed" -> "failed"
    saved?.outcome == "build_failed" -> "build_failed"
    counts["total"] == 0 || saved?.outcome == "no_tests" -> "no_tests"
    summary.outcome == "unknown" && (counts["passed"] ?: 0) > 0 -> "passed"
    else -> summary.outcome
  }
  return buildJsonObject {
    put("run_id", id)
    put("turn", turn)
    put("target", summary.target)
    put("revision", call.runRevision)
    put("outcome", outcome)
    put("started_at", call.startedAt)
    put("ended_at", if (background == null) call.endedAt else background.endedAt)
    put("exit_code", exit)
    put("partial", summary.partial || saved != null || failures.size > 8)
    putJsonObject("counts") { for ((key, count) in counts) put(key, count) }
    if (details) putJsonArray("failures") { failures.take(8).forEach { add(it) } }
  }
}

internal fun runLookup(
  thread: J3Thread, items: List<TranscriptItem>, name: String, args: JsonObject, mask: (String) -> String,
): JsonObject {
  fun invalid() = toolResult("Use list_runs with an optional limit from 1 to 50 and a non-negative offset, or run_result with a listed run_id.", true)
  fun number(key: String, default: Int) = if (key !in args) default else (args[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
  val limit = number("limit", 20) ?: return invalid()
  val offset = number("offset", 0) ?: return invalid()
  val wanted = when (name) {
    TOOL_LIST_RUNS -> {
      if (args.keys.any { it != "limit" && it != "offset" } || limit !in 1..50 || offset < 0) return invalid()
      null
    }
    TOOL_RUN_RESULT -> {
      if (args.keys != setOf("run_id")) return invalid()
      (args["run_id"] as? JsonPrimitive)?.takeIf { it.isString && runIdPattern.matches(it.content) }?.content ?: return invalid()
    }
    else -> return invalid()
  }
  val shown = visibleItems(items)
  val backgrounds = shown.filterIsInstance<TranscriptItem.Background>().filter { it.kind == BackgroundKind.COMMAND.word }.associateBy { it.toolKey }
  var turn = shown.count(::startsTurn)
  val page = mutableListOf<JsonObject>()
  var skipped = 0
  for (item in shown.asReversed()) {
    if (startsTurn(item)) turn--
    if (item !is TranscriptItem.ToolCall) continue
    if (item.command == null && item.kind != "execute") continue
    val id = runId(thread.id, item.key)
    if (wanted != null && id != wanted) continue
    val run = describeRun(id, turn, item, backgrounds[item.key], wanted != null, mask) ?: continue
    if (wanted != null) return toolResult(run.toString(), false)
    if (skipped < offset) {
      skipped++
      continue
    }
    page += run
    if (page.size > limit) break
  }
  if (wanted != null) return toolResult("This run is unavailable. List the visible runs in this thread.", true)
  val result = buildJsonObject {
    putJsonArray("runs") { page.take(limit).forEach { add(it) } }
    if (page.size > limit) put("next_offset", offset + limit)
  }
  return toolResult(result.toString(), false)
}
