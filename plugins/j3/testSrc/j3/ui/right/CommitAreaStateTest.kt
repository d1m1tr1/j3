package j3.ui.right

import j3.git.CommitResult
import j3.git.CommitSelection
import j3.git.CommitState
import j3.ui.kit.KitColor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CommitAreaStateTest {
  private val two = CommitSelection(listOf("a.kt"), listOf("new.kt"), null)
  private val none = CommitSelection(emptyList(), emptyList(), null)

  private fun area(
    scope: ChangeScope = ChangeScope.THIS_TURN, scratch: Boolean = false, selection: CommitSelection = two, message: String = "fix", amend: Boolean = false,
    amendRefusal: String? = null, turnRuns: Boolean = false, branch: String? = "j3/paste-fix", state: CommitState = CommitState.Idle,
  ) = commitAreaState(scope, scratch, selection, message, amend, amendRefusal, turnRuns, branch, state)

  @Test
  fun `the area is drawn in every scope but Branch, and not for a thread with no project`() {
    for (scope in listOf(ChangeScope.THIS_TURN, ChangeScope.SINCE_START, ChangeScope.UNCOMMITTED)) assertTrue(area(scope).shown, scope.name)
    assertFalse(area(ChangeScope.BRANCH).shown)
    assertFalse(area(scratch = true).shown)
    assertFalse(area(ChangeScope.BRANCH).commit)
  }

  @Test
  fun `a message and a file make a commit`() {
    assertEquals(CommitAreaState(shown = true, commit = true, pushShown = true, amend = true, note = null, problem = false, running = false), area())
  }

  @Test
  fun `a blank message makes none, and the button says so`() {
    val blank = area(message = " \n")
    assertFalse(blank.commit)
    assertNull(blank.note)
    assertEquals("Commit: write a commit message first", blank.whyNot)
  }

  @Test
  fun `a list with nothing uncommitted makes none, unless Amend is ticked`() {
    val empty = area(selection = none)
    assertEquals(listOf(false, "Nothing to commit.", false, "Commit: nothing to commit. No listed file has an uncommitted change"), listOf(empty.commit, empty.note, empty.problem, empty.whyNot))
    val amended = area(selection = none, amend = true)
    assertEquals(listOf<Any?>(true, null), listOf(amended.commit, amended.note))
  }

  @Test
  fun `a list that is cut off makes none, and says why`() {
    val cut = area(selection = CommitSelection(emptyList(), emptyList(), "The list is cut off, so j3 does not commit from it. Commit in a terminal."))
    assertEquals(listOf(false, "The list is cut off, so j3 does not commit from it. Commit in a terminal.", true), listOf(cut.commit, cut.note, cut.problem))
  }

  @Test
  fun `a last commit that is not amended is said only while Amend is ticked`() {
    val refusal = "The last commit is already on a remote, so j3 does not amend it."
    assertEquals(listOf(false, refusal, true, "Commit: $refusal"), area(amend = true, amendRefusal = refusal).let { listOf(it.commit, it.note, it.problem, it.whyNot) })
    assertEquals(listOf<Any?>(true, null), area(amend = false, amendRefusal = refusal).let { listOf(it.commit, it.note) })
  }

  @Test
  fun `a running turn does not turn the commit off, and the note says the files may still change`() {
    val during = area(turnRuns = true)
    assertEquals(listOf(true, "A turn is running. Files can still change.", false), listOf(during.commit, during.note, during.problem))
    // A reason the buttons are off comes before it.
    assertEquals("Nothing to commit.", area(turnRuns = true, selection = none).note)
  }

  @Test
  fun `while a commit runs the buttons and Amend are off, and the note says so`() {
    val running = area(state = CommitState.Running)
    assertEquals(CommitAreaState(true, commit = false, pushShown = true, amend = false, note = "Committing…", problem = false, running = true, whyNot = "Commit: a commit of this thread is running. Wait until it ends, or stop it"), running)
  }

  @Test
  fun `what the last commit did comes first in the note`() {
    assertEquals("Committed 2 files to j3/paste-fix as 74145a5." to false, area(state = CommitState.Done("Committed 2 files to j3/paste-fix as 74145a5."), selection = none).let { it.note to it.problem })
    assertEquals("The commit was refused. git or a hook said:\nno" to true, area(state = CommitState.Failed("The commit was refused. git or a hook said:\nno"), turnRuns = true).let { it.note to it.problem })
    // A failed commit can be tried again.
    assertTrue(area(state = CommitState.Failed("x")).commit)
  }

  @Test
  fun `Commit and Push is drawn only for a thread with a branch of its own`() {
    assertTrue(area(branch = "j3/paste-fix").pushShown)
    assertFalse(area(branch = null).pushShown)
  }

  @Test
  fun `the buttons say what they do with their keys, and why they cannot`() {
    assertEquals("Commit the selected changes (⌘K)" to "Commit, then choose where to push (⌥⌘K)", commitTooltips(area(), "⌘K", "⌥⌘K"))
    assertEquals("Commit the selected changes" to "Commit, then choose where to push", commitTooltips(area(), "", ""))
    assertEquals("Commit: write a commit message first" to "Commit and Push: write a commit message first", commitTooltips(area(message = ""), "⌘K", "⌥⌘K"))
  }

  @Test
  fun `a push is asked for only after a commit that was made with Commit and Push`() {
    val done = CommitResult.Done("74145a5", "j3/paste-fix", 2)
    assertTrue(afterCommit(done, andPush = true, branch = "j3/paste-fix"))
    assertFalse(afterCommit(done, andPush = false, branch = "j3/paste-fix"))
    assertFalse(afterCommit(done, andPush = true, branch = null))
    // A commit that went to another branch than the thread's asks for no push of the thread's branch.
    assertFalse(afterCommit(done, andPush = true, branch = "j3/other"))
    assertFalse(afterCommit(CommitResult.Refused("no"), andPush = true, branch = "j3/paste-fix"))
    assertFalse(afterCommit(null, andPush = true, branch = "j3/paste-fix"))
  }

  @Test
  fun `the More menu has the push only for a thread with a branch of its own`() {
    fun shape(entries: List<MoreEntry>) = entries.map { entry ->
      when {
        entry.key == null -> "-"
        entry.checked == null -> entry.label
        else -> "${if (entry.checked) "[x]" else "[ ]"} ${entry.label}"
      }
    }
    assertEquals(
      listOf("[x] Group by folder", "Expand all", "Collapse all", "-", "[ ] Amend", "Push…", "Show Git Log", "Open Commit Window"),
      shape(changesMore("j3/paste-fix", grouped = true, amend = false)),
    )
    assertEquals(
      listOf("[ ] Group by folder", "Expand all", "Collapse all", "-", "[x] Amend", "Show Git Log", "Open Commit Window"),
      shape(changesMore(null, grouped = false, amend = true)),
    )
    assertEquals(
      listOf(MoreKey.GROUP, MoreKey.EXPAND_ALL, MoreKey.COLLAPSE_ALL, null, MoreKey.AMEND, MoreKey.PUSH, MoreKey.GIT_LOG, MoreKey.COMMIT_WINDOW),
      changesMore("b", grouped = true, amend = false).map { it.key },
    )
  }

  @Test
  fun `the message of the last commit fills the box only while Amend is ticked and the box is empty`() {
    val drafts = RightPanelController()
    drafts.draftCommit("t", CommitDraft("", amend = true))
    assertTrue(drafts.fillCommitMessage("t", "the last message"))
    assertEquals(CommitDraft("the last message", amend = true), drafts.commitDraftOf("t"))
    // Words typed while git was asked stay.
    drafts.draftCommit("t", CommitDraft("typed meanwhile", amend = true))
    assertFalse(drafts.fillCommitMessage("t", "the last message"))
    assertEquals(CommitDraft("typed meanwhile", amend = true), drafts.commitDraftOf("t"))
    // Amend unticked while git was asked: nothing is filled.
    drafts.draftCommit("t", CommitDraft("", amend = false))
    assertFalse(drafts.fillCommitMessage("t", "the last message"))
    assertEquals(CommitDraft(), drafts.commitDraftOf("t"))
  }

  @Test
  fun `the merge button is drawn in the scope Branch alone, and names the base`() {
    val idle = j3.git.MergeState.Idle
    assertEquals(MergeButton("Merge into main…", enabled = true, tooltip = "Merge this branch into main locally", note = null), mergeButton(ChangeScope.BRANCH, "j3/paste-fix", "main", 30, idle))
    assertEquals("Merge into develop…", mergeButton(ChangeScope.BRANCH, "j3/x", "develop", 1, idle)?.label)
    for (scope in listOf(ChangeScope.THIS_TURN, ChangeScope.SINCE_START, ChangeScope.UNCOMMITTED)) assertNull(mergeButton(scope, "j3/x", "main", 3, idle), scope.name)
    assertNull(mergeButton(ChangeScope.BRANCH, "j3/x", null, 3, idle))
  }

  @Test
  fun `a merge button that cannot be pressed says why`() {
    val idle = j3.git.MergeState.Idle
    fun off(branch: String? = "j3/x", ahead: Int? = 2, state: j3.git.MergeState = idle) = mergeButton(ChangeScope.BRANCH, branch, "main", ahead, state)!!.let { it.enabled to it.tooltip }
    assertEquals(false to "Merge into main: this thread has no branch of its own", off(branch = null))
    assertEquals(false to "Merge into main: main already has every commit of this branch", off(ahead = 0))
    assertEquals(false to "Merge into main: the commits of this branch are not counted yet", off(ahead = null))
    assertEquals(false to "Merge into main: a merge of this thread is under way", off(state = j3.git.MergeState.Running("main")))
    assertEquals(false to "Merge into main: a merge of this thread is under way", off(state = j3.git.MergeState.Reading))
    assertEquals(false to "Merge into main: a merge of this thread is under way", off(state = j3.git.MergeState.Asking("Merge?", "main", false)))
  }

  @Test
  fun `the line under the merge button says where the merge is, and offers to settle after it`() {
    fun line(state: j3.git.MergeState) = mergeButton(ChangeScope.BRANCH, "j3/x", "main", 2, state)!!.let { listOf(it.note, it.problem, it.running, it.settle) }
    assertEquals(listOf(null, false, false, false), line(j3.git.MergeState.Idle))
    assertEquals(listOf("Reading the branches…", false, false, false), line(j3.git.MergeState.Reading))
    assertEquals(listOf("Merging…", false, true, false), line(j3.git.MergeState.Running("main")))
    assertEquals(listOf("Merged j3/x into main (608e29d → 9a1b2c3). Nothing was pushed.", false, false, true), line(j3.git.MergeState.Done("Merged j3/x into main (608e29d → 9a1b2c3). Nothing was pushed.")))
    assertEquals(listOf("main has uncommitted changes.", true, false, false), line(j3.git.MergeState.Failed("main has uncommitted changes.")))
    assertEquals("Settle this thread", SETTLE_AFTER_MERGE)
    // After a merge the button can be pressed again when the branch went on.
    assertTrue(mergeButton(ChangeScope.BRANCH, "j3/x", "main", 1, j3.git.MergeState.Done("x"))!!.enabled)
  }

  @Test
  fun `the message box is two rows high until the text has more, and grows to eight`() {
    assertEquals(listOf(2, 2, 2, 3, 8, 8), listOf(0, 1, 2, 3, 8, 20).map { messageRows(it) })
  }

  @Test
  fun `the commit button says Amend commit while Amend is on`() {
    assertEquals("Commit", commitLabel(amend = false))
    assertEquals("Amend commit", commitLabel(amend = true))
  }

  @Test
  fun `the words of the commit box are readable in both themes`() {
    for (dark in listOf(false, true)) for (ink in commitBoxInks(dark)) assertTrue(ink.readable, ink.line())
    // The filled button is the text colour with the window ground for its label, as the round send button is.
    val filled = commitBoxInks(false).first { it.name == "Commit and Push… button" }
    assertEquals(listOf(KitColor.SurfaceFrame.light, KitColor.Ink.light), listOf(filled.text, filled.ground))
    val night = commitBoxInks(true).first { it.name == "Commit and Push… button" }
    assertEquals(listOf(KitColor.SurfaceFrame.dark, KitColor.Ink.dark), listOf(night.text, night.ground))
  }

  @Test
  fun `the area names the repository it commits in when more than one has something uncommitted`() {
    val backend = j3.repos.Repo("/p/s/backend", "/p/s", "backend", j3.repos.RepoKind.SIBLING)
    val proto = j3.repos.Repo("/p/s/backend/libs/proto", "/p/s", "backend/libs/proto", j3.repos.RepoKind.SUBMODULE, parent = backend.root)
    val repos = listOf(backend, proto)
    val base = area(ChangeScope.UNCOMMITTED, branch = null)
    val named = inRepository(base, target = backend, choices = repos, repos = repos, before = "libs/proto has its own changes: commit it first, then backend.")
    assertEquals("Commit in: backend", named.commitIn)
    assertEquals(listOf("/p/s/backend" to "backend", "/p/s/backend/libs/proto" to "backend › libs/proto"), named.repositories)
    assertEquals("libs/proto has its own changes: commit it first, then backend.", named.before)
    // One repository with something uncommitted: nothing to choose, and the area says which it is all the same.
    val one = inRepository(base, target = proto, choices = listOf(proto), repos = repos, before = null)
    assertEquals("Commit in: backend › libs/proto", one.commitIn)
    assertEquals(emptyList<Pair<String, String>>(), one.repositories)
    // The repository that was picked has nothing uncommitted any more: it is still named, and still among the choices.
    val clean = inRepository(base, target = backend, choices = listOf(proto), repos = repos, before = null)
    assertEquals("Commit in: backend", clean.commitIn)
    assertEquals(listOf("/p/s/backend" to "backend", "/p/s/backend/libs/proto" to "backend › libs/proto"), clean.repositories)
    // No repository: as it was.
    assertEquals(base, inRepository(base, target = null, choices = emptyList(), repos = repos, before = null))
  }

  @Test
  fun `the commit area of another repository is drawn in every scope, and that of the thread's own not in Branch`() {
    assertEquals(ChangeScope.UNCOMMITTED, commitScope(ChangeScope.BRANCH, ownTarget = false))
    assertEquals(ChangeScope.BRANCH, commitScope(ChangeScope.BRANCH, ownTarget = true))
    assertEquals(ChangeScope.SINCE_START, commitScope(ChangeScope.SINCE_START, ownTarget = true))
  }

  @Test
  fun `a push sends the thread's branch from its own repository, and from another repository the branch that one is on`() {
    assertEquals("j3/fix", pushBranchIn(root = null, threadBranch = "j3/fix", repoBranch = "main"))
    assertNull(pushBranchIn(root = null, threadBranch = null, repoBranch = "main"))
    // A thread in the project folder has no branch of its own: the repository that is named has one.
    assertEquals("main", pushBranchIn(root = "/p/s/backend", threadBranch = null, repoBranch = "main"))
    // On no branch there is nothing to push.
    assertNull(pushBranchIn(root = "/p/s/backend", threadBranch = "j3/fix", repoBranch = null))
  }

  @Test
  fun `Amend holds for the repository it was ticked in, and for no other`() {
    assertNull(amendRefusalFor(amend = false, AmendView("x", null, root = "/a"), root = "/b"))
    // Ticked, and the last commit is not read yet: nothing is amended meanwhile, in any repository.
    assertEquals(AMEND_READING, amendRefusalFor(amend = true, null, root = "/b"))
    assertEquals(AMEND_READING, amendRefusalFor(amend = true, AmendView(AMEND_READING, null, root = "/b"), root = "/b"))
    assertNull(amendRefusalFor(amend = true, AmendView(null, "m", root = "/b"), root = "/b"))
    assertEquals("no", amendRefusalFor(amend = true, AmendView("no", null, root = null), root = null))
    assertEquals(AMEND_ELSEWHERE, amendRefusalFor(amend = true, AmendView(null, "m", root = null), root = "/b"))
    assertEquals(AMEND_ELSEWHERE, amendRefusalFor(amend = true, AmendView(null, "m", root = "/a"), root = null))
  }

  @Test
  fun `in another repository only a commit that the thread made itself is amended`() {
    val made = OwnCommits()
    made.note("t", "/p/s/backend", "c1", parent = "b0")
    assertTrue(made.owns("t", "/p/s/backend", "c1"))
    assertEquals("b0", made.parentOf("t", "/p/s/backend", "c1"))
    // A commit that someone else put on top is not the thread's, although it came after the thread's base.
    assertFalse(made.owns("t", "/p/s/backend", "d2"))
    assertFalse(made.owns("t", "/p/s/web", "c1"))
    assertFalse(made.owns("u", "/p/s/backend", "c1"))
    assertFalse(made.owns("t", "/p/s/backend", null))
    assertNull(amendRefusalElsewhere("c1", owned = true, onRemote = false))
    assertEquals("The last commit was not made in this thread, so j3 does not amend it.", amendRefusalElsewhere("d2", owned = false, onRemote = false))
    assertEquals("The last commit is already on a remote, so j3 does not amend it.", amendRefusalElsewhere("c1", owned = true, onRemote = true))
    assertEquals("There is no commit to amend.", amendRefusalElsewhere(null, owned = false, onRemote = false))
    made.retain(setOf("u"))
    assertFalse(made.owns("t", "/p/s/backend", "c1"))
  }

  @Test
  fun `the merge button is of the thread's own repository, and is not drawn while another one is named`() {
    val button = mergeButton(ChangeScope.BRANCH, "j3/fix", "main", 2, j3.git.MergeState.Idle)
    assertEquals(button, mergeFor(button, ownTarget = true))
    assertNull(mergeFor(button, ownTarget = false))
  }

  @Test
  fun `the merge button is never drawn in a scope of what is uncommitted, which is all another repository has`() {
    assertNull(mergeButton(ChangeScope.UNCOMMITTED, "j3/fix", "main", 2, j3.git.MergeState.Idle))
  }

  @Test
  fun `what was read of a last commit is taken only by the tick that asked for it`() {
    val reading = mapOf("t" to AmendView(AMEND_READING, null, root = "/b", token = 2))
    val read = AmendView(null, "words", root = "/b", token = 2)
    assertEquals(mapOf("t" to read), amendRead(reading, "t", read))
    // An older reading, a reading for another repository, and a reading after Amend was unticked change nothing.
    assertEquals(reading, amendRead(reading, "t", read.copy(token = 1)))
    assertEquals(reading, amendRead(reading, "t", read.copy(root = "/a")))
    assertEquals(emptyMap<String, AmendView>(), amendRead(emptyMap(), "t", read))
  }

  @Test
  fun `the More menu lists an entry that cannot run, dim, with its reason`() {
    val off = ActionView(CHANGES_EXPAND_ALL, "expandAll", "Expand all", false, "Expand all: group the files by folder first")
    val on = ActionView(CHANGES_GROUP, "group", "Group by folder", true)
    val items = moreItems(
      changesMore("b", grouped = false, amend = false),
      mapOf(MoreKey.GROUP to on, MoreKey.EXPAND_ALL to off, MoreKey.COLLAPSE_ALL to off.copy(id = CHANGES_COLLAPSE_ALL, reasonWhenDisabled = "Collapse all: group the files by folder first")),
      amendEnabled = false,
    )
    // Every entry is in the list: none is left out for being off.
    assertEquals(changesMore("b", grouped = false, amend = false), items.map { it.entry })
    fun item(key: MoreKey?) = items.first { it.entry.key == key }
    assertEquals(true, item(MoreKey.GROUP).enabled)
    assertEquals(false, item(MoreKey.EXPAND_ALL).enabled)
    assertEquals("Expand all: group the files by folder first", item(MoreKey.EXPAND_ALL).reason)
    assertEquals("Collapse all: group the files by folder first", item(MoreKey.COLLAPSE_ALL).reason)
    assertEquals(false, item(MoreKey.AMEND).enabled)
    assertEquals(MORE_AMEND_OFF, item(MoreKey.AMEND).reason)
    assertEquals(true, item(MoreKey.PUSH).enabled)
    assertEquals(null, item(MoreKey.PUSH).reason)
    assertEquals(true, moreItems(changesMore(null, true, true), emptyMap(), amendEnabled = true).first { it.entry.key == MoreKey.AMEND }.enabled)
  }

  @Test
  fun `choosing an entry of the More menu runs its action`() {
    val ran = ArrayList<String>()
    val handlers = MoreHandlers(
      group = { ran += "group" }, expandAll = { ran += "expand" }, collapseAll = { ran += "collapse" }, amend = { ran += "amend" },
      push = { ran += "push" }, gitLog = { ran += "log" }, commitWindow = { ran += "window" },
    )
    for (entry in changesMore("b", grouped = true, amend = false)) entry.key?.let { handlers.run(it) }
    assertEquals(listOf("group", "expand", "collapse", "amend", "push", "log", "window"), ran)
  }

  @Test
  fun `Amend changes only where it can be ticked`() {
    assertEquals(true, amendAfter(allowed = true, now = false, wanted = true))
    assertEquals(false, amendAfter(allowed = true, now = true, wanted = false))
    // A commit runs, or the area is hidden or has no Amend in its scope: nothing changes.
    assertEquals(false, amendAfter(allowed = false, now = false, wanted = true))
    assertEquals(true, amendAfter(allowed = false, now = true, wanted = false))
  }

  @Test
  fun `the commit tooltip says that the last commit is amended while Amend is on`() {
    assertEquals("Amend the last commit (⌘K)", commitTooltips(area(amend = true), "⌘K", "⌥⌘K", amend = true).first)
    assertEquals("Amend the last commit", commitTooltips(area(amend = true), "", "", amend = true).first)
    // A reason it cannot be pressed still comes first.
    assertEquals("Commit: write a commit message first", commitTooltips(area(message = "", amend = true), "⌘K", "⌥⌘K", amend = true).first)
  }

  @Test
  fun `the focus colour is a shade of the palette and is seen on the box and the panel`() {
    for (dark in listOf(false, true)) for (ground in listOf(KitColor.SurfaceFrame, KitColor.SurfaceIsland)) {
      val ink = j3.ui.Ink("focus ring", KitColor.FocusRing.of(dark), ground.of(dark), j3.ui.QUIET_CONTRAST)
      assertTrue(ink.readable, ink.line())
    }
  }
}
