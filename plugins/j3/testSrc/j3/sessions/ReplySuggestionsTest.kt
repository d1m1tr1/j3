package j3.sessions

import j3.threads.TurnOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The suggestions of one reply have one owner: what comes for another one, or too late, is dropped (#91). */
class ReplySuggestionsTest {
  private val scope = CoroutineScope(Dispatchers.Unconfined + Job())

  @AfterEach
  fun after() = scope.cancel()

  /** The waits that were begun, each over when it is completed. */
  private val waits = ArrayList<Pair<Long, CompletableDeferred<Unit>>>()
  private val replies = ReplySuggestions(scope, wait = { ms -> CompletableDeferred<Unit>().also { waits += ms to it }.await() })
  private val now get() = replies.now.value
  private fun reply(number: Long, outcome: TurnOutcome = TurnOutcome.DONE, reason: String? = "end_turn", byUser: Boolean = true, ownThread: Boolean = true, plans: Boolean = false) =
    EndedReply(number, "claude", outcome, reason, byUser, ownThread, plans)

  @Test
  fun `the table - what may be suggested after which reply`() {
    val none = OfferRules(agent = false, request = false, FixedSentences.NONE)
    val fixed = OfferRules(agent = false, request = false, FixedSentences.ALL)
    val all = OfferRules(agent = true, request = true, FixedSentences.ALL)
    val table = listOf(
      reply(1) to all,
      reply(1, reason = null) to all,
      reply(1, reason = "refusal") to none,
      reply(1, reason = "max_tokens") to none,
      reply(1, reason = "max_turn_requests") to none,
      reply(1, TurnOutcome.STOPPED, "cancelled") to fixed,
      reply(1, TurnOutcome.FAILED, null) to fixed,
      reply(1, TurnOutcome.LIMITED, null) to fixed,
      reply(1, byUser = false) to fixed,
      reply(1, ownThread = false) to fixed,
      reply(1, plans = true) to OfferRules(agent = true, request = false, FixedSentences.PLAN),
      // What blocks goes before what allows.
      reply(1, reason = "refusal", plans = true, byUser = false) to none,
      reply(1, TurnOutcome.STOPPED, "cancelled", plans = true) to fixed,
      reply(1, byUser = false, plans = true) to fixed,
    )
    for ((reply, rules) in table) assertEquals(rules, offerRules(reply), "$reply")
  }

  @Test
  fun `the box waits five seconds for the agent's own, and no longer than its answer`() {
    replies.ended(reply(1), asked = true)
    assertEquals(true, now?.waits)
    assertEquals(5_000L, waits.single().first)
    waits.single().second.complete(Unit)
    assertEquals(ReplyOffers(reply(1)), now)
    // One that comes later is still for this reply.
    replies.proposed(listOf("Run the tests"))
    assertEquals(ReplyOffers(reply(1), listOf("Run the tests")), now)
    replies.begun()
    replies.ended(reply(2), asked = true)
    replies.proposed(emptyList())
    assertEquals(ReplyOffers(reply(2)), now)
    // The wait of the reply before says nothing about this one.
    replies.begun()
    replies.ended(reply(3), asked = true)
    waits[1].second.complete(Unit)
    assertEquals(true, now?.waits)
  }

  @Test
  fun `nobody waits for an agent that was not asked, nor after a Stop`() {
    replies.ended(reply(1))
    assertEquals(false, now?.waits)
    replies.ended(reply(2, TurnOutcome.STOPPED, "cancelled"), asked = true, requests = true)
    assertEquals(false, now?.waits)
    replies.proposed(listOf("Run the tests"))
    assertEquals(emptyList<String>(), now?.texts)
    assertEquals(0, waits.size)
  }

  @Test
  fun `what the agent proposes at the end of its turn is there with the reply, and each list replaces the one before`() {
    replies.proposed(listOf("One"))
    replies.proposed(listOf("Two", "Three", "Four", "Five"))
    replies.ended(reply(1), asked = true)
    assertEquals(ReplyOffers(reply(1), listOf("Two", "Three", "Four")), now)
    replies.proposed(listOf("Six"))
    assertEquals(listOf("Six"), now?.texts)
    replies.proposed(emptyList())
    assertEquals(emptyList<String>(), now?.texts)
    // One of before the turn is of another reply.
    replies.begun()
    replies.proposed(listOf("Late"))
    replies.begun()
    replies.ended(reply(2))
    assertEquals(emptyList<String>(), now?.texts)
  }

  @Test
  fun `once the thread moves on, or the user is done, nothing brings a suggestion back`() {
    replies.ended(reply(1), asked = true, requests = true)
    replies.dismissed(1)
    assertEquals(ReplyOffers(reply(1), over = true), now)
    waits.single().second.complete(Unit)
    replies.proposed(listOf("Run the tests"))
    replies.answered(1, "Run the tests")
    assertEquals(ReplyOffers(reply(1), over = true), now)
    replies.begun()
    replies.answered(1, "Run the tests")
    assertEquals(null, now)
    replies.ended(reply(2), requests = true)
    replies.answered(1, "Run the tests")
    replies.dismissed(1)
    assertEquals(ReplyOffers(reply(2), waits = true), now)
  }

  @Test
  fun `a message that waits at the end of the turn blocks them, and taking it out does not bring them back`() {
    replies.ended(reply(1), asked = true, requests = true, blocked = true)
    assertEquals(null, now)
    replies.answered(1, "Run the tests")
    assertEquals(null, now)
  }

  @Test
  fun `an answer that stands there stays, and the agent's own goes behind it`() {
    replies.ended(reply(1), asked = true, requests = true)
    replies.answered(1, "Run the tests")
    // It is there at once, though the agent can still say something.
    assertEquals(ReplyOffers(reply(1), listOf("Run the tests"), waits = true), now)
    replies.proposed(listOf("Commit it", "run the tests"))
    assertEquals(ReplyOffers(reply(1), listOf("Run the tests", "Commit it")), now)
    // The agent withdraws its own, and no other.
    replies.proposed(emptyList())
    assertEquals(listOf("Run the tests"), now?.texts)
  }

  @Test
  fun `the agent's own that comes first ends the request, and its answer is dropped`() {
    replies.ended(reply(1), asked = true, requests = true)
    assertEquals(true, replies.expects(1))
    replies.proposed(emptyList())
    assertEquals(true, replies.expects(1))
    replies.proposed(listOf("Commit it"))
    assertEquals(false, replies.expects(1))
    replies.answered(1, "Run the tests")
    assertEquals(ReplyOffers(reply(1), listOf("Commit it")), now)
    // An answer that is none, and one too many.
    replies.begun()
    replies.ended(reply(2), requests = true)
    replies.answered(2, null)
    assertEquals(ReplyOffers(reply(2)), now)
    replies.answered(2, "Twice")
    assertEquals(ReplyOffers(reply(2)), now)
  }

  @Test
  fun `Codex on 41b9fcb04dd2 - a list that was read late is not for the next reply`() {
    var current = true
    replies.ended(reply(1))
    replies.begun()
    // Read in the moment between the start of the turn and its message going to the agent.
    replies.proposed(listOf("Of the reply before")) { current }
    current = false
    replies.ended(reply(2))
    assertEquals(emptyList<String>(), now?.texts)
    replies.proposed(listOf("Late")) { current }
    assertEquals(emptyList<String>(), now?.texts)
  }
}
