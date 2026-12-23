package j3.ui.chat

import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.ui.ProjectChoice
import j3.ui.SCRATCH_PROJECT
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NewThreadRowTest {
  private fun thread(project: String = "/code/app", agent: String = "claude", worktree: Boolean = false, base: String? = null, createdAt: Long = 1) =
    J3Thread("t", "New thread", project, agent, null, ThreadState.IDLE, null, createdAt, createdAt, wantsWorktree = worktree, baseBranch = base)

  private val switcher = listOf(ProjectChoice(null, "All projects", 3), ProjectChoice("/code/app", "app", 2), ProjectChoice("/code/site", "site", 0), ProjectChoice(SCRATCH_PROJECT, "Scratch", 1))
  private val agents = listOf("claude" to "Claude Code", "replay" to "Replay")

  private fun choices(thread: J3Thread, hasMessages: Boolean = false, isRepository: Boolean = true, branches: List<String> = listOf("main", "release"), scratch: Boolean = false) =
    newThreadChoices(thread, hasMessages, switcher, isRepository, branches, scratch, agents)

  @Test
  fun `the row offers the switcher's projects without All projects, and No project`() {
    val row = choices(thread())
    assertEquals(listOf("/code/app" to "app", "/code/site" to "site", SCRATCH_PROJECT to "No project"), row.projects.map { it.path to it.name })
    assertEquals("/code/app", row.project)
    assertEquals(agents, row.agents)
    assertEquals("claude", row.agentId)
    assertEquals(false, row.locked)
    // A project the switcher does not know yet is still on the list: it is the one the thread has.
    val other = choices(thread(project = "/code/other/"))
    assertEquals("/code/other", other.project)
    assertEquals(listOf("app", "other", "site", "No project"), other.projects.map { it.name })
  }

  @Test
  fun `a folder that is not a repository is not offered a worktree, whatever the thread says`() {
    val row = choices(thread(worktree = true, base = "release"), isRepository = false, branches = emptyList())
    assertEquals(false, row.canWorktree)
    assertEquals(false, row.worktree)
    assertEquals(emptyList<String>(), row.baseBranches)
    assertEquals(null, row.baseBranch)
  }

  @Test
  fun `a repository offers a worktree and, for one, the branch to start from`() {
    val checkout = choices(thread())
    assertEquals(true to false, checkout.canWorktree to checkout.worktree)
    assertEquals(null, checkout.baseBranch)
    val worktree = choices(thread(worktree = true, base = "release"))
    assertEquals(true to true, worktree.canWorktree to worktree.worktree)
    assertEquals(listOf("main", "release"), worktree.baseBranches)
    assertEquals("release", worktree.baseBranch)
    // A branch that is gone is not shown as chosen: the worktree starts from where the checkout is.
    assertEquals(null, choices(thread(worktree = true, base = "deleted")).baseBranch)
  }

  @Test
  fun `a thread without a project shows No project and no worktree`() {
    val row = choices(thread(project = "/home/.j3/scratch/2026-11-27-abc", worktree = true), scratch = true)
    assertEquals(SCRATCH_PROJECT, row.project)
    assertEquals(false, row.canWorktree)
    assertEquals(false, row.worktree)
    assertEquals(listOf("app", "site", "No project"), row.projects.map { it.name })
  }

  @Test
  fun `the row is locked once the thread has a message`() {
    assertEquals(true, choices(thread(), hasMessages = true).locked)
  }

  @Test
  fun `a locked row reads as one line`() {
    assertEquals("app · This checkout · Claude Code", lockedRowText(choices(thread(), hasMessages = true)))
    assertEquals("app · New worktree from release · Claude Code", lockedRowText(choices(thread(worktree = true, base = "release"), hasMessages = true)))
    assertEquals("app · New worktree · Claude Code", lockedRowText(choices(thread(worktree = true), hasMessages = true)))
    assertEquals("No project · Replay", lockedRowText(choices(thread(project = "/s/x", agent = "replay"), hasMessages = true, scratch = true)))
    assertEquals("app · Claude Code", lockedRowText(choices(thread(), hasMessages = true, isRepository = false)))
  }

  @Test
  fun `what New carries over is checked against the folder as it is now`() {
    val carried = NewThreadStart("/code/site", "replay", true, "release")
    assertEquals(carried, checkedDefaults(carried, isRepository = true, branches = listOf("main", "release")))
    // The branch is gone: a worktree still, from where the checkout is.
    assertEquals(carried.copy(baseBranch = null), checkedDefaults(carried, isRepository = true, branches = listOf("main")))
    // No longer a repository: no worktree, and no branch to start one from.
    assertEquals(NewThreadStart("/code/site", "replay", false, null), checkedDefaults(carried, isRepository = false, branches = emptyList()))
    assertEquals(NewThreadStart(null, "replay", false, null), checkedDefaults(carried.copy(project = null), isRepository = true, branches = listOf("release")))
  }

  @Test
  fun `a base that j3 recorded for the last thread is not the base of the next one`() {
    val known = setOf("replay")
    // The user picked "where the checkout is", and j3 noted the branch the checkout was on then.
    val recorded = thread(project = "/code/site", agent = "replay", worktree = true, base = "main", createdAt = 9).copy(baseRecorded = true)
    assertEquals(NewThreadStart("/code/site", "replay", true, null, permissionMode = j3.permissions.PermissionMode.AUTO), newThreadDefaults(listOf(recorded), null, known, isScratch = { false }))
    // A base that the user picked is taken over, as before.
    assertEquals(NewThreadStart("/code/site", "replay", true, "main", permissionMode = j3.permissions.PermissionMode.AUTO), newThreadDefaults(listOf(recorded.copy(baseRecorded = false)), null, known, isScratch = { false }))
  }

  @Test
  fun newUsesTheVisibleProjectBeforeTheMostRecentOne() {
    val selected = thread("/code/j3", createdAt = 1).copy(id = "front", worktreePath = "/other/j3")
    val recent = thread("/code/PaperSpace", createdAt = 9).copy(id = "recent")
    val all = listOf(selected, recent)
    fun target(filter: String?, visible: String?) = newThreadProject(filter, visible, all) { false }
    val project = target(null, "front")
    assertEquals("/code/j3", newThreadDefaults(all, project, setOf("claude"), isScratch = { false }).project)
    assertEquals("/code/PaperSpace", target("/code/PaperSpace", "front"))
    assertEquals(SCRATCH_PROJECT, target(SCRATCH_PROJECT, "front"))
    assertEquals(SCRATCH_PROJECT, newThreadProject(null, "front", all) { it == selected.projectPath })
    assertEquals(null, target(null, "removed"))
    assertEquals(null, target(null, null))
  }

  @Test
  fun `New starts where the switcher is, else where the last thread was, else with no project`() {
    val last = thread(project = "/code/site", agent = "replay", worktree = true, base = "release", createdAt = 9)
    val older = thread(project = "/code/app", agent = "claude", createdAt = 3)
    val all = listOf(older, last)
    val known = setOf("claude", "replay")
    // The switcher's choice wins; the worktree choice belongs to the project it was made for.
    assertEquals(NewThreadStart("/code/app", "replay", false, null, permissionMode = j3.permissions.PermissionMode.AUTO), newThreadDefaults(all, "/code/app", known, isScratch = { false }))
    assertEquals(NewThreadStart("/code/site", "replay", true, "release", permissionMode = j3.permissions.PermissionMode.AUTO), newThreadDefaults(all, null, known, isScratch = { false }))
    assertEquals(NewThreadStart("/code/site", "replay", true, "release", permissionMode = j3.permissions.PermissionMode.AUTO), newThreadDefaults(all, "/code/site/", known, isScratch = { false }))
    assertEquals(NewThreadStart(null, "replay", false, null, permissionMode = j3.permissions.PermissionMode.AUTO), newThreadDefaults(all, SCRATCH_PROJECT, known, isScratch = { false }))
    // The last thread had no project: neither has this one, in a folder of its own.
    assertEquals(NewThreadStart(null, "replay", false, null, permissionMode = j3.permissions.PermissionMode.AUTO), newThreadDefaults(all, null, known, isScratch = { it == "/code/site" }))
    assertEquals(NewThreadStart(null, "claude", false, null, permissionMode = j3.permissions.PermissionMode.AUTO, agentChosen = false), newThreadDefaults(emptyList(), null, known, isScratch = { false }))
    // An agent that no longer exists is not carried over.
    assertEquals("claude", newThreadDefaults(all, null, setOf("claude"), isScratch = { false }).agentId)
  }

  private fun ready(id: String, version: String?, found: j3.agents.ProgramFound? = null): j3.agents.Readiness {
    val program = j3.agents.ProgramFound.There(j3.agents.InstalledProgram(id, "/x/$id", "/x/$id", j3.agents.FileMark("/x/$id", 1, 1), located = false, script = false))
    return j3.agents.Readiness(id, found ?: program, version, j3.agents.minimumOf(id), j3.agents.AgentState(true, null, false, ""))
  }

  @Test
  fun `N90 - with nothing chosen and no thread, new threads start with the first accepted agent that is on`() {
    val known = setOf("claude", "codex", "gemini", "replay")
    fun first(ready: List<j3.agents.Readiness>, hidden: Set<String> = emptySet(), threads: List<J3Thread> = emptyList(), chosen: String? = null) =
      newThreadDefaults(threads, null, known, isScratch = { false }, chosen = j3.settings.NewThreadDefaults(agentId = chosen), ready = ready.associateBy { it.agentId }, hidden = hidden)
        .let { it.agentId to it.agentChosen }
    val noClaude = ready("claude", null, j3.agents.ProgramFound.Missing)
    // An empty computer: the first one stands in, and nobody chose it.
    assertEquals("claude" to false, first(emptyList()))
    assertEquals("claude" to false, first(listOf(noClaude, ready("codex", "0.160.0"))), "missing, and too old")
    // One accepted. That it is not signed in does not count.
    assertEquals("gemini" to true, first(listOf(noClaude, ready("codex", "0.160.0"), ready("gemini", "0.60.0"))))
    assertEquals("claude" to true, first(listOf(ready("gemini", "0.60.0"), ready("claude", "2.1.357"))), "the order is the list's")
    // Turned off.
    assertEquals("gemini" to true, first(listOf(ready("claude", "2.1.357"), ready("gemini", "0.60.0")), hidden = setOf("claude")))
    assertEquals("claude" to false, first(listOf(ready("claude", "2.1.357")), hidden = setOf("claude")))
    // Chosen, or the last thread's: it stays, though it is missing.
    assertEquals("claude" to true, first(listOf(noClaude, ready("gemini", "0.60.0")), chosen = "claude"))
    assertEquals("codex" to true, first(listOf(ready("claude", "2.1.357")), threads = listOf(thread(project = "/a", agent = "codex", createdAt = 1))))
  }

  @Test
  fun `N90 - the first accepted agent is known only once each one before it was looked at`() {
    val order = listOf("claude", "codex", "gemini", "replay")
    fun known(vararg ready: j3.agents.Readiness, hidden: Set<String> = emptySet()) = firstIsKnown(order, ready.associateBy { it.agentId }, hidden)
    val codex = ready("codex", "0.179.0")
    assertFalse(known(codex), "a slow Claude Code can still be the first")
    assertTrue(known(codex, hidden = setOf("claude")))
    assertTrue(known(codex, ready("claude", null, j3.agents.ProgramFound.Missing)))
    assertFalse(known(ready("claude", "2.1.357").copy(check = null)), "whether it is an agent is still asked")
    assertTrue(known(ready("claude", "2.1.357")))
    assertFalse(known(ready("claude", "2.1.290"), ready("codex", "0.160.0")))
    assertTrue(known(ready("claude", "2.1.290"), ready("codex", "0.160.0"), ready("gemini", null, j3.agents.ProgramFound.Missing)))
  }

  private val modes = mapOf(
    "claude" to j3.permissions.PermissionMode.entries.toList(),
    "replay" to listOf(j3.permissions.PermissionMode.SUPERVISED, j3.permissions.PermissionMode.AUTO_ACCEPT_EDITS, j3.permissions.PermissionMode.FULL_ACCESS),
  )

  private fun started(threads: List<J3Thread>, inFront: String?, chosen: j3.settings.NewThreadDefaults, known: Set<String> = setOf("claude", "replay")) =
    newThreadDefaults(threads, inFront, known, isScratch = { false }, chosen = chosen, modesOf = { modes[it].orEmpty() })

  @Test
  fun `a new thread starts with what the settings say`() {
    val last = thread(project = "/code/app", agent = "replay", worktree = false, createdAt = 5)
    val chosen = j3.settings.NewThreadDefaults("claude", "opus", "high", j3.permissions.PermissionMode.AUTO, worktree = true)
    assertEquals(
      NewThreadStart("/code/app", "claude", true, null, "opus", "high", j3.permissions.PermissionMode.AUTO),
      started(listOf(last), null, chosen),
    )
    // Without a project there is no worktree; the rest holds.
    assertEquals(NewThreadStart(null, "claude", false, null, "opus", "high", j3.permissions.PermissionMode.AUTO), started(listOf(last), SCRATCH_PROJECT, chosen))
  }

  @Test
  fun `with no agent chosen in the settings a new thread has the agent used last, and that agent's own model and effort`() {
    val last = thread(project = "/code/app", agent = "replay", createdAt = 5)
    assertEquals(
      NewThreadStart("/code/app", "replay", false, null, null, null, j3.permissions.PermissionMode.AUTO_ACCEPT_EDITS),
      started(listOf(last), null, j3.settings.NewThreadDefaults(null, "opus", "high", j3.permissions.PermissionMode.AUTO_ACCEPT_EDITS)),
    )
  }

  @Test
  fun `an agent of the settings that is not there gives the agent used last, without the model and effort chosen for the other`() {
    val last = thread(project = "/code/app", agent = "replay", createdAt = 5)
    assertEquals(
      NewThreadStart("/code/app", "replay", false, null, null, null, j3.permissions.PermissionMode.AUTO_ACCEPT_EDITS),
      started(listOf(last), null, j3.settings.NewThreadDefaults("custom:gone", "its-model", "high")),
    )
  }

  @Test
  fun `P15D - Auto that the agent does not have gives Auto-accept edits, any other mode it lacks Supervised`() {
    val chosen = j3.settings.NewThreadDefaults("replay", permissionMode = j3.permissions.PermissionMode.AUTO)
    assertEquals(j3.permissions.PermissionMode.AUTO_ACCEPT_EDITS, started(emptyList(), null, chosen).permissionMode)
    assertEquals(j3.permissions.PermissionMode.SUPERVISED, started(emptyList(), null, chosen.copy(permissionMode = j3.permissions.PermissionMode.AUTO_ACCEPT_EDITS), known = setOf("claude", "replay")).permissionMode.let {
      j3.ui.chat.newThreadDefaults(emptyList(), null, setOf("replay"), isScratch = { false }, chosen = chosen.copy(permissionMode = j3.permissions.PermissionMode.FULL_ACCESS, permissionModeChosen = true), modesOf = { listOf(j3.permissions.PermissionMode.SUPERVISED) }).permissionMode
    })
    assertEquals(j3.permissions.PermissionMode.FULL_ACCESS, started(emptyList(), null, chosen.copy(permissionMode = j3.permissions.PermissionMode.FULL_ACCESS)).permissionMode)
  }

  @Test
  fun `start in Plan of the settings gives Plan with the chosen mode kept for after it, for an agent that has Plan`() {
    val chosen = j3.settings.NewThreadDefaults("claude", permissionMode = j3.permissions.PermissionMode.AUTO_ACCEPT_EDITS, startInPlan = true)
    val start = started(emptyList(), null, chosen)
    assertEquals(j3.permissions.PermissionMode.PLAN, start.permissionMode)
    assertEquals(j3.permissions.PermissionMode.AUTO_ACCEPT_EDITS, start.modeBeforePlan)
    // An agent without a plan mode starts in its mode.
    val replay = started(emptyList(), null, chosen.copy(agentId = "replay"))
    assertEquals(j3.permissions.PermissionMode.AUTO_ACCEPT_EDITS, replay.permissionMode)
    assertEquals(null, replay.modeBeforePlan)
    assertEquals(null, started(emptyList(), null, chosen.copy(startInPlan = false)).modeBeforePlan)
  }

  @Test
  fun `the worktree of the settings is asked for in every project, and the branch of the last thread only in its own`() {
    val last = thread(project = "/code/site", agent = "claude", worktree = true, base = "release", createdAt = 5)
    val chosen = j3.settings.NewThreadDefaults(worktree = true)
    assertEquals(NewThreadStart("/code/site", "claude", true, "release", permissionMode = j3.permissions.PermissionMode.AUTO), started(listOf(last), null, chosen))
    assertEquals(NewThreadStart("/code/app", "claude", true, null, permissionMode = j3.permissions.PermissionMode.AUTO), started(listOf(last), "/code/app", chosen))
    // This checkout is the choice: the last thread's worktree is not carried over.
    assertEquals(NewThreadStart("/code/site", "claude", false, null, permissionMode = j3.permissions.PermissionMode.AUTO), started(listOf(last), null, j3.settings.NewThreadDefaults(worktree = false)))
    // No choice: as the last thread of the project.
    assertEquals(NewThreadStart("/code/site", "claude", true, "release", permissionMode = j3.permissions.PermissionMode.AUTO), started(listOf(last), null, j3.settings.NewThreadDefaults()))
    assertEquals(NewThreadStart("/code/app", "claude", false, null, permissionMode = j3.permissions.PermissionMode.AUTO), started(listOf(last), "/code/app", j3.settings.NewThreadDefaults()))
  }

  @Test
  fun `the place is two fixed choices with git, the words this folder without, and waits for a clone`() {
    assertEquals(PlaceParts(PlaceKind.CHOICE, on = "main"), placeParts(choices(thread()).copy(checkoutBranch = "main"), cloning = false))
    // On a branch that cannot be told, the word and the branch are not drawn.
    assertEquals(PlaceParts(PlaceKind.CHOICE), placeParts(choices(thread()), cloning = false))
    assertEquals(PlaceParts(PlaceKind.CHOICE, from = true), placeParts(choices(thread(worktree = true)).copy(checkoutBranch = "main"), cloning = false))
    assertEquals(PlaceParts(PlaceKind.THIS_FOLDER), placeParts(choices(thread(), isRepository = false, branches = emptyList()), cloning = false))
    assertEquals(PlaceParts(PlaceKind.NONE), placeParts(choices(thread(project = "/s/x"), scratch = true), cloning = false))
    assertEquals(PlaceParts(PlaceKind.CLONING), placeParts(choices(thread(), isRepository = false, branches = emptyList()), cloning = true))
  }

  @Test
  fun `a folder whose git could not be read has no place to choose, and is not said to have no git`() {
    val unread = choices(thread(worktree = true), isRepository = false, branches = emptyList()).copy(gitUnread = true)
    assertEquals(PlaceParts(PlaceKind.UNREAD), placeParts(unread, cloning = false))
    // A clone that runs comes first, and a thread without a project has no git to read.
    assertEquals(PlaceParts(PlaceKind.CLONING), placeParts(unread, cloning = true))
    assertEquals(PlaceParts(PlaceKind.NONE), placeParts(choices(thread(project = "/s/x"), scratch = true).copy(gitUnread = true), cloning = false))
  }
}
