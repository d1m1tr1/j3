package j3.talk

import j3.agents.ToolStatus
import j3.threads.ThreadStore
import j3.threads.TranscriptItem
import j3.withTempHome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AgentWordsTest {
  private val every = TOOL_NAMES.toSet()
  private val agents = listOf("claude", "codex", "antigravity", "my-agent")

  @Test
  fun `the first line says when to use the main tools, and fits what Codex shows of it`() {
    for (agent in agents) {
      val first = toolInstructions(every, isReview = false, agentId = agent, awake = true).lines().first()
      assertTrue(first.length <= FIRST_LINE_MAX, "${first.length}: $first")
      for (name in listOf(TOOL_SHOW_FILE, TOOL_ASK_QUESTIONS, TOOL_WAIT_FOR, TOOL_ASK_REVIEWER, TOOL_ADD_NOTE)) assertTrue(name in first, "$name: $first")
      assertTrue("$TOOL_WAIT_FOR, then end your turn" in first, first)
    }
  }

  @Test
  fun `the instructions stay short, whole, and name no tool that is not there`() {
    for (agent in agents) for (review in listOf(false, true)) {
      val all = toolInstructions(every, review, agent, awake = true)
      assertTrue(all.length < INSTRUCTIONS_MAX && all.endsWith("."), "${all.length}: $all")
      assertFalse("run_command" in all, all)
      val named = Regex("[a-z]+_[a-z_]+").findAll(all).map { it.value }.toSet()
      assertTrue(every.containsAll(named), "$named")
      // Without a tool its name is not said.
      for (name in named) assertFalse(name in toolInstructions(every - name, review, agent, awake = true), name)
    }
    val none = toolInstructions(emptySet(), isReview = false, agentId = "antigravity", awake = false)
    assertEquals("Tools of j3, the app that this thread runs in.", none)
  }

  @Test
  fun `a review is told of nothing that it may not do`() {
    val all = toolInstructions(every, isReview = true, agentId = "claude", awake = false)
    for (name in listOf(TOOL_ASK_QUESTIONS, TOOL_WAIT_FOR, TOOL_ASK_REVIEWER, TOOL_ADD_NOTE, TOOL_SEND, TOOL_ISSUE_CHANGE)) assertFalse(name in all, all)
    assertTrue(TOOL_SHOW_FILE in all, all)
  }

  @Test
  fun `each agent is told its own way with a long command`() {
    fun of(agent: String) = toolInstructions(every, isReview = false, agentId = agent, awake = false)
    assertTrue("in the background" in of("claude"))
    assertTrue("in parts" in of("my-agent"))
    // Codex is woken as Claude is (#126), and is told the same. Antigravity does it by itself.
    assertEquals(longCommandWords("claude"), longCommandWords("codex"))
    assertTrue("it wakes you when it ends" in of("codex"))
    assertFalse("command" in of("antigravity"))
  }

  @Test
  fun `that the computer stays awake is said only while j3 sees to it`() {
    assertTrue("no caffeinate" in toolInstructions(every, isReview = false, agentId = "codex", awake = true))
    assertFalse("caffeinate" in toolInstructions(every, isReview = false, agentId = "codex", awake = false))
  }

  @Test
  fun `only an agent that may not read the instructions hears them with a message`() = withTempHome { home ->
    val store = ThreadStore()
    val talk = TalkService(store, home, agentName = { it }, deliverer = { _, _, _, _, _ -> null }, levels = { Level.OFF }, artifactsEnabled = true, awake = { true })
    try {
      fun of(agent: String) = store.create("/repo", agent, null, agent).id
      assertNull(talk.toolWords(of("claude")))
      assertNull(talk.toolWords(of("codex")))
      for (agent in listOf("antigravity", "my-agent")) {
        val id = of(agent)
        val self = talk.facts(id)!!
        assertEquals("$TOOLS_MARK ${toolInstructions(talk.tools(self) - talk.notTold(self), false, agent, awake = true)}", talk.toolWords(id))
        assertFalse("\n\n" in talk.toolWords(id)!!, "one piece, so that it ends at the first empty line")
      }
      assertNull(talk.toolWords("gone"))
    }
    finally {
      talk.close()
    }
  }

  @Test
  fun `a tool that would be refused in this thread is not recommended, and is there all the same`() = withTempHome { home ->
    val store = ThreadStore()
    var repo: String? = null
    val talk = TalkService(store, home, agentName = { it }, deliverer = { _, _, _, _, _ -> null }, levels = { Level.OFF }, artifactsEnabled = true, issuesEnabled = true, waitRepo = { repo })
    try {
      val id = store.create("/repo", "my-agent", null, "a").id
      val self = talk.facts(id)!!
      val there = talk.tools(self)
      assertTrue(there.containsAll(listOf(TOOL_WAIT_FOR, TOOL_ISSUE_LIST, TOOL_ISSUE_CHANGE)), "$there")
      // No repository on GitHub: no run to wait for, and no issue.
      talk.toolWords(id)!!.let { words -> for (name in waitToolNames + issueToolNames) assertFalse(name in words, words) }
      repo = "acme/api"
      talk.toolWords(id)!!.let { words -> for (name in listOf(TOOL_WAIT_FOR, TOOL_ISSUE_LIST, TOOL_ISSUE_CHANGE)) assertTrue(name in words, words) }
      // Plan changes no issue.
      store.update(id) { it.copy(permissionMode = j3.permissions.PermissionMode.PLAN) }
      talk.toolWords(id)!!.let { words -> assertTrue(TOOL_ISSUE_LIST in words && TOOL_ISSUE_CHANGE !in words, words) }
      assertEquals(there, talk.tools(self))
    }
    finally {
      talk.close()
    }
  }

  @Test
  fun `a second opinion is recommended only where the user picked a reviewer`() {
    val all = setOf(TOOL_SHOW_FILE, TOOL_ASK_REVIEWER)
    val thread = j3.threads.J3Thread("a", "A", "/repo", "my-agent", modelId = null, sessionId = null, createdAt = 1, updatedAt = 1)
    assertEquals(setOf(TOOL_SHOW_FILE), worthTelling(all, thread) { "acme/api" })
    val picked = thread.copy(reviewer = j3.threads.ReviewerPick(j3.threads.AgentIdentity("codex"), "Codex"))
    assertEquals(all, worthTelling(all, picked) { "acme/api" })
  }

  @Test
  fun `with the switch off nothing is said in front of a message, from the next one on, and the tools stay`() = withTempHome { home ->
    val store = ThreadStore()
    var on = true
    val talk = TalkService(store, home, agentName = { it }, deliverer = { _, _, _, _, _ -> null }, levels = { Level.OFF }, artifactsEnabled = true, remind = { on })
    try {
      val id = store.create("/repo", "my-agent", null, "a").id
      val words = talk.toolWords(id)
      val tools = talk.tools(talk.facts(id)!!)
      assertTrue(words != null && talk.reminds())
      on = false
      assertNull(talk.toolWords(id))
      assertFalse(talk.reminds())
      assertEquals(tools, talk.tools(talk.facts(id)!!))
      on = true
      assertEquals(words, talk.toolWords(id))
    }
    finally {
      talk.close()
    }
  }

  private val minute = 60_000L
  private fun user(n: Int) = TranscriptItem.UserMessage("t$n-u", "go")
  private fun call(key: String, from: Long, to: Long?, kind: String = "execute", parent: String? = null) =
    TranscriptItem.ToolCall(key, "run", kind, ToolStatus.DONE, startedAt = from * minute, endedAt = to?.let { it * minute }, parent = parent)

  @Test
  fun `a command that held the last turn for more than five minutes is reminded of once`() {
    val held = listOf(user(1), call("a", 10, 22))
    assertEquals("$REMINDER_MARK One command held your last turn for 12 minutes. ${longCommandWords("claude")}", commandReminder("claude", held))
    assertTrue("in parts" in commandReminder("my-agent", held)!!)
    // The next turn had none: nothing is said again.
    assertNull(commandReminder("claude", held + user(2) + call("b", 30, 31)))
    assertNull(commandReminder("claude", listOf(user(1), call("a", 10, 15))))
    assertNull(commandReminder("claude", emptyList()))
    assertEquals(commandReminder("claude", held), commandReminder("codex", held))
    assertNull(commandReminder("antigravity", held))
  }

  @Test
  fun `what did not hold the turn is no reason for a reminder`() {
    // The agent went on beside it, and the rest was short.
    assertNull(commandReminder("claude", listOf(user(1), call("a", 10, 22), call("b", 18, 19, "read"))))
    // Another call was on the way almost to its end: alone it held the turn for seconds. A second command holds it as well.
    assertNull(commandReminder("claude", listOf(user(1), call("a", 10, 22), call("b", 11, 21, "fetch"))))
    assertNull(commandReminder("claude", listOf(user(1), call("a", 10, 22), call("b", 9, 21, "fetch"))))
    assertNull(commandReminder("claude", listOf(user(1), call("a", 10, 22), call("b", 11, null, "fetch"))))
    assertTrue(commandReminder("claude", listOf(user(1), call("a", 10, 22), call("b", 11, 21))) != null)
    assertTrue(commandReminder("claude", listOf(user(1), call("b", 8, 9, "fetch"), call("a", 10, 22))) != null)
    // The clock of the computer was set back while it ran: nobody knows how long that was.
    assertNull(commandReminder("claude", listOf(user(1), call("a", 22, 10))))
    assertNull(commandReminder("claude", listOf(user(1), call("a", 22, 10), call("b", 9, 11, "fetch"))))
    assertTrue(commandReminder("claude", listOf(user(1), call("a", 22, 10), call("b", 11, 20))) != null)
    // It takes nothing from the one beside it either, also where its start lies within that one.
    assertTrue(commandReminder("claude", listOf(user(1), call("a", 18, 10), call("b", 11, 20))) != null)
    // Not a command, one that still runs, one of a subagent.
    assertNull(commandReminder("claude", listOf(user(1), call("a", 10, 22, "fetch"))))
    assertNull(commandReminder("claude", listOf(user(1), call("a", 10, null))))
    assertNull(commandReminder("claude", listOf(user(1), call("a", 10, 22, parent = "task"))))
    // One that went on in the background after its turn: its end is later than the turn's.
    val behind = TranscriptItem.Background("bg", "a", toolKey = "a", command = "run", outputPath = "", startedAt = 10 * minute)
    assertNull(commandReminder("codex", listOf(user(1), call("a", 10, 22), behind)))
    assertTrue(commandReminder("codex", listOf(user(1), call("a", 10, 22), behind.copy(toolKey = "b"))) != null)
    // The time holds the user's answer.
    val asked = TranscriptItem.Permission("p", "a", "run", emptyList(), resolved = true)
    assertNull(commandReminder("claude", listOf(user(1), call("a", 10, 22), asked)))
    assertTrue(commandReminder("claude", listOf(user(1), call("a", 10, 22), asked.copy(automatic = true))) != null)
    // A message into the turn begins no new one.
    assertTrue(commandReminder("claude", listOf(user(1), call("a", 10, 22), TranscriptItem.UserMessage("s", "and?", steer = true))) != null)
  }
}
