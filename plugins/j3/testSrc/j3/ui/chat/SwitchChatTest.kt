package j3.ui.chat

import j3.threads.AgentIdentity
import j3.threads.AgentSegment
import j3.threads.HandoverState
import j3.threads.J3Thread
import j3.threads.PreviousAgent
import j3.threads.SentHandover
import j3.threads.ThreadState
import j3.threads.TranscriptItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The chat of a thread that had more than one agent (#82, S4), and that every other thread is drawn as before. */
class SwitchChatTest {
  private val claude = TurnAgent("claude", "Claude Code")
  private val codex = TurnAgent("codex", "Codex")
  private val names = mapOf("codex" to "Codex", "claude" to "Claude Code")

  private val one = J3Thread("t1", "Totals", "/x/shop", "claude", null, ThreadState.IDLE, null, 0, 0)
  private val two = one.copy(agentId = "codex", segment = 1, segments = listOf(AgentSegment(0, AgentIdentity("claude"), "Claude Code")))
  private val sent = SentHandover(1, "a1", "codex", "Codex", "OpenAI", "[j3: the conversation so far]\n\n> User: *first* https://x.y", HandoverState.TAKEN)

  private fun user(turn: Int, agent: String?, handover: SentHandover? = null) = TranscriptItem.UserMessage("t$turn-u", "message $turn", agentId = agent, handover = handover)
  private fun said(turn: Int, n: Int = 0) = TranscriptItem.AgentMessage("t$turn-m$n", "answer $turn.$n")
  private fun step(turn: Int, n: Int = 0) = TranscriptItem.ToolCall("t$turn-c$n", "ls", "execute", j3.agents.ToolStatus.DONE, null, null)

  /** Two turns of Claude Code from before any switch, which name no agent, then two of Codex. */
  private val items = listOf(user(1, null), step(1), said(1), user(2, null), said(2), user(3, "codex", sent), said(3), step(3), said(3, 1), user(4, "codex"), said(4))

  private fun blocks(thread: J3Thread, items: List<TranscriptItem> = this.items, running: Boolean = false) = chatBlocks(items, running, agentOf = turnAgents(items, thread, names::get))
  private fun shape(blocks: List<ChatBlock>) = blocks.map { block ->
    when (block) {
      is ChatBlock.TurnHead -> "head ${block.agent.name}"
      is ChatBlock.Activity -> "work" + (block.agent?.let { " ${it.name}" } ?: "")
      is ChatBlock.Switched -> "switched ${block.handover.agentName}"
      is ChatBlock.Single -> block.item.key
      else -> "other"
    }
  }

  @Test
  fun `a thread with one agent looks as before, also after a rewind and while a first switch waits`() {
    val before = chatBlocks(items, false)
    assertEquals(before, blocks(one))
    val rewound = items.map { if (it is TranscriptItem.UserMessage) it.copy(handover = it.handover?.copy(segment = 0)) else it }
    assertEquals(chatBlocks(rewound, false), blocks(one, rewound))
    assertEquals(before.map { it.key }.filter { "switched" in it }, emptyList<String>())
    val waits = one.copy(agentId = "codex", segment = 1, opening = true, previous = PreviousAgent(AgentIdentity("claude"), "Claude Code", 0))
    val asked = items.take(5)
    assertEquals(chatBlocks(asked, false), blocks(waits, asked))
    assertNull(turnAgents(items, waits, names::get))
  }

  @Test
  fun `after a switch each turn starts with the name, the old turns too, once, and the line stands over the message that carried the conversation`() {
    assertEquals(listOf("t1-u", "work Claude Code", "t1-m0", "t2-u", "head Claude Code", "t2-m0", "switched Codex", "t3-u", "head Codex", "t3-m0", "work", "t3-m1", "t4-u", "head Codex", "t4-m0"), shape(blocks(two)))
    // The rows that were there keep their keys.
    val keys = blocks(two).map { it.key }
    assertEquals(chatBlocks(items, false).map { it.key }, keys.filter { !it.startsWith("agent:") && !it.startsWith("switched:") })
    assertEquals(keys.size, keys.toSet().size)
  }

  @Test
  fun `a turn that the agent opened by itself has no second name, and a turn of another thread's message has one`() {
    val own = items + listOf(TranscriptItem.ToolCall("t4-o1-c0", "ls", "execute", j3.agents.ToolStatus.DONE, null, null), TranscriptItem.FromThread("t5-u", "x", "Other", "Claude Code", "hello", agentId = "codex"), said(5))
    assertEquals(listOf("head Codex", "t4-m0", "work", "t5-u", "head Codex", "t5-m0"), shape(blocks(two, own)).takeLast(6))
  }

  @Test
  fun `a message on its way has no line yet, one that may have arrived has, and after two switches there are two`() {
    fun with(state: HandoverState, running: Boolean) = shape(blocks(two, items.map { if (it is TranscriptItem.UserMessage && it.handover != null) it.copy(handover = sent.copy(state = state)) else it }.take(6), running)).count { it.startsWith("switched") }
    assertEquals(listOf(0, 1, 1, 1), listOf(with(HandoverState.OFFERED, true), with(HandoverState.OFFERED, false), with(HandoverState.SENT, true), with(HandoverState.TAKEN, false)))
    val back = items + listOf(user(5, "claude", sent.copy(segment = 2, attempt = "a2", agentId = "claude", agentName = "Claude Code", to = "Anthropic")), said(5))
    val third = two.copy(agentId = "claude", segment = 2, segments = two.segments + AgentSegment(1, AgentIdentity("codex"), "Codex"))
    assertEquals(listOf("switched Codex", "switched Claude Code"), shape(blocks(third, back)).filter { it.startsWith("switched") })
  }

  @Test
  fun `while a switch back to the first agent waits the chat stays as it was`() {
    val waits = two.copy(agentId = "claude", segment = 2, opening = true, previous = PreviousAgent(AgentIdentity("codex"), "Codex", 1))
    assertEquals(blocks(two), blocks(waits))
  }

  @Test
  fun `an agent that is gone from Settings keeps the name it had`() {
    val agents = turnAgents(items, two) { if (it == "codex") "Codex" else null }!!
    assertEquals(claude, agents(items[0]))
    assertEquals(codex, agents(items[5]))
  }

  @Test
  fun `the text that was sent is not found by a search in the thread`() {
    assertEquals(emptyList<FindMatch>(), findInThread(items, "the conversation so far"))
    assertTrue(findInThread(items, "message 3").isNotEmpty())
  }

  @Test
  fun `the line over the text says who got it and how long it is`() {
    assertEquals("Sent to OpenAI with your message · 12,345 characters", sentHead(sent.copy(text = "x".repeat(12_345))))
    assertEquals("Codex continues from here", continuesLine(sent))
    assertEquals("Sent to My agent with your message · 1 character", sentHead(sent.copy(agentName = "My agent", to = "", text = "x")))
  }
}
