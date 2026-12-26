package j3.threads

/**
 * "Run this yourself": a step that is the user's to take, as a card in the thread. Nothing runs without a press of
 * the user, and nothing is sent to the agent without a second press.
 */
sealed interface RunYourself {
  /** The card offers [command], to run in [folder]; [why] is one line that says why it is the user's. */
  data class Offered(val command: String, val folder: String, val why: String) : RunYourself

  /** The command runs in a terminal of the thread, [since] this time in milliseconds. */
  data class Running(val since: Long) : RunYourself

  /**
   * The terminal of the command was closed and its process is not known to be gone yet; the run began at [since].
   * Nothing is offered until the process has ended: a second run beside the first is impossible.
   */
  data class Stopping(val since: Long) : RunYourself

  /** The command ended with [exit], null when nobody knows it; [tail] is the end of what it printed ([runTail]). */
  data class Ended(val exit: Int?, val tail: String) : RunYourself

  /** The result went to the agent as a message of the user. */
  data object Sent : RunYourself

  /** The user ended the card. */
  data object Dismissed : RunYourself
}

/** What happens to a card. */
sealed interface RunEvent {
  /** The user pressed `Run in terminal`, or `Run again`, at [now]. */
  data class Run(val now: Long) : RunEvent

  /** The command ended. */
  data class Finished(val exit: Int?, val tail: String) : RunEvent

  /** The terminal of the command was closed while its process was not known to be gone. */
  data object Closing : RunEvent

  /** The user pressed `Send result`, and the message was taken. */
  data object Send : RunEvent

  /** The user pressed `Dismiss`. */
  data object Dismiss : RunEvent

  /** The app was started again: a run of the app before is not this app's. */
  data object Restarted : RunEvent

  /** No terminal started for the press: the folder was refused. */
  data object NotStarted : RunEvent

  /** The thread did not take the message of `Send result`: the result is there still. */
  data class NotSent(val exit: Int?, val tail: String) : RunEvent
}

/**
 * [state] after [event]. One run at a time: a press while it runs changes nothing. Only a result is sent. A card
 * that is sent or dismissed stays so. [offer] is the card as it was offered, for a run that did not start.
 */
fun next(state: RunYourself, event: RunEvent, offer: RunYourself.Offered? = null): RunYourself = when (state) {
  is RunYourself.Offered -> when (event) {
    is RunEvent.Run -> RunYourself.Running(event.now)
    RunEvent.Dismiss -> RunYourself.Dismissed
    else -> state
  }
  is RunYourself.Running -> when (event) {
    is RunEvent.Finished -> RunYourself.Ended(event.exit, event.tail)
    RunEvent.Restarted -> RunYourself.Ended(null, "")
    RunEvent.NotStarted -> offer ?: state
    RunEvent.Closing -> RunYourself.Stopping(state.since)
    else -> state
  }
  is RunYourself.Ended -> when (event) {
    is RunEvent.Run -> RunYourself.Running(event.now)
    RunEvent.Send -> RunYourself.Sent
    RunEvent.Dismiss -> RunYourself.Dismissed
    else -> state
  }
  is RunYourself.Stopping -> when (event) {
    is RunEvent.Finished -> RunYourself.Ended(event.exit, event.tail)
    RunEvent.Restarted -> RunYourself.Ended(null, "")
    else -> state
  }
  RunYourself.Sent -> if (event is RunEvent.NotSent) RunYourself.Ended(event.exit, event.tail) else state
  RunYourself.Dismissed -> state
}

const val RUN_TAIL_LINES = 20
const val RUN_TAIL_CHARS = 2_000

private const val COMMAND_MAX = 4_000

/** Colour codes and the other sequences a terminal takes for itself: none of them is text. */
private val ESCAPES = Regex("\u001B\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)|\u001B\\[[0-9:;<=>?]*[ -/]*[@-~]|\u001B[@-Z\\\\-_]")

