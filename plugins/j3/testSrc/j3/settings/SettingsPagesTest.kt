package j3.settings

import j3.agents.AgentDefinition
import j3.agents.AgentState
import j3.agents.parseCommandLine
import j3.permissions.PermissionMode
import j3.threads.J3Thread
import j3.threads.ThreadState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

class SettingsPagesTest {
  private fun thread(agent: String, model: String?, effort: String?, at: Long) =
    J3Thread("t$at", "T", "/repo", agent, model, ThreadState.IDLE, null, at, at, effortId = effort)

  @Test
  fun `a page stores nothing until it is applied, and a reset shows what is stored`() {
    var stored = WorktreeSettings()
    val writes = ArrayList<WorktreeSettings>()
    val model = PageModel({ stored }) { stored = it; writes += it }
    assertFalse(model.isModified)
    model.edited = model.edited.copy(cleanSettled = true)
    assertTrue(model.isModified)
    assertEquals(WorktreeSettings(), stored)
    model.apply()
    assertEquals(listOf(WorktreeSettings(cleanSettled = true)), writes)
    assertFalse(model.isModified)
    // Applied again with nothing changed: nothing is written.
    model.apply()
    assertEquals(1, writes.size)
    model.edited = model.edited.copy(root = "/elsewhere")
    model.reset()
    assertEquals(WorktreeSettings(cleanSettled = true), model.edited)
    assertFalse(model.isModified)
  }

  @Test
  fun `a page follows the settings that were read after it opened, but not over what the user changed`() {
    var stored = NewThreadDefaults()
    val model = PageModel({ stored }) { stored = it }
    stored = NewThreadDefaults(agentId = "codex")
    assertTrue(model.follow())
    assertEquals("codex", model.edited.agentId)
    assertFalse(model.isModified)
    assertFalse(model.follow())
    model.edited = model.edited.copy(worktree = true)
    stored = NewThreadDefaults(agentId = "claude")
    assertFalse(model.follow())
    assertEquals(NewThreadDefaults(agentId = "codex", worktree = true), model.edited)
  }

  @Test
  fun `the agent of new threads is no choice, an agent, or a chosen agent that is gone and says so`() {
    val agents = listOf("claude" to "Claude Code", "codex" to "Codex")
    assertEquals(listOf(null to AS_LAST_THREAD, "claude" to "Claude Code", "codex" to "Codex"), agentChoices(agents, null).map { it.value to it.label })
    assertEquals("custom:gone" to "custom:gone (not set up)", agentChoices(agents, "custom:gone").last().let { it.value to it.label })
    assertEquals(3, agentChoices(agents, "codex").size)
  }

  @Test
  fun `models and efforts on offer are the agent's own, what its threads used, and what is chosen`() {
    val threads = listOf(thread("claude", "opus", "high", 1), thread("claude", "sonnet", null, 3), thread("codex", "gpt", "low", 2), thread("claude", "opus", "high", 4))
    assertEquals(listOf(null, "opus", "sonnet"), usedChoices(threads, "claude", null) { it.modelId }.map { it.value })
    assertEquals(listOf(null, "haiku", "opus", "sonnet"), usedChoices(threads, "claude", "haiku") { it.modelId }.map { it.value })
    assertEquals(listOf(null, "high"), usedChoices(threads, "claude", null) { it.effortId }.map { it.value })
    // With no agent chosen there is no model to choose.
    assertEquals(listOf<String?>(null), usedChoices(threads, null, null) { it.modelId }.map { it.value })
    assertEquals(AGENTS_OWN, usedChoices(threads, "claude", null) { it.modelId }.first().label)
  }

