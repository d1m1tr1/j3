package j3.sessions

import j3.threads.TranscriptItem

/** Where an offered answer stands, as it is kept with the thread: offered, put into the message box, or dismissed. */
const val OFFER_OFFERED = "offered"
const val OFFER_USED = "used"
const val OFFER_DISMISSED = "dismissed"

/**
 * What the agent answered in turn [turn] of [items] (the turn of the message `t<turn>-u`): the last thing it said
 * in that turn that is not blank, as it wrote it. Null when it said nothing: then there is no answer to offer.
 */
fun answerOfTurn(items: List<TranscriptItem>, turn: Int): String? = ofTurn(items, turn).lastOrNull { it is TranscriptItem.AgentMessage && it.text.isNotBlank() }?.let { (it as TranscriptItem.AgentMessage).text }

/**
 * The items of the turn whose message has the key `t<turn>-u`, that message first, up to the message that starts
 * the next turn. A turn is found by the key of its message and not by counting: after a turn was cut away, the
 * number a turn has is no longer its place among the turns that are shown. Empty when the message is not there.
 */
private fun ofTurn(items: List<TranscriptItem>, turn: Int): List<TranscriptItem> {
  val from = items.indexOfFirst { it.key == "t$turn-u" && it is TranscriptItem.UserMessage }
  if (from < 0) return emptyList()
  val next = (from + 1 until items.size).firstOrNull { (items[it] as? TranscriptItem.UserMessage)?.steer == false } ?: items.size
  return items.subList(from, next)
}

/** The questions of other threads that went with the messages of turn [turn] of [items]: the quoted blocks that asked for an answer. */
fun asksOfTurn(items: List<TranscriptItem>, turn: Int): List<QuoteRef> =
  ofTurn(items, turn).filterIsInstance<TranscriptItem.UserMessage>().flatMap { message -> message.quotes.filter { it.ask } }.distinctBy { it.id }

/** The key of the offer for the question [quoteId]: one question has one offer, whatever is done with it. */
fun offerKey(quoteId: String): String = "offer-$quoteId"

/**
 * The offer that the thread which asked is given when the turn [turn] of the thread [answeredBy], called
 * [answeredTitle], has ended: its [answer], for the question [ask], which that thread asked when it was called
 * `ask.title`. The answer is kept bounded ([QUOTE_MAX_CHARS]).
 */
fun answerOffer(ask: QuoteRef, answeredBy: String, answeredTitle: String, turn: Int, answer: String, project: String? = null): TranscriptItem.AnswerOffer =
  TranscriptItem.AnswerOffer(offerKey(ask.id), answeredBy, answeredTitle, turn, if (answer.length <= QUOTE_MAX_CHARS) answer else answer.take(QUOTE_MAX_CHARS - 1).dropLastWhile { it.isHighSurrogate() } + "…", ask.title,
                             project = project)

/** The line of an offer, as the board `SendToThread` draws it: `“Tidy routes” answered your question from “Fix paste”`, and dim after it ` · turn 9`. */
fun offerWords(offer: TranscriptItem.AnswerOffer): Pair<String, String> =
  "“${offer.fromTitle.lineSequence().firstOrNull().orEmpty().trim()}” answered your question from “${offer.askedAs.lineSequence().firstOrNull().orEmpty().trim()}”" to
    if (offer.turn > 0) " · turn ${offer.turn}" else ""

/** What stands under the buttons of an offer. */
fun offerNote(offer: TranscriptItem.AnswerOffer): String =
  "Puts the answer into the message box of “${offer.askedAs.lineSequence().firstOrNull().orEmpty().trim()}” as a quoted block. You send it there."

/** What an offer that is no longer open says, in one line; null while it is offered. */
fun offerOutcome(offer: TranscriptItem.AnswerOffer): String? {
  val (words, turn) = offerWords(offer)
  return when (offer.state) {
    OFFER_USED -> "$words$turn · put into the message box"
    OFFER_DISMISSED -> "$words$turn · dismissed"
    else -> null
  }
}

/** The quoted block that `Send answer back` puts into the box of the thread that asked. */
fun answerQuote(offer: TranscriptItem.AnswerOffer, project: String? = null): ThreadQuote =
  ThreadQuote("answer-${offer.key}", offer.fromThread, offer.fromTitle, offer.turn, offer.answer, fromProject = project)

/** What the card of an offer says when its use could not be written. */
const val OFFER_NOT_SAVED = "Could not be saved; try again"

/** How a press on an offer ended. */
enum class OfferSettled { DONE, NOT_OPEN, BOX_FULL, NOT_SAVED }

private val offerLock = Any()

