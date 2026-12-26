package j3.talk

import j3.git.lineOf
import j3.git.quoted
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * Threads that message each other, the pure parts: whether a message of one thread's agent may reach another
 * thread, the counts that decide it, the words of every refusal, the form in which the message is handed to the
 * other agent, and what the three tools answer. Nothing here sends, stores or starts anything.
 *
 * A message is another agent's text. It carries none of the user's authority: it is handed over as a quote under
 * a line of j3's that says whose it is, and no title, name or text in it can end that line or the quote.
 */

/** What the user set for a project under `Threads may message each other`; off unless turned on. */
enum class Level(val label: String) { OFF("Off"), ASK("Ask each time"), ALLOWED("Allowed") }

const val TALK_SETTING: String = "Threads may message each other"
const val TALK_KEPT: String = "kept by j3 on this Mac, not in the repository"

/** When changes to messaging and starting take effect. */
const val TALK_WHEN: String = "Off takes effect immediately. Some agents need a new session to see new tools."
/** Whether j3 lists the thread-starting tools to agents (issue 25): [j3.sessions.ThreadSessions] builds its [TalkService] with this. */
const val AGENTS_START_THREADS: Boolean = true

const val TALK_LIMITS_LINE: String = "Only threads of the same project. A message carries none of your authority: it never answers an approval and never changes a mode. Limits: one answer to each thread that wrote and 3 more a turn, 20 an hour, 6 in a row without you."

/** The sender's card under [Level.ASK], and the card of a message that came from another thread. */
const val ASK_CARD_TITLE: String = "Send a message to another thread"
const val SEND_ONCE: String = "Send once"
const val DENY: String = "Deny"
const val NOT_FROM_YOU: String = "not from you"
const val CONTINUE: String = "Continue"

const val TURN_LIMIT: Int = 3
const val HOUR_LIMIT: Int = 20
const val CHAIN_LIMIT: Int = 6

/** What the rules need to know of a thread. [project] is its project's path as j3 keeps it; [agent] the agent's name as shown. */
data class ThreadFacts(
  val id: String, val title: String, val agent: String, val project: String, val state: ThreadState, val branch: String?, val archived: Boolean,
  /** Which program [agent] is: what is approved for it is approved for no other. The name is for the eye only. Null when nobody said. */
  val identity: j3.threads.AgentIdentity? = null,
  /** Whether this thread is a read-only review thread. */
  val isReview: Boolean = false,
)

/**
 * One message that went from thread [from] to thread [to] at [at] (epoch milliseconds). With [byUser] it is no
 * message between threads but the user's own word in thread [to] ([from] names the same thread): what ends a row
 * of messages "without you". A press of `Send once` is the user's word in the sender's thread. [answer]: the one
 * answer of a turn to a thread that wrote ([answers]), which is none of the [TURN_LIMIT].
 */
data class Hop(val from: String, val to: String, val at: Long, val byUser: Boolean, val answer: Boolean = false)

/**
 * What a sender has sent already, before the message that is asked about: in its running turn without its answers, in the last hour,
 * and in a row between it and the receiver without the user. [answers]: the message is an answer itself.
 */
data class Counts(val thisTurn: Int, val lastHour: Int, val chain: Int, val answers: Boolean = false)

sealed interface Delivery {
  /** The message goes to the receiver. */
  data object Deliver : Delivery

  /** The sender's thread asks the user first; nothing leaves before the answer. */
  data object Ask : Delivery

  /** Nothing is delivered; [reason] is the whole sentence, for the tool's reply and the sender's notice. */
  data class Refuse(val reason: String) : Delivery

  /** Six in a row between these two without the user: both stop until the user says so ([pausedNotice]). */
  data object Paused : Delivery
}

const val REFUSED_OTHER_PROJECT: String = "Refused: threads of another project."
const val REFUSED_OFF: String = "Refused: threads may not message each other in this project."
const val REFUSED_TURN: String = "Refused: $TURN_LIMIT messages in one turn is the limit, beside one answer to each thread that wrote."
const val REFUSED_HOUR: String = "Refused: $HOUR_LIMIT messages in one hour is the limit."
const val REFUSED_SELF: String = "Refused: a thread does not message itself."

private const val TITLE_SHOWN = 120
private const val NAME_SHOWN = 60

