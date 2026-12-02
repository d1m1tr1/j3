package j3.talk

import com.intellij.openapi.diagnostic.Logger
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/*
 * Threads that message each other, wired (plan phase 11 section 7c): the tool server's host over the thread store
 * and the sessions. A message of one thread's agent reaches another thread only as the rules of `Talk.kt` say, and
 * only as a message of that thread's: never as the user's, never as an answer to an approval, never as a mode.
 */

/** What a thread's session needs of the messaging tools. */
interface TalkLink {
  /**
   * The argv of the bridge a new session of [thread] is given, its socket open; null when the thread's project is
   * off, and when the socket cannot be made. Touches files: not for the UI thread.
   */
  fun toolsFor(thread: J3Thread): List<String>? = null

  /** The session of [threadId] ended: its socket closes, and a call still waiting in it delivers nothing. */
  fun ended(threadId: String) {}

  /** The user sent a message in [threadId]: a row of messages between it and another thread without the user ends. */
  fun userSpoke(threadId: String) {}

  /** The user stopped [threadId]'s turn: a card of it that waits for the user is withdrawn, and sends nothing. */
  fun stopped(threadId: String) {}

  companion object {
    val NONE: TalkLink = object : TalkLink {}
  }
}

/** How a message reaches the receiver's session. */
fun interface Deliverer {
  /**
   * Hands [text] of the thread [from] to the session of [to]: null when it takes none (settled, deleted, being
   * deleted), true when the message waits behind a running turn, false when it starts a turn now. [onDropped] is
   * called when a message that was taken never reaches the agent.
   */
  fun deliver(to: String, from: ThreadFacts, text: String, onDropped: () -> Unit): Boolean?
}

/** The tool's reply, and the line in the sender, for a message the receiver took at once. */
fun delivered(title: String): String = "Delivered to \"${oneLine(title)}\"."

/** The same for a message that waits behind the receiver's running turn. */
fun queued(title: String): String = "Delivered to \"${oneLine(title)}\": it is read when that thread's turn ends."

/** The sender's notice for a message that waited in a thread and was dropped there unread: the thread deleted, or the message removed. */
fun goneNotice(title: String): String = "Not delivered: the message was dropped before \"${oneLine(title)}\" read it."

const val REFUSED_SENDER_SETTLED: String = "Refused: this thread is settled."
const val NOT_ANSWERED: String = "Not sent: nobody answered."
const val DENIED: String = "Not sent: the user said no."

private fun oneLine(title: String): String = j3.git.lineOf(title.take(480), 120).replace('"', '\'')

/** The most hops kept in memory; the oldest go first. Six in a row are all that a pause needs to see. */
private const val HOPS_MAX = 2_000

/**
 * The messaging tools of every thread: the [ToolServer] in [home], the rules of [levels] per project, and the
 * record of what went from which thread to which ([Hop]s, in memory: an app restart starts the counts anew).
 * [agentName] names a thread's agent as it is shown. Not for the UI thread except [answerAsk] and [continueTalk].
 */