  @Test
  fun `another agent takes no model or effort along, and a mode it does not have gives Supervised`() {
    val defaults = NewThreadDefaults("claude", "opus", "high", PermissionMode.FULL_ACCESS, true)
    assertEquals(defaults, withAgent(defaults, "claude", listOf(PermissionMode.SUPERVISED)))
    assertEquals(
      NewThreadDefaults("codex", null, null, PermissionMode.SUPERVISED, true), withAgent(defaults, "codex", listOf(PermissionMode.SUPERVISED, PermissionMode.AUTO)),
    )
    assertEquals(NewThreadDefaults(null, null, null, PermissionMode.FULL_ACCESS, true), withAgent(defaults, null, null))
    assertEquals(listOf(PermissionMode.SUPERVISED, PermissionMode.FULL_ACCESS), modeChoices(listOf(PermissionMode.SUPERVISED), PermissionMode.FULL_ACCESS).map { it.value })
    assertEquals(PermissionMode.entries, modeChoices(null, PermissionMode.SUPERVISED).map { it.value })
    assertEquals(listOf(null, true, false), WORKTREE_CHOICES.map { it.value })
  }

  @Test
  fun `the folder for worktrees is a whole path or none`() {
    assertNull(rootProblem(""))
    assertNull(rootProblem("  "))
    assertNull(rootProblem("/tmp/trees"))
    assertNull(rootProblem("~/trees"))
    assertTrue(rootProblem("trees")!!.contains("whole path"))
    assertTrue(rootProblem("/a\u0000b") != null)
    assertNull(rootSetting("  "))
    assertEquals("/tmp/trees", rootSetting(" /tmp/trees "))
    assertTrue(rootNote("/tmp/trees").startsWith("New worktrees are made in /tmp/trees."))
    assertTrue(rootNote("trees").contains("until this is a path"))
  }

  @Test
  fun `an agent's row says what is known - checking, ready, not signed in, not found with the reason`() {
    assertEquals(AgentRowView("a", "A", AgentDot.OFF, "Checking…"), agentRow("a", "A", null))
    assertEquals(AgentRowView("a", "A", AgentDot.OFF, "Checking…"), agentRow("a", "A", AgentCheck.Checking))
    assertEquals(AgentRowView("a", "A", AgentDot.READY, "adapter 1.2 · signed in"), agentRow("a", "A", AgentCheck.Known(AgentState(true, "1.2", true, ""))))
    assertEquals(AgentRowView("a", "A", AgentDot.ATTENTION, "Found · not signed in"), agentRow("a", "A", AgentCheck.Known(AgentState(true, null, false, ""))))
    assertEquals(AgentRowView("a", "A", AgentDot.READY, "Found · sign-in not checked"), agentRow("a", "A", AgentCheck.Known(AgentState(true, null, null, ""))))
    assertEquals(
      AgentRowView("a", "A", AgentDot.OFF, "Not installed", "It is downloaded with the first thread."),
      agentRow("a", "A", AgentCheck.Known(AgentState(false, null, null, "It is downloaded with the first thread."))),
    )
  }

  @Test
  fun `the form of a custom agent gives the agent, or says why not, and never keeps a key`() {
    val taken = setOf("claude", "codex", "custom:my-agent")
    assertEquals(AgentEntry.Ok(CustomAgent("custom:my-agent-2", "My agent", listOf("my-agent", "--acp"))), customAgentEntry(" My agent ", "my-agent --acp", taken))
    // An agent that is edited keeps its id, whatever its name is now.
    assertEquals(AgentEntry.Ok(CustomAgent("custom:my-agent", "Other", listOf("/bin/a b", "x"))), customAgentEntry("Other", "'/bin/a b' x", taken, id = "custom:my-agent"))
    assertEquals(AgentEntry.Problem(UNCLOSED_QUOTE), customAgentEntry("A", "agent 'x", taken))
    assertEquals(AgentEntry.Problem("Give the agent a name."), customAgentEntry(" ", "agent", taken))
    assertEquals(AgentEntry.Problem("Give the command that starts the agent."), customAgentEntry("A", "  ", taken))
    val withKey = customAgentEntry("A", "agent --api-key sk-123", taken)
    assertTrue(withKey is AgentEntry.Problem && "does not keep keys" in withKey.text && "sk-123" !in withKey.text, withKey.toString())
  }