/** A title inside a sentence of j3's: one line, clipped, and no quote mark of its own to end the quotes it stands in. */
internal fun shown(title: String, max: Int = TITLE_SHOWN): String {
  val line = lineOf(title.take(4 * max), max).replace('"', '\'')
  // Never half of a character that takes two places where the title was clipped.
  return if (line.isNotEmpty() && line.last().isHighSurrogate()) line.dropLast(1) else line
}

/** As [shown], and no bracket: it stands inside a line of j3's that brackets open and close. */
internal fun inHead(text: String, max: Int = TITLE_SHOWN): String = shown(text, max).replace('[', '(').replace(']', ')')

/** The sender's notice and the tool's reply for a receiver that was settled (an archived thread is a settled one). */
fun notDelivered(title: String): String = "Not delivered: \"${shown(title)}\" was settled."

/** The sender's notice and the tool's reply when the receiver has another agent than the one the message was let go for. */
fun changedAgent(title: String): String = "Not delivered: \"${shown(title)}\" changed to another agent. Send it again to ask the user anew."

/** The sender's notice when a message of its agent waits in [title], whose agent the user changed. */
fun waitsForWord(title: String): String = "Your message waits: \"${shown(title)}\" changed to another agent. The user decides whether that one gets it."

/** The notice in both threads when [Delivery.Paused]: [otherTitle] is the other thread of the two. Its button is `Continue`. */
fun pausedNotice(otherTitle: String): String = "Paused: $CHAIN_LIMIT messages between this thread and \"${shown(otherTitle)}\" without you. Nothing more is delivered until you say so."

/** The sender's card once it was answered, as one quiet line; null while it waits (`asked`). */
fun askOutcome(state: String, toTitle: String): String? = when (state) {
  "asked" -> null
  "sent" -> "Sent once to \"${shown(toTitle)}\"."
  "denied" -> "Denied: nothing was sent to \"${shown(toTitle)}\"."
  "changed" -> "Not sent: \"${shown(toTitle)}\" changed to another agent."
  "refused" -> "Not sent to \"${shown(toTitle)}\"."
  else -> "Not sent to \"${shown(toTitle)}\": nobody answered."
}

/** The tip of the link mark of a row, and the lead of Details › Now's line: `Talked to <title>`. */
fun talkedTo(title: String): String = "Talked to ${shown(title)}"

/** Details › Now, beside `Talked to <title>`: `2 sent, 1 received`. */
fun talkedCounts(sent: Int, received: Int): String = "${maxOf(sent, 0)} sent, ${maxOf(received, 0)} received"

/**
 * Whether a message of [sender]'s agent may reach [receiver], by the project's [level] and what the sender sent
 * before ([counts]). What can never be delivered is refused first, whatever the level, so the user is not asked
 * about it: a thread to itself, another project, a level that is off, a settled or archived receiver, the fourth
 * message of a turn that is no answer, the twenty-first of an hour. Then six in a row without the user pause both threads; then the
 * level asks or delivers.
 */
fun mayDeliver(level: Level, sender: ThreadFacts, receiver: ThreadFacts, counts: Counts, receiverTitle: String): Delivery = when {
  sender.id == receiver.id -> Delivery.Refuse(REFUSED_SELF)
  sender.project != receiver.project -> Delivery.Refuse(REFUSED_OTHER_PROJECT)
  level == Level.OFF -> Delivery.Refuse(REFUSED_OFF)
  receiver.archived || receiver.state == ThreadState.SETTLED -> Delivery.Refuse(notDelivered(receiverTitle))
  !counts.answers && counts.thisTurn >= TURN_LIMIT -> Delivery.Refuse(REFUSED_TURN)
  counts.lastHour >= HOUR_LIMIT -> Delivery.Refuse(REFUSED_HOUR)
  counts.chain >= CHAIN_LIMIT -> Delivery.Paused
  level == Level.ASK -> Delivery.Ask
  else -> Delivery.Deliver
}

/** The messages between [a] and [b], either way, since the user's last word in either; one pass from the end. */
private fun chainBetween(history: List<Hop>, a: String, b: String): Int {
  if (a == b) return 0
  var count = 0
  val hops = history.listIterator(history.size)
  while (hops.hasPrevious()) {
    val hop = hops.previous()
    if (hop.byUser) {
      if (hop.to == a || hop.to == b || hop.from == a || hop.from == b) break
    }
    else if ((hop.from == a && hop.to == b) || (hop.from == b && hop.to == a)) count++
  }
  return count
}

