package j3.sessions

import j3.threads.TurnOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * A reply of the agent that has ended, for what can be suggested after it. [number] is [ThreadSession.offers] at that moment:
 * no other reply has it, and once the thread has moved on it is no longer the number of now. Kept in memory only: a thread
 * that was read from the disk has none.
 */
data class EndedReply(
  val number: Long, val agentId: String, val outcome: TurnOutcome,
  /** The agent's own word for the end of the turn; null when it gave none. */
  val reason: String? = null,
  /** The user began the turn. Else another thread, a note, a scheduled message or the agent itself. */
  val byUser: Boolean = true,
  /** The thread is a review, or the agent of another thread started it. */
  val ownThread: Boolean = true,
  /** The thread plans. */
  val plans: Boolean = false,
  /** The folder that the thread worked in. In another one the suggestions are over. */
  val folder: String = "",
)

/** Which of j3's fixed sentences may stand in the box. */
enum class FixedSentences { NONE, PLAN, ALL }

/** What may be suggested after a reply: the agent's own ([agent]), one that j3 asks for ([request]), and j3's [fixed] sentences. */
data class OfferRules(val agent: Boolean, val request: Boolean, val fixed: FixedSentences)

/** The table of the spec, "When there is none". A turn that runs, a card and a message in the queue are not here: with them there is no reply to suggest after. */
fun offerRules(reply: EndedReply): OfferRules = when {
  // Refused, or cut off at a length: the agent has nothing to go on from, and neither has j3.
  reply.outcome == TurnOutcome.DONE && reply.reason != null && reply.reason != "end_turn" -> OfferRules(agent = false, request = false, FixedSentences.NONE)
  reply.outcome != TurnOutcome.DONE || !reply.byUser || !reply.ownThread -> OfferRules(agent = false, request = false, FixedSentences.ALL)
  reply.plans -> OfferRules(agent = true, request = false, FixedSentences.PLAN)
  else -> OfferRules(agent = true, request = true, FixedSentences.ALL)
}

/**
 * What the agent or a request of j3's proposes after [reply]. While it [waits], one can still come and the box shows nothing
 * yet. [over]: the user is done with the suggestions of this reply, in every window.
 */
data class ReplyOffers(val reply: EndedReply, val texts: List<String> = emptyList(), val waits: Boolean = false, val over: Boolean = false) {
  val rules: OfferRules get() = offerRules(reply)
}

/**
 * The suggestions that belong to the last reply of one thread, whoever makes them. It holds the reply from its end until
 * the thread moves on ([begun]); what comes for another one is dropped. Every step is one under its lock.
 */
class ReplySuggestions(
  private val scope: CoroutineScope,
  /** How long the box waits for the agent's own, for an agent that was asked for them. */
  internal val waitMs: Long = 5_000,
  /** A seam for tests: the clock of the wait. */
  private val wait: suspend (Long) -> Unit = { delay(it) },
) {
  private val lock = Any()
  private val _now = MutableStateFlow<ReplyOffers?>(null)

  /** Null while there is nothing to suggest after. */
  val now: StateFlow<ReplyOffers?> = _now

  /** What the agent proposed before the end of the turn was written here. */
  private var early: j3.agents.Proposal? = null
  /** The agent's own, and the answer of the request: that one stays where it stands when it came first. */
  private var own: List<String> = emptyList()
  private var answer: String? = null
  private var answerFirst = false
  private var agentWait = false
  private var requestWait = false
  private var clock: Job? = null

  /** The thread moved on: a turn, a card, a message in the queue, another agent. What was proposed is over for good. */
  fun begun(): Unit = synchronized(lock) {
    clear()
    early = null
  }

  /**
   * [reply] ended. [asked]: its agent was asked for suggestions of its own. [requests]: j3 makes a request of its own, and says
   * with [answered] how it ended. [blocked]: a message waits, so nothing is suggested, also not once it is gone.
   */
  fun ended(reply: EndedReply, asked: Boolean = false, requests: Boolean = false, blocked: Boolean = false): Unit = synchronized(lock) {
    clear()
    // One of the reply before can arrive here late: it is not for this one.
    val came = early?.takeIf { it.current() }?.texts
    early = null
    if (blocked) return
    val rules = offerRules(reply)
    val texts = came?.takeIf { rules.agent }.orEmpty().take(SUGGESTIONS_KEPT)
    // One that came with the reply is the answer, also when it is empty.
    agentWait = asked && rules.agent && came == null
    requestWait = requests && rules.request && texts.isEmpty()
    own = texts
    _now.value = ReplyOffers(reply, texts, waits = agentWait || requestWait)
    if (agentWait) clock = scope.launch {
      wait(waitMs)
      synchronized(lock) {
        if (_now.value?.reply?.number != reply.number) return@launch
        agentWait = false
        publish()
      }
    }
  }

  /**
   * The agent proposes [texts], which passed the checks, in place of what it proposed before; none withdraws it. A request
   * that has not answered yet is not needed any more.
   */
  fun proposed(texts: List<String>, current: () -> Boolean = { true }): Unit = synchronized(lock) {
    if (!current()) return
    val now = _now.value
    if (now == null) {
      early = j3.agents.Proposal(texts, current)
      return
    }
    if (!now.rules.agent || now.over) return
    agentWait = false
    own = texts
    if (texts.isNotEmpty()) requestWait = false
    publish()
  }

  /** The request of j3's after the reply [number] ended with [text], or with none. One that comes for another reply is dropped. */
  fun answered(number: Long, text: String?): Unit = synchronized(lock) {
    val now = _now.value ?: return
    if (now.reply.number != number || !requestWait) return
    requestWait = false
    answer = text
    answerFirst = own.isEmpty()
    publish()
  }

  /** Whether the answer of a request for the reply [number] is still waited for. */
  fun expects(number: Long): Boolean = synchronized(lock) { requestWait && _now.value?.reply?.number == number }

  /** The user is done with the suggestions of the reply [number]: Esc, a word of their own, a file. */
  fun dismissed(number: Long): Unit = synchronized(lock) {
    val now = _now.value ?: return
    if (now.reply.number != number || now.over) return
    clock?.cancel()
    agentWait = false
    requestWait = false
    _now.value = ReplyOffers(now.reply, over = true)
  }

  private fun publish() {
    val now = _now.value ?: return
    if (now.over) return
    if (!agentWait) clock?.cancel()
    val made = listOfNotNull(answer)
    val texts = (if (answerFirst) made + own else own + made).distinctBy { it.lowercase() }.take(SUGGESTIONS_KEPT)
    _now.value = now.copy(texts = texts, waits = agentWait || requestWait)
  }

  private fun clear() {
    clock?.cancel()
    clock = null
    agentWait = false
    requestWait = false
    own = emptyList()
    answer = null
    answerFirst = false
    _now.value = null
  }
}

/** The most suggestions that are kept for one reply. */
const val SUGGESTIONS_KEPT = 3
