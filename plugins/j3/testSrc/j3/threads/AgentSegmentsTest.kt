package j3.threads

import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

/** Which agent did which turn of a thread. */
class AgentSegmentsTest {
  private val thread = J3Thread("id", "Totals", "/repo", "codex", null, sessionId = null, createdAt = 0, updatedAt = 0)
  private fun segment(number: Int, agent: String) = AgentSegment(number, AgentIdentity(agent), agent)
  private fun user(turn: Int, agent: String? = null, steer: Boolean = false) =
    TranscriptItem.UserMessage(if (steer) "t$turn-s1" else "t$turn-u", "message $turn", agentId = agent, steer = steer)
  private fun answer(turn: Int) = TranscriptItem.AgentMessage("t$turn-m0", "answer $turn")

  @Test
  fun `an old turn without an agent is of the first segment's agent`() {
    val items = listOf(user(1), answer(1), user(2, "codex"), answer(2))
    val switched = thread.copy(segment = 1, segments = listOf(segment(0, "claude")))
    assertEquals("claude", agentOfTurn(items, 1, switched))
    assertEquals("codex", agentOfTurn(items, 2, switched))
    // Also when that agent is not the one before the last.
    assertEquals("claude", agentOfTurn(items, 1, thread.copy(agentId = "gemini", segment = 2, segments = listOf(segment(1, "codex"), segment(0, "claude")))))
  }

  @Test
  fun `an old turn in a thread that never switched is of the thread's agent, and while a switch waits of the agent before`() {
    val items = listOf(user(1), answer(1))
    assertEquals("codex", agentOfTurn(items, 1, thread))
    assertEquals("claude", agentOfTurn(items, 1, thread.copy(segment = 1, previous = PreviousAgent(AgentIdentity("claude"), "Claude Code", 0))))
  }

  @Test
  fun `an own turn is of the agent of the turn it belongs to, and a row of no turn is of nobody`() {
    val items = listOf(user(1, "claude"), user(2, "codex"), TranscriptItem.AgentMessage("t1-o1-m0", "a late word"))
    assertEquals("claude", agentOfItem(items, "t1-o1-m0", thread))
    assertEquals("codex", agentOfItem(items, "t2-m0", thread))
    assertEquals("claude", agentOfItem(items, "setup-t1", thread))
    assertNull(agentOfItem(items, "cut-5", thread))
  }

  @Test
  fun `after a rewind that hides the switch the old turns still name their agent`() {
    val items = listOf(user(1), answer(1), user(2, "codex"), answer(2), TranscriptItem.Cut("cut-1", "t2-u", 1))
    val switched = thread.copy(segment = 1, segments = listOf(segment(0, "claude")))
    assertEquals("claude", agentOfTurn(items, 1, switched))
    assertEquals("codex", agentOfTurn(items, 2, switched))
    assertEquals(listOf(AgentTurns("claude", 1, 1, 1)), turnsOfAgents(visibleItems(items), switched))
  }

  @Test
  fun `turns of agents are counted over visible turns only`() {
    val other = TranscriptItem.FromThread("t4-u", "other", "Routes", "Codex", "Which file?", agentId = "codex")
    val items = listOf(
      user(1, "claude"), user(2, "claude"), TranscriptItem.Cut("cut-1", "t2-u", 1), user(3, "codex"), user(3, "codex", steer = true), other, user(5, "claude"),
    )
    // Turn 2 is hidden: turn 3 of the file is the thread's second. A steered message starts no turn.
    assertEquals(listOf(AgentTurns("claude", 1, 4, 2), AgentTurns("codex", 2, 3, 2)), turnsOfAgents(visibleItems(items), thread))
    assertEquals(emptyList<AgentTurns>(), turnsOfAgents(emptyList(), thread))
  }

  @Test
  fun `a thread had agents when a closed segment is of another agent`() {
    assertFalse(hadAgents(thread))
    assertFalse(hadAgents(thread.copy(segments = listOf(segment(0, "codex")))))
    assertTrue(hadAgents(thread.copy(segments = listOf(segment(0, "claude")))))
    // While a switch waits, the chat stays as it was.
    assertFalse(hadAgents(thread.copy(previous = PreviousAgent(AgentIdentity("claude"), "Claude Code", 0))))
  }

  @Test
  fun `a thread file and a transcript without the new fields read as before, and write back the same turns`() = withTempHome {
    val id = ThreadStore().create("/repo", "claude", null, "Old").id
    val folder = j3.J3Paths.threads().resolve(id)
    val old = listOf(
      """{"type":"UserMessage","key":"t1-u","text":"go"}""", """{"type":"AgentMessage","key":"t1-m0","text":"done"}""",
      """{"type":"FromThread","key":"t2-u","fromThread":"x","fromTitle":"Routes","fromAgent":"Codex","text":"Which file?"}""",
    )
    Files.write(folder.resolve("transcript.jsonl"), old)
    val before = Files.readString(folder.resolve("thread.json"))
    assertFalse(listOf("\"segment\"", "\"segments\"", "\"previous\"", "\"opening\"", "\"handoffIfNew\"").any { it in before }, before)
    val store = ThreadStore()
    val thread = store.get(id)!!
    assertEquals(listOf<Any?>(0, emptyList<AgentSegment>(), null, false, false), listOf(thread.segment, thread.segments, thread.previous, thread.opening, thread.handoffIfNew))
    val items = store.transcript(id)
    assertEquals(listOf(null, null), listOf((items[0] as TranscriptItem.UserMessage).agentId, (items[2] as TranscriptItem.FromThread).agentId))
    assertNull((items[0] as TranscriptItem.UserMessage).handover)
    assertEquals(listOf("claude", "claude"), listOf(1, 2).map { agentOfTurn(items, it, thread) })
    // A row taken out writes the whole file again: the old turns come back as they were.
    store.remove(id, "t1-m0")
    assertEquals(listOf(old[0], old[2]), Files.readAllLines(folder.resolve("transcript.jsonl")))
  }

  @Test
  fun `the text of a handover is in no log`() {
    val sent = SentHandover(1, "a", "codex", "Codex", "OpenAI", "the words of the user")
    assertFalse("words" in sent.toString() || "words" in TranscriptItem.UserMessage("t1-u", "", handover = sent).toString())
  }

  @Test
  fun `a message whose handover has a state that this version does not know is still read`() = withTempHome {
    val id = ThreadStore().create("/repo", "claude", null, "Newer").id
    Files.write(j3.J3Paths.threads().resolve(id).resolve("transcript.jsonl"),
                listOf("""{"type":"UserMessage","key":"t1-u","text":"go","handover":{"segment":1,"attempt":"a","text":"x","state":"LATER"}}"""))
    val item = ThreadStore().transcript(id).single() as TranscriptItem.UserMessage
    assertEquals("go" to HandoverState.SENT, item.text to item.handover?.state)
  }
}