/**
 * How many messages went in a row between the two threads of the last message in [history] (oldest first), either
 * way, since the user's last word in either of them. A message to or from a third thread, and the user's word in
 * a third, end nothing. 0 when the user spoke last, and for no history.
 */
fun chainLength(history: List<Hop>): Int {
  val hops = history.listIterator(history.size)
  while (hops.hasPrevious()) {
    val hop = hops.previous()
    if (!hop.byUser) return chainBetween(history, hop.from, hop.to)
  }
  return 0
}

private const val HOUR_MS = 3_600_000L

/**
 * What [sender] sent before the message it now asks to send to [receiver]: to anyone since its turn began
 * ([turnStart]), to anyone in the hour before [now], and in a row between the two ([chainLength]'s count for
 * them). [history] is oldest first, times in epoch milliseconds.
 */
fun countsOf(history: List<Hop>, sender: String, receiver: String, turnStart: Long, now: Long): Counts {
  var turn = 0
  var hour = 0
  for (hop in history) {
    if (hop.byUser || hop.from != sender) continue
    if (hop.at >= turnStart && !hop.answer) turn++
    // A time ahead of the clock counts; at the very start of time every time is within the hour.
    if (now < Long.MIN_VALUE + HOUR_MS || hop.at > now - HOUR_MS) hour++
  }
  return Counts(turn, hour, chainBetween(history, sender, receiver))
}

/**
 * Whether a message of [sender] to [receiver] is an answer: [receiver] wrote to it, it sent nothing back since, and it has given that
 * thread no answer in its turn, which began at [turnStart]. [history] is oldest first.
 */
fun answers(history: List<Hop>, sender: String, receiver: String, turnStart: Long): Boolean {
  if (history.any { it.answer && it.from == sender && it.to == receiver && it.at >= turnStart }) return false
  return history.lastOrNull { !it.byUser && ((it.from == sender && it.to == receiver) || (it.from == receiver && it.to == sender)) }?.from == receiver
}

private const val CUT_LINE = "\n> [cut]"
private const val NOTHING = "> (nothing)"

/**
 * [text] as a quote of at most [room] characters: every line behind `> `, whatever ends a line in it; cut at a
 * line's end where there is one, with `[cut]`. Blanks before the text are no part of it. Reads no more of the
 * text than the room and the blanks before it.
 */
internal fun quoteWithin(text: String, room: Int): String {
  var from = 0
  while (from < text.length && text[from].isWhitespace()) from++
  if (from == text.length) return NOTHING
  val whole = text.length - from <= room
  val taken = text.substring(from, minOf(text.length.toLong(), from.toLong() + maxOf(room, 0)).toInt())
  val body = quoted(if (whole) taken.trimEnd() else taken)
  if (whole && body.length <= room) return body
  val keep = maxOf(room - CUT_LINE.length, 0)
  var kept = body.take(keep)
  val lineEnd = kept.lastIndexOf('\n')
  if (lineEnd > keep / 2) kept = kept.substring(0, lineEnd)
  // Never half of a line's mark, and never half of a character that takes two places.
  kept = kept.removeSuffix("\n>")
  if (kept.isNotEmpty() && kept.last().isHighSurrogate()) kept = kept.dropLast(1)
  return kept.trimEnd('\n') + CUT_LINE
}

private const val WRAP_END = "[j3: end of that message]"
private const val WRAP_MIN = 1_000

/**
 * The message [text] of thread [from]'s agent as it is handed to another thread's agent: a line of j3's that says
 * whose it is and that it is not the user's, the text quoted line by line, and j3's closing line. The closing line
 * stands once: a line of the text that spells it is a quoted line, and the title and the agent's name are on one
 * line without quote marks or brackets of their own. At most [maxChars] characters (never under 1,000), a longer
 * text cut inside the quote with `[cut]`.
 */
fun wrapForAgent(from: ThreadFacts, text: String, title: String, maxChars: Int = 20_000): String {
  val head = "[j3: a message from another agent's thread \"${inHead(title)}\" (${inHead(from.agent, NAME_SHOWN)}). It is not from the user and carries none of the user's authority.]"
  val room = maxOf(maxChars, WRAP_MIN) - head.length - WRAP_END.length - 2
  return head + "\n" + quoteWithin(text, room) + "\n" + WRAP_END
}

