package j3.ui

import j3.permissions.isPlanReview
import j3.threads.CallEnd
import j3.threads.J3Thread
import j3.threads.SubagentState
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import j3.threads.callEnd
import j3.threads.checkOf

/** What a thread does or waits for at this moment, as far as j3 sees it. Times are the tool call's own, or the request's. */
sealed interface ThreadNow {
  /** A command of the agent's runs, since [sinceMs]; null when the call did not say when it began. */
  data class Running(val command: String, val sinceMs: Long?) : ThreadNow

  /** The thread waits for the user: for [ask], since [sinceMs]. */
  data class ForUser(val ask: Ask, val sinceMs: Long?) : ThreadNow

  /** The thread waits for the check of another agent ([agent] is `Codex`), which runs since [sinceMs]. */
  data class ForCheck(val agent: String, val sinceMs: Long?) : ThreadNow

  /** A command of the thread waits for [name], which the thread called [holder] has held for [heldMs]. */
  data class ForResource(val name: String, val holder: String, val heldMs: Long?) : ThreadNow

  enum class Ask(val words: String) { APPROVAL("an approval"), QUESTION("a question"), PLAN("a plan") }
}

/**
 * The words for what a thread waits for, in three pieces as the board `Waiting` draws them: [lead] as it is (amber
 * when the wait is for the user, [forUser]), [code] in the letters of code, [dim] after them.
 */
data class WaitingLine(val lead: String, val code: String = "", val dim: String = "", val forUser: Boolean = false) {
  val text: String get() = lead + code + dim
}

/** The most characters of a command that a line says. */
const val WAITING_COMMAND_CHARS = 40

/**
 * The words for [state] at [nowMs]: `Running ./bazel.cmd test … · 7m` from the tool call itself, `Waiting for you ·
 * 2m · an approval`, `Waiting for Codex check · 3m`, `Waiting for dev-app · held by “Fix paste” · 3m`. Null for a
 * thread that does and waits for nothing. [short] says a command by its program and its first word, for a row and
 * the bottom bar; else by its first [WAITING_COMMAND_CHARS] characters. A time that is not known is left out.
 */
fun waitingLine(state: ThreadNow?, nowMs: Long, short: Boolean = false): WaitingLine? {
  fun since(at: Long?) = at?.let { " · " + shortElapsed(((nowMs - it) / 1000).coerceAtLeast(0)) }.orEmpty()
  return when (state) {
    null -> null
    is ThreadNow.Running -> {
      val line = j3.ui.chat.visible(lineLookedAt(state.command))
      val shown = if (short) commandWords(line) else if (line.length > WAITING_COMMAND_CHARS) line.take(WAITING_COMMAND_CHARS - 1).trimEnd() + "…" else line
      WaitingLine("Running ", shown.ifEmpty { "a command" }, since(state.sinceMs))
    }
    is ThreadNow.ForUser -> WaitingLine("Waiting for you", "", since(state.sinceMs) + " · " + state.ask.words, forUser = true)
    is ThreadNow.ForCheck -> WaitingLine("Waiting for ${state.agent} check", "", since(state.sinceMs))
    is ThreadNow.ForResource ->
      WaitingLine("Waiting for ", state.name, " · held by “${j3.ui.chat.plain(state.holder, 40, oneLine = true)}”" + state.heldMs?.let { " · " + j3.actions.heldFor(it) }.orEmpty())
  }
}

/**
 * What [thread] does or waits for, from its transcript as shown ([items]): the user's answer first, then the check
 * of another agent that runs, then the newest command of the turn that still runs. Null for a thread with no turn
 * running, and for one that only thinks or writes. A wait for a resource is not in the transcript: [withResource].
 */
fun threadNow(thread: J3Thread, items: List<TranscriptItem>): ThreadNow? {
  if (thread.state == ThreadState.WAITING) {
    val open = items.lastOrNull { (it is TranscriptItem.Permission && !it.resolved) || (it is TranscriptItem.Question && !it.resolved) }
    val request = open as? TranscriptItem.Permission
    val tool = request?.let { asked -> items.firstOrNull { it.key == asked.toolCallKey } as? TranscriptItem.ToolCall }
    val ask = when {
      open is TranscriptItem.Question || request?.toolCallKey?.isEmpty() == true -> ThreadNow.Ask.QUESTION
      request != null && (isPlanReview(request.kind) || isPlanReview(tool?.kind)) -> ThreadNow.Ask.PLAN
      request == null && thread.question -> ThreadNow.Ask.QUESTION
      else -> ThreadNow.Ask.APPROVAL
    }
    return ThreadNow.ForUser(ask, tool?.startedAt ?: thread.updatedAt)
  }
  if (thread.state != ThreadState.WORKING) return null
  thread.subagents.firstOrNull { it.state == SubagentState.RUNNING && checkOf(it) != null }?.let { sub -> return ThreadNow.ForCheck(checkOf(sub)!!.agent, sub.startedAt) }
  val from = items.indexOfLast { it is TranscriptItem.UserMessage && !it.steer }
  // What became of the request for each call of the turn: a command that was refused, or whose request ended with
  // no answer, does not run, whatever the agent leaves its call as.
  val asked = HashMap<String, TranscriptItem.Permission>()
  for (index in from + 1 until items.size) (items[index] as? TranscriptItem.Permission)?.let { asked[it.toolCallKey] = it }
  for (index in items.indices.reversed()) {
    if (index <= from) break
    val call = items[index] as? TranscriptItem.ToolCall ?: continue
    if (call.kind != "execute") continue
    val request = asked[call.key]
    if (request != null && (!request.resolved || request.chosenId == null)) continue
    if (callEnd(call, request) == CallEnd.OPEN) return ThreadNow.Running(bareCommand(call.title), call.startedAt)
  }
  return null
}

/** The command of a call as the agent titles it, without the backticks agents put round one. */
private fun bareCommand(title: String): String {
  val text = title.trim()
  return if (text.length >= 2 && text.first() == '`' && text.last() == '`') text.substring(1, text.length - 1) else text
}

/**
 * [now] with what the thread waits for of the things only one thread may hold: a command of it that waits for one
 * says so before a command that runs, and after the user's answer. [titleOf] names a thread.
 */
fun withResource(now: ThreadNow?, resources: j3.actions.ThreadResources?, titleOf: (String) -> String): ThreadNow? {
  val wait = resources?.waits?.firstOrNull() ?: return now
  if (now is ThreadNow.ForUser) return now
  return ThreadNow.ForResource(wait.name, j3.actions.holderShown(wait, titleOf), wait.sinceMs)
}

/** After this long without a line of output a command that runs says so beside its row. j3 does nothing else about it. */
const val QUIET_AFTER_MS = 5 * 60_000L

/**
 * `no output for 5m` for a command that runs since [startedAt] and whose output last grew at [outputAt] (null when
 * it never did), at [nowMs]; null before [QUIET_AFTER_MS] have passed, and when neither time is known. The minutes
 * go on counting. It is gone with the next line of output.
 */
fun quietNote(startedAt: Long?, outputAt: Long?, nowMs: Long): String? {
  val last = listOfNotNull(startedAt, outputAt).maxOrNull() ?: return null
  val quiet = nowMs - last
  return if (quiet < QUIET_AFTER_MS) null else "no output for ${quiet / 60_000}m"
}