/** A name that says credential, as [j3.projects.safeLine] knows them, with or without quotes of its own, and the sign after it. */
private const val CREDENTIAL_NAME = "(?:token|password|passwd|secret|key|authorization|credential|cookie)[\\w.-]*[\"']?\\s*[=:]"

/** Such a name, and the quote its value begins with. */
private val NAMED_QUOTE = Regex("(?i)$CREDENTIAL_NAME\\s*([\"'])")

/** Such a name and the quote its value begins with, at the end of what is looked at. */
private val NAMED_OPENING = Regex("(?i)$CREDENTIAL_NAME\\s*[\"']$")

/** Such a name at the end of a line: its value may begin on the next. */
private val NAME_AT_END = Regex("(?i)$CREDENTIAL_NAME\\s*$")
private val FIRST_QUOTE = Regex("^\\s*([\"'])")

/**
 * A line that reads as a new field, `name: value` or `name=value`, with a value after the sign: a value in quotes
 * that nothing closed does not go on into it. A line of a key that ends in `=` is none.
 */
private val NEW_FIELD = Regex("^\\s*[\"']?[A-Za-z_][\\w.-]{0,63}[\"']?\\s*[:=]\\s*[^\\s=]")

/** Where the [quote] that closes a value stands in [line] at or after [from]: one with a backslash before it closes nothing. -1 when the line has none. */
private fun closingQuote(line: String, from: Int, quote: Char): Int {
  var at = from
  while (at < line.length) {
    when (line[at]) {
      '\\' -> at += 2
      quote -> return at
      else -> at++
    }
  }
  return -1
}

/**
 * [lines] without the values in quotes of what is named like a credential: each is `…` from its opening quote to
 * the quote that closes it, on its line or on a later one, whatever stands between them: also the name of another
 * credential with a value in quotes of the other kind. A value that no quote of its kind closes anywhere after it
 * goes on over the lines after it, up to one that reads as a new field ([NEW_FIELD]). The value may begin on the
 * line after its name.
 */
private fun withoutQuotedValues(lines: List<String>): List<String> {
  var open: Char? = null
  // The line before ended with the name of a credential and its sign: a quote this line begins with begins its value.
  var awaited = false
  // For each line and each kind of quote: whether that line or a later one has such a quote that can close a value.
  val closes = HashMap<Char, BooleanArray>()
  for (quote in "\"'") {
    val later = BooleanArray(lines.size + 1)
    for (index in lines.indices.reversed()) later[index] = later[index + 1] || closingQuote(lines[index], 0, quote) >= 0
    closes[quote] = later
  }
  return lines.mapIndexed { index, line ->
    val out = StringBuilder()
    var at = 0
    // A value that nothing closed ends before a line that reads as a new field: one quote without its pair, far
    // above, does not take out all that follows.
    // Only a value that nothing closes: one whose quote closes further on is taken out up to that quote, whatever its lines read like.
    // Inside a value nothing but its own closing quote ends it: a credential named in it, in quotes of the other kind, is part of it.
    if (open != null && NEW_FIELD.containsMatchIn(line) && closes[open]?.get(index) != true) open = null
    val quote = open
    if (quote != null) {
      var end = closingQuote(line, 0, quote)
      out.append('…')
      // The quote that ends it is the one a credential named here begins with: the value before ends and that one
      // begins, with nothing shown between them. It ends at its own closing quote, on this line or on a later one.
      // The same for a quote that begins this line when the line before ended with the name of a credential.
      if (end >= 0 && awaited && line.substring(0, end).isBlank()) end = closingQuote(line, end + 1, quote)
      while (end >= 0 && NAMED_OPENING.containsMatchIn(line.substring(0, end + 1))) end = closingQuote(line, end + 1, quote)
      if (end < 0) {
        // A name of a credential at the end of this line: a quote of this kind that begins the next is its value's, not the end of this one.
        awaited = NAME_AT_END.containsMatchIn(line)
        return@mapIndexed out.toString()
      }
      open = null
      at = end + 1
    }
    else if (awaited) FIRST_QUOTE.find(line)?.let { first ->
      val begins = first.groupValues[1][0]
      out.append(line, 0, first.range.last + 1).append('…')
      val end = closingQuote(line, first.range.last + 1, begins)
      if (end < 0) {
        open = begins
        awaited = false
        return@mapIndexed out.toString()
      }
      out.append(begins)
      at = end + 1
    }
    awaited = false
    while (true) {
      val found = NAMED_QUOTE.find(line, at)
      if (found == null) {
        out.append(line, at, line.length)
        awaited = NAME_AT_END.containsMatchIn(line.substring(at))
        break
      }
      val begins = found.groupValues[1][0]
      out.append(line, at, found.range.last + 1).append('…')
      val end = closingQuote(line, found.range.last + 1, begins)
      if (end < 0) {
        open = begins
        break
      }
      out.append(begins)
      at = end + 1
    }
    out.toString()
  }
}