  @Test
  fun `a command is shown back as the words that will run, and its line reads back as the same words`() {
    for (command in listOf(listOf("my-agent", "--acp"), listOf("/Applications/My Agent/run", "it's", "", "a\"b", "back\\slash", "two  blanks"))) {
      assertEquals(command, parseCommandLine(commandLineText(command)), commandLineText(command))
    }
    assertEquals("my-agent --acp", commandLineText(listOf("my-agent", "--acp")))
    assertEquals(listOf("program: my agent", "argument 1: --acp", "argument 2: a b"), argumentLines("'my agent' --acp \"a b\""))
    assertNull(argumentLines("agent 'x"))
  }

  @Test
  fun `an edited agent takes the place of the one with its id, and a new one goes to the end`() {
    val a = CustomAgent("custom:a", "A", listOf("a"))
    val b = CustomAgent("custom:b", "B", listOf("b"))
    assertEquals(listOf(a.copy(name = "A2"), b), editedAgents(listOf(a, b), a.copy(name = "A2")))
    assertEquals(listOf(a, b), editedAgents(listOf(a), b))
    assertEquals("An agent was removed: its command contained a key.", droppedAgentWarning(1))
    assertEquals("2 agents were removed: their commands contained a key.", droppedAgentWarning(2))
  }

  @Test
  fun `the pages are the seven of the list, found by their title, and About says where the data is`() {
    assertEquals(listOf("General", "Agents", "Worktrees", "Notifications", "Keymap", "Appearance", "About"), SettingsPage.entries.map { it.title })
    assertEquals(SettingsPage.AGENTS, SettingsPage.named(" agents"))
    assertEquals(SettingsPage.KEYS, SettingsPage.named("Keys"))
    assertNull(SettingsPage.named("editor"))
    val about = aboutLines("1.0", "J3-263.1", "/Users/me/.j3")
    assertEquals("Version" to "1.0 (J3-263.1)", about[0])
    assertEquals("Data" to "/Users/me/.j3", about[1])
    assertEquals("Version" to "J3-263.1", aboutLines("__MAJOR_VERSION__.__MINOR_VERSION__", "J3-263.1", "/h")[0])
  }

  @Test
  fun `About shows the number of the build without the letters of another product before it`() {
    assertEquals("Version" to "1.0 (263.7307.12)", aboutLines("1.0", buildShown("IC-263.7307.12"), "/h")[0])
    assertEquals("263.7307.SNAPSHOT", buildShown("IC-263.7307.SNAPSHOT"))
    // A number that has no letters before it is shown as it is.
    assertEquals("263.1", buildShown("263.1"))
  }

  @Test
  fun `About names the platform once, in the line that says what j3 is built on`() {
    val named = aboutLines("1.0", "263.1", "/h").filter { j3.foreignNames(it.second).isNotEmpty() }
    assertEquals(listOf("Built on"), named.map { it.first })
  }

  @Test
  fun `the settings are j3's pages in the j3 window and when no project is open, and the platform's for a folder opened on its own`() {
    assertEquals(true, showsJ3Settings(none = false, default = false, workspace = true, ordinaryInFront = false))
    assertEquals(true, showsJ3Settings(none = true, default = false, workspace = false, ordinaryInFront = false))
    assertEquals(true, showsJ3Settings(none = false, default = true, workspace = false, ordinaryInFront = false))
    assertEquals(false, showsJ3Settings(none = false, default = false, workspace = false, ordinaryInFront = true))
    assertEquals(false, showsJ3Settings(none = false, default = false, workspace = false, ordinaryInFront = false))
  }

  @Test
  fun `the settings for new projects asked from the window of a folder opened on its own are the platform's`() {
    assertEquals(false, showsJ3Settings(none = false, default = true, workspace = false, ordinaryInFront = true))
    assertEquals(false, showsJ3Settings(none = true, default = false, workspace = false, ordinaryInFront = true))
    // The j3 window is asked for whatever window is in front.
    assertEquals(true, showsJ3Settings(none = false, default = false, workspace = true, ordinaryInFront = true))
  }

  private fun agent(id: String) = AgentDefinition(id, id) { error("not started") }