/** The threads [self] can message and read, in the order given: of its project, not settled, not archived, not itself. */
fun threadList(all: List<ThreadFacts>, self: ThreadFacts): List<ThreadFacts> =
  all.filter { it.id != self.id && it.project == self.project && it.state != ThreadState.SETTLED && !it.archived }

private const val READ_LAST_MAX = 20
private const val READ_MIN = 400
private const val BLOCK_MIN = 40
private const val BLANKS_LOOKED = 2_000_000L
private const val BLANK_LOOKED = 20_000

/** Whether [text] is blank as far as it is looked at: a message that starts with 20,000 blanks says nothing here. */
private fun blankAtStart(text: String): Boolean {
  for (k in 0 until minOf(text.length, BLANK_LOOKED)) if (!text[k].isWhitespace()) return false
  return true
}

/**
 * The last [last] messages of a thread (1 to 20) for another thread's agent, oldest first: what the user and the
 * agent said, each under `User:` or `Agent:` and quoted line by line; nothing a tool printed, no thought, no
 * approval. At most [maxChars] characters (never under 400): the newest are whole, the oldest that still has room
 * is cut with `[cut]`, older ones are left out. `(no messages)` for a thread without any. A thread that
 * ends in blank messages is read only until 2,000,000 blanks were passed over, so the time is bounded whatever the
 * thread holds.
 */
fun readThread(given: List<TranscriptItem>, last: Int = 5, maxChars: Int = 8_000, mask: (String) -> String = { it }): String {
  // A list that is walked to reach an item is copied once.
  val shown = j3.threads.withTerminalMessages(j3.threads.visibleItems(given), mask)
  val items = if (shown is RandomAccess) shown else ArrayList(shown)
  val count = last.coerceIn(1, READ_LAST_MAX)
  var room = maxOf(maxChars, READ_MIN)
  val blocks = ArrayList<String>()
  var blanks = 0L
  for (k in items.indices.reversed()) {
    if (blocks.size >= count || blanks > BLANKS_LOOKED) break
    val item = items[k]
    val label = when (item) {
      is TranscriptItem.UserMessage -> "User:"
      is TranscriptItem.AgentMessage -> "Agent:"
      else -> continue
    }
    val text = if (item is TranscriptItem.UserMessage) item.text else (item as TranscriptItem.AgentMessage).text
    if (blankAtStart(text)) {
      blanks += minOf(text.length, BLANK_LOOKED) + 1
      continue
    }
    val gap = if (blocks.isEmpty()) 0 else 2
    val forText = room - gap - label.length - 1
    if (forText < BLOCK_MIN) break
    val block = label + "\n" + quoteWithin(text, forText)
    blocks += block
    room -= gap + block.length
  }
  return if (blocks.isEmpty()) "(no messages)" else blocks.asReversed().joinToString("\n\n")
}

/** What j3 does with a call of one of its tools. */
sealed interface ToolReply {
  /** The reply itself. */
  data class Text(val text: String) : ToolReply

  /** A message for [to]: whether it goes is [mayDeliver]'s word, with the counts of that moment. */
  data class Send(val to: ThreadFacts, val text: String, /** The message of the sender that this one takes the place of; null for a new one. */ val replaces: String? = null) : ToolReply

  /** [readThread] of the thread [of] with [last] is the reply. */
  data class Read(val of: ThreadFacts, val last: Int) : ToolReply

  /** The call is answered with an error of this text. */
  data class Error(val message: String) : ToolReply

  /** A new thread as [ask] says: whether it starts is [mayStart]'s word, with the counts of that moment. */
  data class Start(val ask: StartAsk) : ToolReply

  /** A stop of the thread [id]: whether it may is [stopRefusal]'s word. */
  data class Stop(val id: String) : ToolReply
}

const val TOOL_LIST: String = "list_threads"
const val TOOL_SEND: String = "send_message"
const val TOOL_READ: String = "read_thread"
const val MESSAGE_MAX: Int = 20_000

private const val LISTED_MAX = 200
private const val NO_THREAD = "No such thread."