/**
 * The end of what a command printed, as it is shown and sent: without the sequences of a terminal, the last
 * [RUN_TAIL_LINES] lines, [RUN_TAIL_CHARS] characters at most. A credential in quotes is taken out first, from
 * wherever in the output it began, since it can go on into the lines that are shown. Then the lines are cut to the
 * last ones, and each goes through [j3.projects.safeLine], which takes out what else reads as a credential. Empty
 * lines at the end are no lines.
 */
fun runTail(output: String): String {
  val plain = ESCAPES.replace(output, "").replace("\r\n", "\n").replace('\r', '\n')
  val all = plain.lines().map { line -> line.filter { it == '\t' || !it.isISOControl() }.trimEnd() }.dropLastWhile { it.isEmpty() }
  val tail = withoutQuotedValues(all).takeLast(RUN_TAIL_LINES).joinToString("\n") { j3.projects.safeLine(it) }
  return if (tail.length <= RUN_TAIL_CHARS) tail else tail.takeLast(RUN_TAIL_CHARS)
}

/** The card [card] of a thread and the number [run] of one of its runs: what a message that carries a result says of where it came from. */
data class RunRef(val card: String, val run: Int)

/** The result of the run with the number [run] of a card, as `Send result` takes it: what ran where, and how it ended. */
data class RunResult(val command: String, val folder: String, val exit: Int?, val tail: String, val run: Int)

/** `exit 0`, or `exit unknown` for a run whose end nobody saw. */
fun exitWords(exit: Int?): String = "exit ${exit ?: "unknown"}"

/** The message of the user that `Send result` sends: the command, where it ran, how it ended, and the last lines. */
fun runResultMessage(command: String, folder: String, exit: Int?, tail: String): String =
  "I ran this myself in ${j3.shownFullPath(folder)}:\n\n$command\n\nExit code: ${exit ?: "unknown"}\n" + if (tail.isEmpty()) "It printed nothing that j3 kept." else "Last lines of the output:\n\n$tail"

/** Why a step of an agent did not run. */
enum class Refusal {
  /** The user pressed `Deny`. */
  DECLINED_BY_USER,

  /** A rule of j3 answered the request with a no for the user. */
  DECLINED_BY_RULE,

  /** The agent may never run it: its permission mode, or a `never` rule of the project. */
  NEVER_RULE,
}

/** Whether a card is offered after [refusal]. Not when the user said no, in person or by a rule: only for what the agent may never do. */
fun offersRunYourself(refusal: Refusal): Boolean = refusal == Refusal.NEVER_RULE

/**
 * [command] as it can be shown whole and run as it is: trimmed, not empty, [COMMAND_MAX] characters at most, with
 * no character that is not shown or that turns the writing round. Null for any other: no card is offered for it.
 */
fun runnableCommand(command: String): String? {
  val trimmed = command.trim()
  if (trimmed.isEmpty() || trimmed.length > COMMAND_MAX) return null
  val hidden = trimmed.any { char ->
    val type = Character.getType(char).toByte()
    (char.isISOControl() && char != '\n' && char != '\t') || type == Character.FORMAT || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR ||
    type == Character.SURROGATE || type == Character.PRIVATE_USE || type == Character.UNASSIGNED
  }
  return if (hidden) null else trimmed
}