class TalkService(
  private val store: ThreadStore,
  private val home: Path,
  private val agentName: (agentId: String) -> String,
  private val deliverer: Deliverer,
  private val levels: (project: String) -> Level = { TalkStore().level(it) },
  /** How long the sender's card waits for the user under `Ask each time`. */
  private val askLimitMs: Long = 10 * 60_000L,
  private val clock: () -> Long = System::currentTimeMillis,
) : TalkHost, TalkLink, AutoCloseable {
  private val server = ToolServer(home, this)
  private val lock = Any()
  private val hops = ArrayList<Hop>()

  /** The cards that wait for the user, by key: completed with true for `Send once`, false for `Deny`. */
  private val asks = ConcurrentHashMap<String, Pair<String, CompletableFuture<Boolean>>>()

  /** The hops as they are now, oldest first. For tests. */
  internal fun hops(): List<Hop> = synchronized(lock) { hops.toList() }

  /**
   * The pairs of threads that are paused, until the user's word in either: kept apart from [hops], so that no
   * eviction of old hops lifts a pause.
   */
  private val paused = HashSet<Set<String>>()

  private fun record(hop: Hop) {
    hops += hop
    if (hop.byUser) paused.removeAll { hop.to in it }
    if (hops.size <= HOPS_MAX) return
    // Hops older than an hour go first: the hour's counts keep what they count.
    val hourAgo = hop.at - 3_600_000L
    hops.removeAll { it.at < hourAgo }
    if (hops.size > HOPS_MAX) hops.subList(0, hops.size - HOPS_MAX).clear()
  }

  private fun factsOf(thread: J3Thread): ThreadFacts =
    ThreadFacts(thread.id, thread.title, agentName(thread.agentId), thread.projectPath, thread.state, thread.branch, thread.archivedAt != null)

  override fun facts(id: String): ThreadFacts? = store.get(id)?.let(::factsOf)

  override fun all(): List<ThreadFacts> = store.list().map(::factsOf)

  override fun read(of: ThreadFacts, last: Int): String = readThread(store.transcript(of.id), last)

  // A project turned off after its sessions got their tools: no list, no read, no message from then on.
  override fun refusal(self: ThreadFacts): String? = if (levels(self.project) == Level.OFF) REFUSED_OFF.also { notice(self.id, it) } else null

  override fun toolsFor(thread: J3Thread): List<String>? {
    if (levels(thread.projectPath) == Level.OFF) return null
    return try {
      server.open(thread.id)
      bridgeCommand(home, thread.id)
    }
    catch (e: Exception) {
      // The reason is j3's own (a path too long, a run folder that is wrong); nothing of a thread is in it.
      LOG.warn("j3 talk: no tools for a session: ${e.javaClass.simpleName}")
      null
    }
  }

  override fun ended(threadId: String) {
    server.close(threadId)
  }

  override fun stopped(threadId: String) {
    for ((key, ask) in asks.entries.toList()) if (ask.first == threadId && asks.remove(key, ask)) ask.second.cancel(false)
  }

  override fun userSpoke(threadId: String) {
    synchronized(lock) { record(Hop(threadId, threadId, clock(), byUser = true)) }
  }

  /**
   * Where the sender's turn began, for `3 a turn`: the running turn's start, or, between turns, the end of the last
   * one, so that calls made between two turns share one turn's three.
   */
  private fun turnStart(id: String, now: Long): Long = store.get(id)?.let { it.turnStartedAt ?: it.finishedAt } ?: now

  private fun notice(threadId: String, text: String) {
    if (store.get(threadId) == null) return
    store.append(threadId, TranscriptItem.Notice("talk-${System.nanoTime()}", text, isError = false))
  }

  /** What the rules say now of a message of [from] for [to], and the hop of it recorded when it goes: one step. */
  private fun decide(from: ThreadFacts, to: ThreadFacts, asked: Boolean): Pair<Delivery, Hop?> = synchronized(lock) {
    val now = clock()
    val counts = countsOf(hops, from.id, to.id, turnStart(from.id, now), now)
    val decision = mayDeliver(levels(from.project), from, to, if (setOf(from.id, to.id) in paused) counts.copy(chain = maxOf(counts.chain, CHAIN_LIMIT)) else counts)
    if (decision == Delivery.Paused) paused += setOf(from.id, to.id)
    // A message the user let go with `Send once` is not asked about a second time.
    val goes = decision == Delivery.Deliver || (asked && decision == Delivery.Ask)
    val hop = if (goes) Hop(from.id, to.id, now, byUser = false).also(::record) else null
    (if (goes) Delivery.Deliver else decision) to hop
  }

  override fun send(from: ThreadFacts, to: ThreadFacts, text: String): String {
    if (from.archived || from.state == ThreadState.SETTLED) return REFUSED_SENDER_SETTLED.also { notice(from.id, it) }
    val (decision, hop) = decide(from, to, asked = false)
    return when (decision) {
      Delivery.Deliver -> handOver(from, to, text, hop!!)
      is Delivery.Refuse -> decision.reason.also { notice(from.id, it) }
      Delivery.Paused -> paused(from, to)
      Delivery.Ask -> ask(from, to, text)
    }
  }

  /** Gives the message to the receiver's session; the reply for the tool. */
  private fun handOver(from: ThreadFacts, to: ThreadFacts, text: String, hop: Hop): String {
    val taken = AtomicBoolean(false)
    val waits = deliverer.deliver(to.id, from, text) {
      // Only a message that was taken and then never reached the agent: a refusal is answered below.
      if (taken.get()) notice(from.id, goneNotice(to.title))
    }
    if (waits == null) {
      synchronized(lock) { hops.remove(hop) }
      return notDelivered(to.title).also { notice(from.id, it) }
    }
    taken.set(true)
    val at = clock()
    tally(from.id) { j3.threads.talkedWith(it, to.id, to.title, sent = true, at) }
    tally(to.id) { j3.threads.talkedWith(it, from.id, from.title, sent = false, at) }
    return if (waits) queued(to.title) else delivered(to.title)
  }

  /** Counts a message in [threadId]'s record of whom it talked to. A thread deleted meanwhile has none to count in. */
  private fun tally(threadId: String, change: (List<j3.threads.Talked>) -> List<j3.threads.Talked>) {
    try {
      store.update(threadId) { it.copy(talked = change(it.talked)) }
    }
    catch (_: IllegalStateException) {
    }
  }

  /** Six in a row without the user: both threads say so, once while it stands, with `Continue`. */
  private fun paused(from: ThreadFacts, to: ThreadFacts): String {
    for ((here, other) in listOf(from to to, to to from)) {
      val open = store.transcript(here.id).any { it is TranscriptItem.TalkPaused && it.otherThread == other.id && !it.continued }
      if (!open && store.get(here.id) != null) store.append(here.id, TranscriptItem.TalkPaused("talk-paused-${System.nanoTime()}", other.id, other.title))
    }
    return pausedNotice(to.title)
  }

  /** `Ask each time`: the sender's card, and nothing leaves before the user's answer. Interrupted, it delivers nothing. */
  private fun ask(from: ThreadFacts, to: ThreadFacts, text: String): String {
    val key = "talk-ask-${UUID.randomUUID()}"
    // The turn the agent asked in: a press after it ended (Stop, a failure) is answered by nobody.
    val turn = store.get(from.id)?.turnStartedAt
    val answer = CompletableFuture<Boolean>()
    asks[key] = from.id to answer
    store.append(from.id, TranscriptItem.TalkAsk(key, to.id, to.title, to.agent, projectName(to.project), text, from.agent))
    val send = try {
      answer.get(askLimitMs, TimeUnit.MILLISECONDS)
    }
    catch (_: InterruptedException) {
      Thread.currentThread().interrupt()
      null
    }
    catch (_: TimeoutException) {
      null
    }
    catch (_: java.util.concurrent.CancellationException) {
      null
    }
    finally {
      asks.remove(key)
    }
    val stillAsked = send != true || store.get(from.id)?.turnStartedAt.let { it != null && it == turn }
    setAsk(from.id, key, when { !stillAsked -> "gone"; send == true -> "sent"; send == false -> "denied"; else -> "gone" })
    if (send != true || !stillAsked) return if (send == false) DENIED else NOT_ANSWERED
    // `Send once` is the user's word in the sender's thread: a row of messages without the user ends there.
    userSpoke(from.id)
    // What changed while the card waited counts: the receiver settled, the project turned off.
    val now = facts(from.id) ?: return NOT_ANSWERED
    val receiver = facts(to.id) ?: return goneNotice(to.title).also { notice(from.id, it) }
    val (decision, hop) = decide(now, receiver, asked = true)
    return when (decision) {
      Delivery.Deliver -> handOver(now, receiver, text, hop!!)
      is Delivery.Refuse -> decision.reason.also { notice(from.id, it) }
      Delivery.Paused -> paused(now, receiver)
      Delivery.Ask -> NOT_ANSWERED
    }
  }

  private fun setAsk(threadId: String, key: String, state: String) {
    val card = store.transcript(threadId).lastOrNull { it.key == key } as? TranscriptItem.TalkAsk ?: return
    if (card.state == "asked") store.append(threadId, card.copy(state = state))
  }

  /** Whether the card [key] still waits for the user. */
  fun isAsking(key: String): Boolean = asks.containsKey(key)

  /**
   * The user's press on the sender's card [key] of thread [threadId]: [send] for `Send once`, else `Deny`. A card that
   * waits no more (the agent stopped waiting, j3 restarted) is marked as gone, and nothing is sent.
   */
  fun answerAsk(threadId: String, key: String, send: Boolean) {
    if (asks.remove(key)?.second?.complete(send) == true) return
    setAsk(threadId, key, "gone")
  }

  /** `Continue` on the paused notice [key] of thread [threadId]: the user's word, and both notices lose the button. */
  fun continueTalk(threadId: String, key: String) {
    val paused = store.transcript(threadId).lastOrNull { it.key == key } as? TranscriptItem.TalkPaused ?: return
    if (paused.continued) return
    userSpoke(threadId)
    store.append(threadId, paused.copy(continued = true))
    if (store.get(paused.otherThread) == null) return
    store.transcript(paused.otherThread).filterIsInstance<TranscriptItem.TalkPaused>().filter { it.otherThread == threadId && !it.continued }
      .forEach { store.append(paused.otherThread, it.copy(continued = true)) }
  }

  override fun close() {
    // A card that waits is nobody's answer: nothing is sent, and it is marked as gone.
    for ((_, waiting) in asks.values) waiting.cancel(false)
    server.close()
  }

  private companion object {
    val LOG = Logger.getInstance(TalkService::class.java)
  }
}

/** The name of a project's folder, as the cards say it. */
fun projectName(path: String): String = path.trimEnd('/').substringAfterLast('/').ifEmpty { path }