  @Test
  fun `an agent is asked once at a time - checking, then what was found`() = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      val asked = AtomicInteger()
      val answer = CompletableDeferred<AgentState>()
      val a = agent("a")
      val states = AgentStates(scope, { asked.incrementAndGet(); answer.await() }, { listOf(a) })
      assertEquals(emptyMap<String, AgentCheck>(), states.checks.value)
      states.refresh()
      assertEquals(mapOf("a" to AgentCheck.Checking), states.checks.value)
      // Asked again while the first question runs: no second one starts.
      states.refresh()
      states.refresh("a")
      val found = AgentState(true, "1.0", null, "")
      answer.complete(found)
      withTimeout(10_000) { states.checks.first { it["a"] == AgentCheck.Known(found) } }
      assertEquals(1, asked.get())
      // The next question shows "checking" again and asks again.
      // Asked again after the answer: the same agent is asked a second time, and a third.
      for (times in 2..3) {
        states.refresh("a")
        withTimeout(10_000) { while (asked.get() < times) kotlinx.coroutines.delay(5) }
        withTimeout(10_000) { states.checks.first { it["a"] == AgentCheck.Known(found) } }
      }
      assertEquals(3, asked.get())
    }
    finally {
      scope.cancel()
    }
  }

  @Test
  fun `a question that fails says so without the failure's words, and an agent that is gone leaves the list`() = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      val b = agent("b")
      var agents = listOf(agent("a"), b)
      val states = AgentStates(scope, { if (it.id == "a") error("token sk-123 refused") else AgentState(true, null, null, "") }, { agents })
      states.refresh()
      withTimeout(10_000) { states.checks.first { checks -> checks.size == 2 && checks.values.all { it is AgentCheck.Known } } }
      assertEquals(AgentCheck.Known(AgentState(false, null, null, "could not be checked")), states.checks.value["a"])
      agents = listOf(b)
      states.refresh("b")
      assertEquals(setOf("b"), states.checks.value.keys)
    }
    finally {
      scope.cancel()
    }
  }

  @Test
  fun `an agent whose command changed while it was asked gets no answer for the old command, and is asked again`() = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      val old = agent("custom:a")
      val new = agent("custom:a")
      var agents = listOf(old)
      val oldAnswer = CompletableDeferred<AgentState>()
      val asked = java.util.concurrent.CopyOnWriteArrayList<AgentDefinition>()
      val states = AgentStates(scope, { asked += it; if (it === old) oldAnswer.await() else AgentState(false, null, null, "the new command was not found") }, { agents })
      states.refresh()
      withTimeout(10_000) { while (asked.isEmpty()) kotlinx.coroutines.delay(5) }
      // The settings were applied with another command: the agent of that id is another one now.
      agents = listOf(new)
      states.refresh()
      oldAnswer.complete(AgentState(true, null, null, "the old command was found"))
      val known = withTimeout(10_000) { states.checks.first { it["custom:a"] is AgentCheck.Known } }
      assertEquals(AgentCheck.Known(AgentState(false, null, null, "the new command was not found")), known["custom:a"])
      assertEquals(2, asked.size)
      assertTrue(asked[1] === new)
    }
    finally {
      scope.cancel()
    }
  }

  @Test
  fun `the words of a command with a key are not shown back`() {
    val lines = argumentLines("agent --api-key sk-123")
    assertTrue(lines != null && lines.none { "sk-123" in it }, lines.toString())
    assertTrue(lines!!.single().contains("does not keep keys"), lines.toString())
  }

  @Test
  fun `a page takes no change before the settings were read`() {
    var loaded = false
    var stored = NewThreadDefaults()
    val model = PageModel({ stored }, { loaded }) { stored = it }
    model.edited = model.edited.copy(worktree = true)
    assertFalse(model.isModified)
    // The file is read, with what the user chose earlier: the page shows it, and a change keeps it.
    stored = NewThreadDefaults(agentId = "codex", modelId = "gpt")
    loaded = true
    assertTrue(model.follow())
    model.edited = model.edited.copy(worktree = true)
    model.apply()
    assertEquals(NewThreadDefaults(agentId = "codex", modelId = "gpt", worktree = true), stored)
  }
}