private const val OFFERED = "offered"
private const val RUNNING = "running"
private const val STOPPING = "stopping"
private const val ENDED = "ended"
private const val SENT = "sent"

/** Taken by `Send result` for a message that the agent does not have yet. Shown as sent. */
private const val QUEUED = "queued"
private const val DISMISSED = "dismissed"

/** The state of the card [item] as it is kept in the thread's log. */
fun runState(item: TranscriptItem.RunYourself): RunYourself = when (item.phase) {
  RUNNING -> RunYourself.Running(item.since ?: 0)
  STOPPING -> RunYourself.Stopping(item.since ?: 0)
  ENDED -> RunYourself.Ended(item.exit, item.tail)
  SENT, QUEUED -> RunYourself.Sent
  DISMISSED -> RunYourself.Dismissed
  else -> RunYourself.Offered(item.command, item.folder, item.why)
}

/** [item] in [state], reached at [now]: a run that ended says how long it took. */
private fun withState(item: TranscriptItem.RunYourself, state: RunYourself, now: Long): TranscriptItem.RunYourself = when (state) {
  is RunYourself.Offered -> item.copy(phase = OFFERED, since = null, exit = null, tail = "", seconds = null)
  // Each run has a number, one more than the run before: who sends a result says which run it saw.
  is RunYourself.Running -> item.copy(phase = RUNNING, since = state.since, exit = null, tail = "", seconds = null, run = item.run + 1)
  is RunYourself.Stopping -> item.copy(phase = STOPPING, since = state.since)
  is RunYourself.Ended -> item.copy(phase = ENDED, exit = state.exit, tail = state.tail, seconds = item.since?.takeIf { state.exit != null || state.tail.isNotEmpty() }?.let { ((now - it) / 1000).coerceAtLeast(0) })
  RunYourself.Sent -> item.copy(phase = SENT)
  RunYourself.Dismissed -> item.copy(phase = DISMISSED, tail = "")
}

/**
 * The cards "Run this yourself" of the threads of [store], kept in each thread's own log as approvals are. Every
 * change of a card goes through here, one at a time. Safe to use from several threads at once.
 */
class RunYourselfCards(private val store: ThreadStore) {
  private val lock = Any()

  /** The cards whose command this run of the app started and has not seen end. */
  private val live = HashSet<String>()

  /** The cards whose result this run of the app took for a message that the agent does not have yet. */
  private val waiting = HashSet<String>()

  private fun find(threadId: String, key: String): TranscriptItem.RunYourself? =
    store.get(threadId)?.let { store.transcript(threadId).firstOrNull { it.key == key } as? TranscriptItem.RunYourself }

  /**
   * Offers [command] to the user of the thread [threadId], to run in [folder]; [why] is one line. The key of the
   * card, or null when none is offered: no such thread, or a command that cannot be shown whole ([runnableCommand]).
   * Nothing runs.
   */
  fun offer(threadId: String, command: String, folder: String, why: String): String? = synchronized(lock) {
    val shown = runnableCommand(command) ?: return null
    if (store.get(threadId) == null) return null
    val number = store.transcript(threadId).count { it is TranscriptItem.RunYourself } + 1
    val key = "run-yourself-$number"
    store.append(threadId, TranscriptItem.RunYourself(key, shown, folder, j3.ui.chat.plain(why, 200, oneLine = true)))
    key
  }

  /**
   * The hook for a step that was refused: a card is offered only for what the agent may never run
   * ([offersRunYourself]). No rule of j3 calls this yet: `never` rules come with phase 11.
   */
  fun offerRefused(threadId: String, refusal: Refusal, command: String, folder: String, why: String): String? =
    if (offersRunYourself(refusal)) offer(threadId, command, folder, why) else null