/**
 * `Send answer back` ([used]) or `Dismiss` for the offer [key] of the thread [threadId]: with [used] its answer is
 * put into that thread's message box in [quotes] as a quoted block, unsent; either way the offer is over. Only an
 * offer that is still open is settled, and only once; false otherwise, and when the box takes no more blocks.
 * Writes the thread's log: not for the UI thread.
 */
fun settleOffer(store: j3.threads.ThreadStore, quotes: ThreadQuotes, threadId: String, key: String, used: Boolean): Boolean =
  settleOfferSaid(store, quotes, threadId, key, used) == OfferSettled.DONE

/**
 * [settleOffer], with how it ended. An offer is used only when its block is in the box and its use is on the disk:
 * the use is written and shown in one step ([j3.threads.ThreadStore.appendFlushed]), and the block is put into the
 * box in one step with that ([ThreadQuotes.addWhen]). When it is not written ([OfferSettled.NOT_SAVED]) the offer
 * is open as it was, in memory as on the disk, its block was in no box, and nothing of it is written later: the
 * user presses again.
 */
fun settleOfferSaid(store: j3.threads.ThreadStore, quotes: ThreadQuotes, threadId: String, key: String, used: Boolean): OfferSettled = synchronized(offerLock) {
  val offer = store.transcript(threadId).firstOrNull { it.key == key } as? TranscriptItem.AnswerOffer ?: return OfferSettled.NOT_OPEN
  if (offer.state != OFFER_OFFERED) return OfferSettled.NOT_OPEN
  val settled = offer.copy(state = if (used) OFFER_USED else OFFER_DISMISSED)
  // Written and shown in one step, or neither: an offer that was settled is not open again after the app went down,
  // and one whose settling was not written is open as it was, for whoever reads the thread, with nothing of it left to be written.
  fun written(): Boolean = try { store.appendFlushed(threadId, settled) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false }
  if (!used) return if (written()) OfferSettled.DONE else OfferSettled.NOT_SAVED
  // The answer is of the project of the thread that gave it, as the offer says; for an offer that does not say, of
  // that thread as it is now, and of none when it is gone. Never of the thread that receives it: that would make any
  // answer this thread's own. Asked again when the block is sent.
  val block = answerQuote(offer, offer.project ?: store.get(offer.fromThread)?.projectPath)
  // The block is in the box only once the use is written, and no message can take it before.
  when (quotes.addWhen(threadId, block, ::written)) {
    null -> OfferSettled.BOX_FULL
    false -> OfferSettled.NOT_SAVED
    else -> OfferSettled.DONE
  }
}

/**
 * The questions [items] (the transcript of a thread) was asked with its messages and has not answered: each once, in
 * the order they came, without those whose asking thread was offered an answer already ([offered]).
 */
fun unansweredAsks(items: List<TranscriptItem>, offered: (QuoteRef) -> Boolean): List<QuoteRef> =
  items.asSequence().filterIsInstance<TranscriptItem.UserMessage>().flatMap { it.quotes.asSequence() }.filter { it.ask }
    .distinctBy { it.id }.filterNot(offered).toList()

/** What a thread that asked another one is told when that one was deleted before it answered. */
fun askedGoneNotice(title: String): String =
  "\"${title.replace(Regex("\\s+"), " ").trim().take(120).ifEmpty { "thread" }}\" is no longer there."

/**
 * [delete], which removes a thread from [store], made to tell every thread that asked it a question it did not answer
 * ([unansweredAsks]) that it is gone ([askedGoneNotice]), once the deletion went through. A deletion that fails tells
 * nobody. Nothing is sent to an agent: a line in the asking thread, that is all.
 */
fun tellingAskers(store: j3.threads.ThreadStore, delete: (String) -> Unit): (String) -> Unit = { id ->
  val gone = store.get(id)
  val title = gone?.title.orEmpty()
  val asks = try {
    unansweredAsks(store.transcript(id)) { ask ->
      // Each asker on its own: one whose conversation cannot be read is told, as one that was not answered is.
      try { store.transcript(ask.fromThread).any { it.key == offerKey(ask.id) } }
      catch (e: kotlinx.coroutines.CancellationException) { throw e }
      catch (_: Exception) { false }
    }
  }
  catch (e: kotlinx.coroutines.CancellationException) { throw e }
  catch (_: Exception) { emptyList() }
  delete(id)
  for (ask in asks) {
    val asker = store.get(ask.fromThread) ?: continue
    // Only a thread of the same project hears of it, as only such a thread is offered an answer.
    if (ask.fromThread == id || gone == null || !ofSameProject(gone.projectPath, asker.projectPath)) continue
    try {
      store.append(ask.fromThread, TranscriptItem.Notice("gone-${ask.id}", askedGoneNotice(title), isError = false))
      store.flush(ask.fromThread)
    }
    catch (e: kotlinx.coroutines.CancellationException) { throw e }
    catch (_: Exception) {}
  }
}