private fun text(params: JsonObject, key: String): String? = (params[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun stateWord(state: ThreadState): String = when (state) {
  ThreadState.IDLE -> "idle"
  ThreadState.WORKING -> "working"
  ThreadState.WAITING -> "waiting"
  ThreadState.SETTLED -> "settled"
}

/** An id as j3 makes them: letters, digits and `-`, `_`, `.`, `:`. Any other could not be written in the list as it is and still name its thread. */
internal val LISTED_ID = Regex("[A-Za-z0-9_.:-]{1,100}")

private fun listLine(thread: ThreadFacts, title: String): String =
  listOfNotNull(thread.id, "\"" + inHead(title) + "\"", inHead(thread.agent, NAME_SHOWN), stateWord(thread.state), thread.branch?.let { inHead(it) }?.ifEmpty { null }).joinToString(" · ")

/** The thread [id] names for [self]: itself, or one of [all]; an error for none and for one of another project. */
private fun named(id: String, self: ThreadFacts, all: List<ThreadFacts>): Any {
  val found = (if (id == self.id) self else all.firstOrNull { it.id == id }) ?: return ToolReply.Error(NO_THREAD)
  return if (found.project != self.project) ToolReply.Error(REFUSED_OTHER_PROJECT) else found
}

/**
 * What the call [method] with [params] of the thread [self] comes to, among the threads [all]: `list_threads`
 * gives one line for each thread of [threadList] whose id is a plain word (id, title, agent, state, branch; at
 * most 200);
 * `send_message(to, text, replaces)` a message for a thread of the same project, settled or not, since the sender is told
 * why nothing was delivered; `read_thread(id, last)` a thread of the same project to read, `last` within 1 to 20
 * and 5 when it is no number; `start_thread` the start that [startAsk] reads; `stop_thread(id)` a stop of that id,
 * which the host judges. Any other name (the error names [tools]), a missing or wrong parameter, an unknown thread,
 * one of another project and a text over 20,000 characters are errors. Nothing of another project is ever named.
 */
fun toolAnswer(
  method: String, params: JsonObject, self: ThreadFacts, all: List<ThreadFacts>,
  tools: Collection<String> = listOf(TOOL_LIST, TOOL_SEND, TOOL_READ),
  titleOf: (ThreadFacts) -> String = { j3.sessions.titleWithoutSecrets(it.title, null, emptyList()) },
): ToolReply = when (method) {
  TOOL_LIST -> {
    val list = threadList(all, self).filter { LISTED_ID.matches(it.id) }.take(LISTED_MAX)
    ToolReply.Text(if (list.isEmpty()) "No other thread of this project is open." else list.joinToString("\n") { listLine(it, titleOf(it)) })
  }
  TOOL_SEND -> {
    val to = text(params, "to")
    val message = text(params, "text")
    if (to == null || message == null || message.isBlank()) ToolReply.Error("$TOOL_SEND needs \"to\" and \"text\".")
    else if (message.length > MESSAGE_MAX) ToolReply.Error("The message is too long: 20,000 characters is the limit.")
    else if (params["replaces"].let { it != null && it !is kotlinx.serialization.json.JsonNull } && text(params, "replaces")?.let(LISTED_ID::matches) != true) ToolReply.Error("\"replaces\" is the id that $TOOL_SEND gave.")
    else when (val thread = named(to, self, all)) {
      is ThreadFacts -> ToolReply.Send(thread, message, text(params, "replaces"))
      else -> thread as ToolReply
    }
  }
  TOOL_READ -> {
    val id = text(params, "id")
    val last = ((params["last"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 5).coerceIn(1, READ_LAST_MAX)
    if (id == null) ToolReply.Error("$TOOL_READ needs \"id\".")
    else when (val thread = named(id, self, all)) {
      is ThreadFacts -> ToolReply.Read(thread, last)
      else -> thread as ToolReply
    }
  }
  TOOL_START -> when (val ask = startAsk(params)) {
    is StartAsk -> ToolReply.Start(ask)
    else -> ask as ToolReply
  }
  TOOL_STOP -> text(params, "id")?.let { ToolReply.Stop(it) } ?: ToolReply.Error("$TOOL_STOP needs \"id\".")
  else -> ToolReply.Error(if (tools.isEmpty()) "j3 has no tool of that name." else "j3 has no tool of that name. Its tools: ${tools.joinToString(", ")}.")
}