  /** [event] for the card [key] of [threadId], at [now]. True when the card changed: only then what the event stands for may be done. */
  fun apply(threadId: String, key: String, event: RunEvent, now: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
    val item = find(threadId, key) ?: return false
    val before = runState(item)
    val after = next(before, event, RunYourself.Offered(item.command, item.folder, item.why))
    if (after == before) return false
    val id = "$threadId/$key"
    if (after is RunYourself.Running || after is RunYourself.Stopping) live += id else live -= id
    waiting -= id
    store.append(threadId, withState(item, after, now))
    true
  }

  /**
   * `Send result`, pressed on the card [key] of [threadId] while it showed the result of the run with the number
   * [run]. The result is read and the card is marked as sent in this one step: what is returned is what was marked,
   * and it is for the caller to send. Null, with nothing changed, when the card has no result, or has the result of
   * another run by now: then nothing is sent, and the card shows what it has.
   */
  fun takeForSend(threadId: String, key: String, run: Int): RunResult? = synchronized(lock) {
    val item = find(threadId, key) ?: return null
    val ended = runState(item) as? RunYourself.Ended ?: return null
    if (item.run != run) return null
    live -= "$threadId/$key"
    // Kept as waiting, not as sent: the message may sit in a queue that is in memory only ([handedToAgent], [settleStale]).
    waiting += "$threadId/$key"
    store.append(threadId, item.copy(phase = QUEUED))
    val result = RunResult(item.command, item.folder, ended.exit, ended.tail, item.run)
    result
  }

  /**
   * The waiting message that carried the result of the run [run] of the card [card] left the queue of [threadId] by
   * the user's hand, unsent. The message names its card and its run itself ([RunRef]): no text is compared. When
   * that card is marked as sent, with that run, it has its result again. True when it did. A card that ran again,
   * or that is not marked as sent, is left as it is.
   */
  fun leftQueue(threadId: String, card: String, run: Int): Boolean = synchronized(lock) {
    val item = find(threadId, card) ?: return false
    if (runState(item) != RunYourself.Sent || item.run != run) return false
    apply(threadId, card, RunEvent.NotSent(item.exit, item.tail))
  }

  /**
   * The message that carries the result of the run [run] of the card [card] was handed to the agent: from here on
   * the card is sent for good. Until then it is kept as waiting ([QUEUED]), which is shown as sent. True when it changed.
   */
  fun handedToAgent(threadId: String, card: String, run: Int): Boolean = synchronized(lock) {
    val item = find(threadId, card) ?: return false
    if (item.phase != QUEUED || item.run != run) return false
    waiting -= "$threadId/$card"
    store.append(threadId, item.copy(phase = SENT))
    // Written down now, not with the next line of the conversation: an app that stops right after does not offer the result again.
    store.flush(threadId)
    true
  }

  /**
   * The cards of [threadId] that say they run, and that this run of the app did not start: each has ended, with an
   * exit nobody knows. And those whose result waited to be sent in a run of the app before this one: each has its result again.
   */
  fun settleStale(threadId: String) = synchronized(lock) {
    if (store.get(threadId) == null) return
    for (item in store.transcript(threadId)) {
      if (item is TranscriptItem.RunYourself && runState(item).let { it is RunYourself.Running || it is RunYourself.Stopping } && "$threadId/${item.key}" !in live) {
        store.append(threadId, withState(item, RunYourself.Ended(null, ""), 0))
      }
      // A result whose message waited in a queue of a run of the app before this one: the queue is gone, the
      // message was never sent, and the card has its result again, as it was.
      if (item is TranscriptItem.RunYourself && item.phase == QUEUED && "$threadId/${item.key}" !in waiting) store.append(threadId, item.copy(phase = ENDED))
    }
  }

  companion object {
    private val made = java.util.WeakHashMap<ThreadStore, RunYourselfCards>()

    /** The cards of [store]: one for a store, so that every change of a card goes one way. */
    fun of(store: ThreadStore): RunYourselfCards = synchronized(made) { made.getOrPut(store) { RunYourselfCards(store) } }
  }
}
