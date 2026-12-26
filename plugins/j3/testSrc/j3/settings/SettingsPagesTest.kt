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
import kotlinx.coroutines.delay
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
  fun `another agent takes no model or effort along, and the mode stays as chosen`() {
    val defaults = NewThreadDefaults("claude", "opus", "high", PermissionMode.FULL_ACCESS, true)
    assertEquals(defaults, withAgent(defaults, "claude", listOf(PermissionMode.SUPERVISED)))
    assertEquals(
      // Codex (P15D): the choice stays; a new thread resolves a mode the agent lacks when it is made.
      NewThreadDefaults("codex", null, null, PermissionMode.FULL_ACCESS, true), withAgent(defaults, "codex", listOf(PermissionMode.SUPERVISED, PermissionMode.AUTO)),
    )
    assertEquals(NewThreadDefaults(null, null, null, PermissionMode.FULL_ACCESS, true), withAgent(defaults, null, null))
    assertEquals(listOf(PermissionMode.SUPERVISED, PermissionMode.FULL_ACCESS), modeChoices(listOf(PermissionMode.SUPERVISED), PermissionMode.FULL_ACCESS).map { it.value })
    assertEquals(PermissionMode.entries - PermissionMode.PLAN, modeChoices(null, PermissionMode.SUPERVISED).map { it.value })
    assertEquals(listOf(null, true, false), WORKTREE_CHOICES.map { it.value })
  }

  @Test
  fun `Plan is never a permission of a new thread, it is where the thread starts`() {
    assertFalse(PermissionMode.PLAN in modeChoices(null, PermissionMode.PLAN).map { it.value })
    assertFalse(PermissionMode.PLAN in modeChoices(PermissionMode.entries, PermissionMode.SUPERVISED).map { it.value })
    // The board `DefaultMode` (section 2): a switch "Start in Plan" with its line under it, not a list.
    assertEquals("Start in Plan", START_IN_PLAN_SETTING)
    assertEquals("Only for an agent that has Plan; the mode above follows the plan.", START_IN_PLAN_NOTE)
    // The switch can be turned with no agent chosen, or one that has a plan mode.
    assertTrue(startInPlanOffered(null))
    assertTrue(startInPlanOffered(listOf(PermissionMode.PLAN, PermissionMode.SUPERVISED)))
    assertFalse(startInPlanOffered(listOf(PermissionMode.SUPERVISED)))
    // Codex on ca92015a4c: a stored "on" for an agent without Plan is shown as it acts, off.
    assertFalse(startInPlanShown(true, listOf(PermissionMode.SUPERVISED)))
    assertTrue(startInPlanShown(true, listOf(PermissionMode.PLAN)))
    assertTrue(startInPlanShown(true, null))
    assertFalse(startInPlanShown(false, null))
  }

  @Test
  fun `a stored default mode Plan becomes Supervised that starts in Plan`() {
    assertEquals(NewThreadDefaults("claude", permissionMode = PermissionMode.SUPERVISED, startInPlan = true), migrated(NewThreadDefaults("claude", permissionMode = PermissionMode.PLAN)))
    val plain = NewThreadDefaults("claude", permissionMode = PermissionMode.AUTO, startInPlan = true)
    assertEquals(plain, migrated(plain))
  }

  @Test
  fun `an agent without a plan mode takes no start in Plan along`() {
    val defaults = NewThreadDefaults("claude", startInPlan = true)
    assertEquals(false, withAgent(defaults, "custom:x", listOf(PermissionMode.SUPERVISED)).startInPlan)
    assertEquals(true, withAgent(defaults, "codex", listOf(PermissionMode.PLAN, PermissionMode.SUPERVISED)).startInPlan)
    assertEquals(true, withAgent(defaults, null, null).startInPlan)
  }

  @Test
  fun `the agent and model of a new thread are no choice, each agent with its own model, and the models its threads used`() {
    val agents = listOf("claude" to "Claude Code", "codex" to "Codex")
    // No threads: no choice, then each agent with the agent's own model.
    assertEquals(
      listOf((null to null) to AS_LAST_THREAD, ("claude" to null) to "Claude Code", ("codex" to null) to "Codex"),
      agentModelChoices(agents, emptyList(), null to null).map { it.value to it.label },
    )
    // Two models of one agent, newest first, named as the model picker names them.
    val threads = listOf(thread("claude", "opus", null, 1), thread("claude", "sonnet", null, 3), thread("codex", "gpt", null, 2), thread("claude", "opus", null, 4))
    val names = mapOf("opus" to "Opus 4", "sonnet" to "Sonnet 4")
    assertEquals(
      listOf(
        (null to null) to AS_LAST_THREAD, ("claude" to null) to "Claude Code", ("claude" to "opus") to "Claude Code · Opus 4", ("claude" to "sonnet") to "Claude Code · Sonnet 4",
        ("codex" to null) to "Codex", ("codex" to "gpt") to "Codex · gpt",
      ),
      agentModelChoices(agents, threads, null to null) { agent, model -> names[model].takeIf { agent == "claude" } }.map { it.value to it.label },
    )
    // A model of one thread alone is not offered for new threads.
    val own = thread("claude", "claude-opus-5-6", null, 5).copy(modelUnlisted = true)
    assertEquals(agentModelChoices(agents, threads, null to null), agentModelChoices(agents, threads + own, null to null))
    // What is stored stays in the list, also for an agent that is gone.
    assertEquals(("custom:gone" to "m1") to "custom:gone · m1 (not set up)", agentModelChoices(agents, threads, "custom:gone" to "m1").last().let { it.value to it.label })
    assertEquals(("custom:gone" to null) to "custom:gone (not set up)", agentModelChoices(agents, emptyList(), "custom:gone" to null).last().let { it.value to it.label })
    assertEquals(("codex" to "o3") to "Codex · o3", agentModelChoices(agents, threads, "codex" to "o3").let { list -> list.first { it.value == ("codex" to "o3") } }.let { it.value to it.label })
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
  fun `part 20 - a page that opens looks at the agents, and only a press of the user's starts an agent's program for its handshake`() = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      val a = agent("a")
      val asks = AtomicInteger()
      val looks = AtomicInteger()
      val there = java.util.concurrent.atomic.AtomicBoolean(true)
      val unchecked = AgentState(true, null, null, "sign-in not checked")
      val signedIn = AgentState(true, "1.0", true, "")
      val states = AgentStates(scope, { asks.incrementAndGet(); signedIn }, { listOf(a) }, look = { looks.incrementAndGet(); if (there.get()) unchecked else AgentState(false, null, null, "gone") })
      suspend fun settled(count: Int) = withTimeout(10_000) { while (looks.get() + asks.get() < count || states.checks.value["a"] !is AgentCheck.Known) delay(10) }
      // The welcome page, the Agents page, a picker: a look. Nothing is started.
      states.refresh()
      settled(1)
      assertEquals(AgentCheck.Known(unchecked), states.checks.value["a"])
      states.refresh("a", anew = true)
      settled(2)
      assertEquals(0 to 2, asks.get() to looks.get())
      // Try again, Check Again, a sign-in or an update that ended: the handshake.
      states.refresh("a", anew = true, handshake = true)
      settled(3)
      assertEquals(AgentCheck.Known(signedIn), states.checks.value["a"])
      assertEquals(1 to 2, asks.get() to looks.get())
      // A page that opens again looks again, and what the handshake found out stays while the program is still there.
      states.refresh()
      settled(4)
      assertEquals(AgentCheck.Known(signedIn), states.checks.value["a"])
      assertEquals(1 to 3, asks.get() to looks.get())
      // A program that has gone is said by the look.
      there.set(false)
      states.refresh()
      settled(5)
      assertEquals(AgentCheck.Known(AgentState(false, null, null, "gone")), states.checks.value["a"])
      assertEquals(1, asks.get())
    }
    finally {
      scope.cancel()
    }
  }

  @Test
  fun `part 20 - a row of an agent that was only looked at says so in plain words, and the ways to check and to sign in are there`() {
    val looked = AgentCheck.Known(AgentState(true, null, null, "sign-in not checked"))
    val codex = j3.agents.AGENT_CATALOG.first { it.id == "codex" }
    val row = catalogPageRow(codex, "Codex", looked, CliInfo("/opt/bin/codex", "2.1.4", located = false), emptySet())
    assertEquals("Ready · 2.1.4 · sign-in not checked", row.words)
    assertEquals(j3.agents.RowTone.GOOD, row.tone)
    // Configure has Check Again, which asks the program itself, and the sign-in in a terminal.
    assertEquals(listOf(AgentButton.CONFIGURE), row.actions.map { it.button })
    // The welcome page offers the sign-in for an agent that did not say it is signed in, and its use.
    val ready = j3.agents.Readiness("codex", CliInfo("/opt/bin/codex", "2.1.4", located = false).found("codex"), "2.1.4", null, looked.state)
    assertEquals(listOf(j3.welcome.WelcomeAction.SIGN_IN, j3.welcome.WelcomeAction.USE), j3.welcome.welcomeActions("codex", ready))
    assertEquals(WelcomeAgentRow("codex", "Codex", AgentDot.READY, "Found · 2.1.4 · sign-in not checked"), welcomeAgentRow("codex", "Codex", ready))
    // A picker claims nothing of a sign-in that was not checked.
    assertNull(j3.ui.chat.signInText(ready))
  }

  @Test
  fun `the welcome page's row of an agent says what is known - checking, ready, not signed in, not found with the reason`() {
    // The row the Agents page had before phase 10, which the welcome page keeps: the same cases under its new name.
    assertEquals(WelcomeAgentRow("a", "A", AgentDot.OFF, "Checking…"), welcomeAgentRow("a", "A", null))
    assertEquals(WelcomeAgentRow("a", "A", AgentDot.OFF, "Checking…"), welcomeAgentRow("a", "A", j3.agents.Readiness("a", null, null, null, null)))
    assertEquals(WelcomeAgentRow("a", "A", AgentDot.READY, "Found · signed in"), welcomeAgentRow("a", "A", j3.agents.Readiness("a", null, null, null, AgentState(true, "1.2", true, ""))))
    assertEquals(WelcomeAgentRow("a", "A", AgentDot.ATTENTION, "Found · not signed in"), welcomeAgentRow("a", "A", j3.agents.Readiness("a", null, null, null, AgentState(true, null, false, ""))))
    assertEquals(WelcomeAgentRow("a", "A", AgentDot.READY, "Found · sign-in not checked"), welcomeAgentRow("a", "A", j3.agents.Readiness("a", null, null, null, AgentState(true, null, null, ""))))
    assertEquals(
      WelcomeAgentRow("a", "A", AgentDot.OFF, "Not installed", "It is downloaded with the first thread."),
      welcomeAgentRow("a", "A", j3.agents.Readiness("a", null, null, null, AgentState(false, null, null, "It is downloaded with the first thread."))),
    )
  }

  @Test
  fun `an agent's row on the Agents page - checking, the vendor's program found or not, an agent of the user's, and the one that is part of j3`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
    val home = dir.toString()
    val path = java.nio.file.Files.createDirectories(dir.resolve("bin")).resolve("claude").also {
      java.nio.file.Files.writeString(it, "#!/bin/sh\n")
      it.toFile().setExecutable(true)
    }.toString()
    val claude = AgentShown("claude", "Claude Code")
    val mark = agentMark("claude", "Claude Code")
    val found = CliInfo(path, "2.4.1", located = false)
    val configure = listOf(AgentButton.CONFIGURE)
    fun known(found: Boolean, signedIn: Boolean?, detail: String = "") = AgentCheck.Known(AgentState(found, "0.112.0", signedIn, detail))
    // Checking: while the handshake runs, and while the program is still looked for.
    val checking = AgentRowView("claude", "Claude Code", mark, "Checking…", null, emptyList())
    assertEquals(checking, agentRow(claude, null, null, home))
    assertEquals(checking, agentRow(claude, AgentCheck.Checking, found, home))
    assertEquals(checking, agentRow(claude, known(true, true), null, home))
    // The vendor's program: its version, where it is, and one of the three phrases. Never the adapter's version, never a name.
    assertEquals(AgentRowView("claude", "Claude Code", mark, "2.4.1 · ~/bin/claude · signed in", AgentDot.READY, configure), agentRow(claude, known(true, true, "as someone"), found, home))
    assertEquals(AgentRowView("claude", "Claude Code", mark, "2.4.1 · ~/bin/claude · not signed in", AgentDot.ATTENTION, listOf(AgentButton.SIGN_IN) + configure), agentRow(claude, known(true, false), found, home))
    assertEquals(AgentRowView("claude", "Claude Code", mark, "2.4.1 · ~/bin/claude · sign-in not checked", AgentDot.READY, configure), agentRow(claude, known(true, null), found, home))
    assertEquals("2.4.1 · ~/bin/claude · the adapter did not start", agentRow(claude, known(false, null, "a program's own words"), found, home).line)
    val locate = listOf(AgentButton.LOCATE, AgentButton.INSTALL)
    assertEquals(AgentRowView("claude", "Claude Code", mark, "Not found on PATH", null, locate), agentRow(claude, known(true, true), CliInfo(null, null, false), home))
    assertEquals(AgentRowView("claude", "Claude Code", mark, "Not found at ~/gone/claude", null, locate), agentRow(claude, known(true, true), CliInfo("$home/gone/claude", null, true, gone = true), home))
    // An agent the user added: its command in the monospace face, or what is wrong with its program.
    val own = AgentShown("custom:opencode", "OpenCode", command = listOf("opencode", "acp"))
    val ownMark = agentMark("custom:opencode", "OpenCode")
    val ownButtons = listOf(AgentButton.CONFIGURE, AgentButton.REMOVE)
    assertEquals(AgentRowView("custom:opencode", "OpenCode", ownMark, "opencode acp", AgentDot.READY, ownButtons, mono = true), agentRow(own, known(true, null, "not started until a thread uses it"), null, home))
    assertEquals(AgentRowView("custom:opencode", "OpenCode", ownMark, "opencode was not found on PATH.", null, ownButtons), agentRow(own, known(false, null, "opencode was not found on PATH."), null, home))
    assertEquals(AgentRowView("custom:opencode", "OpenCode", ownMark, "Checking…", null, emptyList()), agentRow(own, AgentCheck.Checking, null, home))
    // An agent that is part of j3 has no program to find and nothing to set up.
    val replay = AgentShown("replay", "Replay")
    assertEquals(AgentRowView("replay", "Replay", agentMark("replay", "Replay"), "Part of j3", AgentDot.READY, emptyList()), agentRow(replay, known(true, null, "part of j3"), null, home))
  }

  @Test
  fun `the page lists the built-in agents and then the user's as the page holds them`() {
    val all = listOf(AgentShown("claude", "Claude Code"), AgentShown("replay", "Replay"), AgentShown("custom:a", "A", listOf("a")))
    // `A` was taken out on the page and `B` added: neither is set up yet, and the page says what it holds.
    val held = listOf(CustomAgent("custom:b", "B", listOf("b", "acp")))
    assertEquals(listOf(AgentShown("claude", "Claude Code"), AgentShown("replay", "Replay"), AgentShown("custom:b", "B", listOf("b", "acp"))), agentsShown(all, held))
    assertEquals(all.take(2), agentsShown(all, emptyList()))
  }

  @Test
  fun `P15D - an agent of the user whose command is a catalogue agent's is listed once, as that agent`() {
    val all = listOf(AgentShown("claude", "Claude Code"), AgentShown("opencode", "OpenCode"))
    val held = listOf(CustomAgent("custom:oc", "My OpenCode", listOf("opencode", "acp")), CustomAgent("custom:b", "B", listOf("b")))
    assertEquals(listOf(AgentShown("claude", "Claude Code"), AgentShown("opencode", "OpenCode"), AgentShown("custom:b", "B", listOf("b"))), agentsShown(all, held))
    assertEquals(listOf("claude", "codex", "opencode", "gemini", "cursor", "copilot", "grok", "antigravity", "custom:b"), pageRows(agentsShown(all, held), j3.agents.AGENT_CATALOG) { it.id })
  }

  @Test
  fun `Codex on b0788fc268 - an agent of the user's is listed under the id it is set up with, never under a built-in agent's`() {
    val all = listOf(AgentShown("claude", "Claude Code"))
    val held = listOf(CustomAgent("claude", "Mine", listOf("mine")), CustomAgent("custom:b", "B", listOf("b")), CustomAgent("b", "B again", listOf("b2")), CustomAgent(" ", "No id", listOf("x")), CustomAgent("custom:c", " ", listOf("c")), CustomAgent("custom:d", "D", emptyList()))
    assertEquals(
      listOf(AgentShown("claude", "Claude Code"), AgentShown("custom:claude", "Mine", listOf("mine")), AgentShown("custom:b", "B", listOf("b"))),
      agentsShown(all, held),
    )
    // The entry a row of the page stands for: found by the row's id, and never for a built-in agent's row.
    assertEquals(held[0], customOf(held, "custom:claude"))
    assertNull(customOf(held, "claude"))
    assertEquals(held[1], customOf(held, "custom:b"))
  }

  @Test
  fun `Codex on b0788fc268 - Sign In starts the program the user located, and the one on PATH when there is none or it has gone`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
    val program = java.nio.file.Files.createDirectories(dir.resolve("my bin")).resolve("codex").also {
      java.nio.file.Files.writeString(it, "#!/bin/sh\n")
      it.toFile().setExecutable(true)
    }.toString()
    val codex = j3.welcome.signInOf("codex")!!
    assertEquals("codex login", j3.welcome.signInLine(codex, null))
    assertEquals("'$program' login", j3.welcome.signInLine(codex, program))
    assertEquals("codex login", j3.welcome.signInLine(codex, dir.resolve("gone/codex").toString()))
    assertEquals("'$program'", j3.welcome.signInLine(j3.welcome.signInOf("claude")!!, program))
    // A quote in the path cannot end the word the shell reads.
    assertEquals("'/a'\\''b/codex' login", j3.welcome.signInLine(codex, "/a'b/codex", exists = { true }))
  }

  @Test
  fun `N90 - Apply leaves the agents that another window added, changed or took out`() {
    val a = CustomAgent("custom:a", "A", listOf("a"))
    val b = CustomAgent("custom:b", "B", listOf("b"))
    val c = CustomAgent("custom:c", "C", listOf("c"))
    // The page changed nothing of them: a program was located on it.
    assertEquals(listOf(a, c), editedCustom(listOf(a, c), listOf(a, b), listOf(a, b)))
    // It changed A and added C, and took B out; meanwhile B was changed and D was added.
    val d = CustomAgent("custom:d", "D", listOf("d"))
    assertEquals(listOf(a.copy(name = "A2"), d, c), editedCustom(listOf(a, b.copy(name = "B2"), d), listOf(a, b), listOf(a.copy(name = "A2"), c)))
    // Both windows added one with the same id: both are kept.
    assertEquals(listOf(a, CustomAgent("custom:a-2", "A", listOf("another"))), editedCustom(listOf(a), emptyList(), listOf(a.copy(command = listOf("another")))))
  }

  @Test
  fun `N90 - Apply writes only what the page changed`() {
    val claude = AgentProgram("claude", "/a/claude")
    val codex = AgentProgram("codex", "/a/codex")
    val other = AgentProgram("codex", "/b/codex")
    // The page opened with both, and changed Claude's. Meanwhile Codex's was taken out, or another one was stored.
    val held = listOf(AgentProgram("claude", "/new/claude"), codex)
    assertEquals(listOf(AgentProgram("claude", "/new/claude")), editedPrograms(listOf(claude), listOf(claude, codex), held))
    assertEquals(listOf(AgentProgram("claude", "/new/claude"), other), editedPrograms(listOf(claude, other), listOf(claude, codex), held))
    // Taken out and put in on the page.
    assertEquals(listOf(other), editedPrograms(listOf(claude, other), listOf(claude, codex), listOf(codex)))
    assertEquals(listOf(claude, codex), editedPrograms(listOf(claude), listOf(claude), listOf(claude, codex)))
    assertEquals(listOf(other), editedPrograms(listOf(other), listOf(codex), listOf(codex)), "nothing was changed")
  }

  @Test
  fun `the program the user located for an agent - looked up, set, changed and taken out`() {
    val none = emptyList<AgentProgram>()
    assertNull(programOf(none, "claude"))
    val one = withProgramOf(none, "claude", "/opt/bin/claude")
    assertEquals(listOf(AgentProgram("claude", "/opt/bin/claude")), one)
    assertEquals("/opt/bin/claude", programOf(one, "claude"))
    assertNull(programOf(one, "codex"))
    val two = withProgramOf(one, "codex", "/opt/bin/codex")
    assertEquals(listOf(AgentProgram("claude", "/opt/bin/claude"), AgentProgram("codex", "/opt/bin/codex")), two)
    assertEquals(listOf(AgentProgram("claude", "/usr/local/bin/claude"), AgentProgram("codex", "/opt/bin/codex")), withProgramOf(two, "claude", " /usr/local/bin/claude "))
    // No path, or a blank one, takes the entry out: the program is looked for on PATH again.
    assertEquals(listOf(AgentProgram("codex", "/opt/bin/codex")), withProgramOf(two, "claude", null))
    assertEquals(listOf(AgentProgram("codex", "/opt/bin/codex")), withProgramOf(two, "claude", "  "))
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
    for (command in listOf(listOf("my-agent", "--acp"), listOf("/Applications/My Agent/run", "it's", "", "a\"b", "back\\slash", "two  blanks"),
                          listOf("C:\\Program Files\\a\\agent.exe", "C:\\x\\", "C:\\my dir\\", "a\\\"b \\\\", "\\\\server\\share", "O'Brien"))) {
      for (windows in listOf(false, true)) assertEquals(command, parseCommandLine(commandLineText(command, windows), windows), commandLineText(command, windows))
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
  fun `the sections are those of the board that hold something real, in its order`() {
    assertEquals(listOf("Agents", "Worktrees", "Quick actions (j3.json)", "Permissions", "Git and pull requests", "Artifacts", "Browser", "Notifications", "Keymap", "Appearance", "Plugins"), SettingsPage.entries.map { it.title })
    assertEquals(
      listOf("j3.settings", "j3.settings.worktrees", "j3.settings.actions", "j3.settings.permissions", "j3.settings.git", "j3.settings.artifacts", "j3.settings.browser", "j3.settings.notifications", "preferences.keymap", "preferences.lookFeel", "j3.settings.plugins"),
      SettingsPage.entries.map { it.id },
    )
    assertEquals(SettingsPage.AGENTS, SettingsPage.named(" agents"))
    assertEquals(SettingsPage.KEYS, SettingsPage.named("Keys"))
    assertEquals(SettingsPage.KEYS, SettingsPage.named("keymap"))
    assertEquals(SettingsPage.QUICK_ACTIONS, SettingsPage.named("quick actions"))
    assertEquals(SettingsPage.QUICK_ACTIONS, SettingsPage.named("Quick actions (j3.json)"))
    assertEquals(SettingsPage.PLUGINS, SettingsPage.named("plugins"))
    // Old names land on something real: what General held is on Agents; About is an action now, and no section.
    assertEquals(SettingsPage.AGENTS, SettingsPage.named("general"))
    assertNull(SettingsPage.named("about"))
    assertNull(SettingsPage.named("editor"))
    // An old id of a page, as a link or a palette row of an earlier run may carry it.
    assertEquals(SettingsPage.AGENTS, SettingsPage.ofId("j3.settings.agents"))
    assertEquals(SettingsPage.AGENTS, SettingsPage.ofId("j3.settings"))
    assertEquals(SettingsPage.NOTIFICATIONS, SettingsPage.ofId("j3.settings.notifications"))
    assertNull(SettingsPage.ofId("j3.settings.about"))
    val about = aboutLines("1.0", "J3-263.1", "/Users/me/.j3")
    assertEquals("Version" to "1.0", about[0])
    assertEquals("Build" to "J3-263.1", about[1])
    assertEquals("Data" to "/Users/me/.j3", about[2])
    assertEquals("Version" to "J3-263.1", aboutLines("__MAJOR_VERSION__.__MINOR_VERSION__", "J3-263.1", "/h")[0])
  }

  @Test
  fun `the search over the sections looks at titles, at the settings' names and at what they can be set to`() {
    val all = SettingsPage.entries.toList()
    assertEquals(all, sectionsFor("", SETTING_ENTRIES))
    assertEquals(all, sectionsFor("  ", SETTING_ENTRIES))
    assertEquals(listOf(SettingsPage.NOTIFICATIONS), sectionsFor("sound", SETTING_ENTRIES))
    // Agents by what a new thread can work in, Worktrees by its title: in the list's order.
    assertEquals(listOf(SettingsPage.AGENTS, SettingsPage.WORKTREES), sectionsFor("worktree", SETTING_ENTRIES))
    assertEquals(listOf(SettingsPage.QUICK_ACTIONS), sectionsFor("J3.JSON", SETTING_ENTRIES))
    assertEquals(listOf(SettingsPage.KEYS), sectionsFor("keym", SETTING_ENTRIES))
    assertEquals(listOf(SettingsPage.PLUGINS), sectionsFor("marketplace", SETTING_ENTRIES))
    assertEquals(emptyList<SettingsPage>(), sectionsFor("zzz", SETTING_ENTRIES))
  }

  @Test
  fun `the dialog stands as the board draws it, and shows the first section a search leaves`() {
    // 1080 wide, 50 under the window's top, 40 above its bottom, centred.
    assertEquals(listOf(180, 50, 1080, 810), settingsBounds(1440, 900).toList())
    // A window narrower than that: 16 at each side.
    assertEquals(listOf(16, 50, 968, 610), settingsBounds(1000, 700).toList())
    assertEquals(SettingsPage.WORKTREES, sectionShown(SettingsPage.WORKTREES, listOf(SettingsPage.AGENTS, SettingsPage.WORKTREES)))
    assertEquals(SettingsPage.AGENTS, sectionShown(SettingsPage.KEYS, listOf(SettingsPage.AGENTS, SettingsPage.WORKTREES)))
    assertNull(sectionShown(SettingsPage.KEYS, emptyList()))
    assertEquals("Search settings", SETTINGS_SEARCH)
    assertEquals("Project settings live in j3.json, checked in. These are yours.", SETTINGS_FOOT.joinToString(""))
    assertEquals("j3.json", SETTINGS_FOOT[1])
    // The dim line beside a section's title, where the board or the plan gives one.
    assertEquals("The CLIs j3 drives. Sign-in stays in each CLI.", sectionLine(SettingsPage.AGENTS))
    assertEquals("What this project offers. Edit the file to change them.", sectionLine(SettingsPage.QUICK_ACTIONS))
    assertNull(sectionLine(SettingsPage.KEYS))
  }

  @Test
  fun `About shows the number of the build without the letters of another product before it`() {
    assertEquals(listOf("Version" to "1.0", "Build" to "263.7307.12"), aboutLines("1.0", buildShown("IC-263.7307.12"), "/h").take(2))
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
  fun `P15C - a picker asks only the agents never asked - one probe per agent for many threads`() = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      val asked = AtomicInteger()
      val a = agent("a")
      val b = agent("b")
      val states = AgentStates(scope, { asked.incrementAndGet(); AgentState(true, null, true, "") }, { listOf(a, b) })
      states.refresh(only = "a")
      withTimeout(10_000) { states.checks.first { it["a"] is AgentCheck.Known } }
      // Twenty pickers open: only b, never asked, is asked, and once.
      repeat(20) { states.refresh(unasked = true) }
      withTimeout(10_000) { states.checks.first { it["b"] is AgentCheck.Known } }
      repeat(20) { states.refresh(unasked = true) }
      kotlinx.coroutines.delay(300)
      assertEquals(2, asked.get())
    }
    finally {
      scope.cancel()
    }
  }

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
  fun `the vendor's program is looked for with the handshake, and asking anew while a question runs asks once more when it ends`() = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      val claude = AgentDefinition("claude", "Claude Code") { error("no connection is made") }
      val first = CompletableDeferred<AgentState>()
      val looked = AtomicInteger()
      val states = AgentStates(
        scope, { if (looked.get() == 1) first.await() else AgentState(true, null, true, "") }, { listOf(claude) },
        cli = { CliInfo("/bin/v${looked.incrementAndGet()}", null, located = false) },
      )
      states.refresh()
      assertEquals("/bin/v1", kotlinx.coroutines.withTimeoutOrNull(5_000) { states.clis.first { it["claude"] != null } }?.get("claude")?.path)
      // Asked again while the first question runs: nothing more. Asked anew (another program was located): once more, after the first.
      states.refresh("claude")
      states.refresh("claude", anew = true)
      states.refresh("claude", anew = true)
      assertEquals(1, looked.get())
      first.complete(AgentState(true, null, false, ""))
      val last = kotlinx.coroutines.withTimeoutOrNull(5_000) { states.checks.first { (it["claude"] as? AgentCheck.Known)?.state?.signedIn == true } }
      assertEquals(AgentCheck.Known(AgentState(true, null, true, "")), last?.get("claude"))
      assertEquals("/bin/v2", states.clis.value["claude"]?.path)
      assertEquals(2, looked.get())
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

  @Test
  fun `About and the welcome page are actions, found in Search, and the welcome page says where it is found again`() {
    val plugin = javaClass.classLoader.getResources("META-INF/plugin.xml").asSequence().map { it.readText() }.first { "<id>j3</id>" in it }
    assertTrue("""<action id="j3.About" class="j3.settings.AboutJ3Action" text="About j3"""" in plugin)
    assertTrue("""<action id="j3.ShowWelcome" class="j3.settings.ShowWelcomeAction" text="Show Welcome Page"""" in plugin)
    // The declarations follow the sections: no page of the old list is declared.
    assertTrue("j3.settings.about" !in plugin && "J3GeneralConfigurable" !in plugin && "j3.settings.agents" !in plugin)
    for (page in listOf(SettingsPage.AGENTS, SettingsPage.WORKTREES, SettingsPage.QUICK_ACTIONS, SettingsPage.NOTIFICATIONS)) {
      assertTrue("""<applicationConfigurable id="${page.id}"""" in plugin, page.title)
    }
    assertEquals(
      "Shown once, and again with \u201cShow Welcome Page\u201d in Search. \u201cSign in\u2026\u201d opens a terminal with the agent\u2019s own sign-in command.",
      j3.welcome.WELCOME_FOOT,
    )
  }

  @Test
  fun `the quick actions are read from a plain j3_json alone - a link in its place is not followed`() = j3.withTempHome { home ->
    val project = java.nio.file.Files.createDirectories(home.resolve("work/site"))
    val elsewhere = java.nio.file.Files.createDirectories(home.resolve("elsewhere"))
    java.nio.file.Files.writeString(elsewhere.resolve("j3.json"), """{"scripts":[{"name":"Other","command":"other-command"}]}""")
    fun thread(folder: java.nio.file.Path) = j3.threads.J3Thread("t", "Title", folder.toString(), "replay", null, j3.threads.ThreadState.IDLE, null, 0, 0)
    assertEquals(QuickActionsShown(listOf("site has no j3.json."), null), quickActionsOf(thread(project)).copy(folder = null, thread = null))
    java.nio.file.Files.createSymbolicLink(project.resolve("j3.json"), elsewhere.resolve("j3.json"))
    val linked = quickActionsOf(thread(project))
    assertEquals(listOf("j3.json of site is a link. j3 reads the file itself only."), linked.lines)
    assertNull(linked.file)
    java.nio.file.Files.delete(project.resolve("j3.json"))
    java.nio.file.Files.writeString(project.resolve("j3.json"), """{"scripts":[{"name":"Test","command":"npm test"}]}""")
    val plain = quickActionsOf(thread(project))
    assertEquals(listOf("Test \u2014 npm test"), plain.lines)
    assertEquals(project.resolve("j3.json"), plain.file)
    assertEquals(listOf("Open a thread of a project to see its quick actions."), quickActionsOf(null).lines)
  }
  @Test
  fun `issue 25 - each project's rows read both levels, and starting is Ask each time where the file names no level`() {
    val dir = java.nio.file.Files.createTempDirectory("j3-talk")
    try {
      val store = j3.talk.TalkStore(dir.resolve("talk.json"))
      assertTrue(store.setLevel("/w/shop", j3.talk.Level.ALLOWED))
      assertTrue(store.setStartLevel("/w/docs", j3.talk.Level.OFF))
      val rows = talkRowsOf(listOf("/w/shop", "/w/docs"), store)
      assertEquals(listOf(
        TalkRow("/w/shop", "shop", j3.talk.Level.ALLOWED, j3.talk.Level.ASK),
        TalkRow("/w/docs", "docs", j3.talk.Level.OFF, j3.talk.Level.OFF),
      ), rows)
      assertEquals(null, talkWarning(rows[0], TalkSetting.START))
      assertEquals(null, talkWarning(rows[0], TalkSetting.MESSAGE))
      // A file that cannot be read shows both rows off, and each row says that j3 cannot read it: not an ordinary Off.
      java.nio.file.Files.writeString(dir.resolve("talk.json"), "not json")
      val unread = talkRowsOf(listOf("/w/shop"), store).single()
      assertEquals(TalkRow("/w/shop", "shop", j3.talk.Level.OFF, j3.talk.Level.OFF, readable = false), unread)
      assertEquals(TALK_UNREADABLE_START, talkWarning(unread, TalkSetting.START))
      assertEquals(TALK_UNREADABLE_MESSAGE, talkWarning(unread, TalkSetting.MESSAGE))
    }
    finally {
      dir.toFile().deleteRecursively()
    }
  }

  @Test
  fun `issue 25 - the starting row stores only its own level`() {
    val dir = java.nio.file.Files.createTempDirectory("j3-talk")
    try {
      val store = j3.talk.TalkStore(dir.resolve("talk.json"))
      assertTrue(store.setLevel("/w/shop", j3.talk.Level.ASK))
      val row = talkRowsOf(listOf("/w/shop"), store).single()
      assertTrue(storeTalkPick(store, row, TalkSetting.START, j3.talk.Level.ALLOWED))
      assertEquals(j3.talk.Level.ALLOWED, store.startLevel("/w/shop"))
      assertEquals(j3.talk.Level.ASK, store.level("/w/shop"))
      assertTrue(storeTalkPick(store, row, TalkSetting.MESSAGE, j3.talk.Level.OFF))
      assertEquals(j3.talk.Level.OFF, store.level("/w/shop"))
      assertEquals(j3.talk.Level.ALLOWED, store.startLevel("/w/shop"))
    }
    finally {
      dir.toFile().deleteRecursively()
    }
  }
  private fun <T> withTalk(body: (java.nio.file.Path, CoroutineScope) -> T): T {
    val dir = java.nio.file.Files.createTempDirectory("j3-talk")
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      return body(dir.resolve("talk.json"), scope)
    }
    finally {
      scope.cancel()
      dir.toFile().deleteRecursively()
    }
  }

  @Test
  fun `refresh each project only after its messaging or starting level is saved`() = withTalk { file, scope ->
    val refreshed = java.util.concurrent.CopyOnWriteArrayList<Pair<j3.talk.Level, j3.talk.Level>>()
    val store = j3.talk.TalkStore(file)
    val row = TalkRow("/w/shop", "shop", j3.talk.Level.OFF)
    val settings = TalkSettings(scope, { listOf(row.project) }, { store }, changed = { project ->
      refreshed += store.level(project) to store.startLevel(project)
    }) { target, pick, setting, level ->
      level != j3.talk.Level.ASK && storeTalkPick(target, pick, setting, level)
    }
    settings.pick(row, TalkSetting.MESSAGE, j3.talk.Level.ALLOWED)
    settings.pick(row, TalkSetting.MESSAGE, j3.talk.Level.ASK)
    settings.pick(row, TalkSetting.START, j3.talk.Level.OFF)
    runBlocking { withTimeout(10_000) { settings.handled.first { it == 3 } } }
    assertEquals(listOf(j3.talk.Level.ALLOWED to j3.talk.Level.ASK, j3.talk.Level.ALLOWED to j3.talk.Level.OFF), refreshed.toList())
  }

  @Test
  fun `issue 25 - presses on the setting are stored in the order they were made, the last one wins`() = withTalk { file, scope ->
    val order = java.util.Collections.synchronizedList(ArrayList<j3.talk.Level>())
    val first = AtomicInteger()
    val settings = TalkSettings(scope, { listOf("/w/shop") }, { j3.talk.TalkStore(file) }, Dispatchers.IO) { store, row, setting, level ->
      // The first write is slow: a later press must still be stored after it.
      if (first.getAndIncrement() == 0) Thread.sleep(300)
      order += level
      storeTalkPick(store, row, setting, level)
    }
    val row = TalkRow("/w/shop", "shop", j3.talk.Level.OFF)
    settings.pick(row, TalkSetting.START, j3.talk.Level.ALLOWED)
    settings.pick(row, TalkSetting.START, j3.talk.Level.OFF)
    runBlocking { withTimeout(10_000) { settings.handled.first { it == 2 } } }
    assertEquals(listOf(j3.talk.Level.ALLOWED, j3.talk.Level.OFF), order.toList())
    assertEquals(j3.talk.Level.OFF, j3.talk.TalkStore(file).startLevel("/w/shop"))
    assertEquals(j3.talk.Level.OFF, settings.rows.value.single().start)
  }

  @Test
  fun `issue 25 - a press that was not stored says so on its row, and the next stored press takes that away`() = withTalk { file, scope ->
    java.nio.file.Files.writeString(file, "not json")
    val settings = TalkSettings(scope, { listOf("/w/shop") }, { j3.talk.TalkStore(file) }, Dispatchers.IO)
    val row = TalkRow("/w/shop", "shop", j3.talk.Level.OFF)
    settings.pick(row, TalkSetting.START, j3.talk.Level.ALLOWED)
    runBlocking { withTimeout(10_000) { settings.handled.first { it == 1 } } }
    val failed = settings.rows.value.single()
    assertEquals(setOf(TalkSetting.START), failed.notStored)
    assertEquals(j3.talk.Level.OFF, failed.start)
    // The file cannot be read: that is what the row says first.
    assertEquals(TALK_UNREADABLE_START, talkWarning(failed, TalkSetting.START))
    assertEquals(TALK_NOT_STORED, talkWarning(failed.copy(readable = true), TalkSetting.START))
    assertEquals(null, talkWarning(failed.copy(readable = true), TalkSetting.MESSAGE))
    java.nio.file.Files.delete(file)
    settings.pick(row, TalkSetting.START, j3.talk.Level.ALLOWED)
    runBlocking { withTimeout(10_000) { settings.handled.first { it == 2 } } }
    assertEquals(TalkRow("/w/shop", "shop", j3.talk.Level.OFF, j3.talk.Level.ALLOWED), settings.rows.value.single())
  }
  @Test
  fun `issue 25 - each setting of each project keeps its own not-stored warning until a press of it is stored`() = withTalk { file, scope ->
    val failing = java.util.concurrent.atomic.AtomicBoolean(true)
    val settings = TalkSettings(scope, { listOf("/w/shop", "/w/docs") }, { j3.talk.TalkStore(file) }, Dispatchers.IO) { store, row, setting, level ->
      !failing.get() && storeTalkPick(store, row, setting, level)
    }
    val shop = TalkRow("/w/shop", "shop", j3.talk.Level.OFF)
    val docs = TalkRow("/w/docs", "docs", j3.talk.Level.OFF)
    settings.pick(shop, TalkSetting.MESSAGE, j3.talk.Level.ALLOWED)
    settings.pick(shop, TalkSetting.START, j3.talk.Level.ALLOWED)
    settings.pick(docs, TalkSetting.START, j3.talk.Level.OFF)
    runBlocking { withTimeout(10_000) { settings.handled.first { it == 3 } } }
    fun warnings() = settings.rows.value.associate { it.project to listOf(talkWarning(it, TalkSetting.MESSAGE), talkWarning(it, TalkSetting.START)) }
    assertEquals(mapOf("/w/shop" to listOf(TALK_NOT_STORED, TALK_NOT_STORED), "/w/docs" to listOf(null, TALK_NOT_STORED)), warnings())
    // A stored press clears only its own project and setting.
    failing.set(false)
    settings.pick(shop, TalkSetting.START, j3.talk.Level.ALLOWED)
    runBlocking { withTimeout(10_000) { settings.handled.first { it == 4 } } }
    assertEquals(mapOf("/w/shop" to listOf(TALK_NOT_STORED, null), "/w/docs" to listOf(null, TALK_NOT_STORED)), warnings())
  }
}
