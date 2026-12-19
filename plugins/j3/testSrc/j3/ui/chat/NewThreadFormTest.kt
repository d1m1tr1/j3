package j3.ui.chat

import j3.agents.ModelChoice
import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.ui.ProjectChoice
import j3.ui.SCRATCH_PROJECT
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NewThreadFormTest {
  private fun thread(project: String = "/code/app", worktree: Boolean = false, base: String? = null) =
    J3Thread("t", "New thread", project, "claude", null, ThreadState.IDLE, null, 1, 1, wantsWorktree = worktree, baseBranch = base)

  private val switcher = listOf(ProjectChoice(null, "All projects", 3), ProjectChoice("/code/app", "app", 2), ProjectChoice(SCRATCH_PROJECT, "Scratch", 1))

  private fun choices(thread: J3Thread, isRepository: Boolean = true, branches: List<String> = listOf("main", "release"), scratch: Boolean = false) =
    newThreadChoices(thread, false, switcher, isRepository, branches, scratch, listOf("claude" to "Claude Code"))

  @Test
  fun explainOnlyThePlaceThatCanBeChosen() {
    val checkout = choices(thread())
    assertTrue("work in progress" in placeHint(checkout, false).orEmpty())
    assertTrue("new branch" in placeHint(checkout.copy(worktree = true), false).orEmpty())
    assertNull(placeHint(checkout, true))
    assertNull(placeHint(checkout.copy(gitUnread = true), false))
    assertNull(placeHint(choices(thread(), isRepository = false), false))
    assertNull(placeHint(choices(thread(), scratch = true), false))
  }

  @Test
  fun separateAgentDefaultsFromRequestedAndUnavailableChoices() {
    val row = choices(thread())
    val empty = loadingChatState("Claude", emptyList()).copy(newThread = row)
    assertEquals(listOf("Model · agent default", "Effort · agent default"), startSettings(empty))
    val cached = empty.copy(newThread = row.copy(lastReportedModel = "Sonnet"))
    assertEquals("Model · agent default (last seen Sonnet)", startSettings(cached).first())
    val requested = cached.copy(modelId = "opus", effortId = "high")
    assertEquals(listOf("Model · opus (requested)", "Effort · high (requested)"), startSettings(requested))
    val listed = requested.copy(models = listOf(ModelChoice("opus", "Opus")), efforts = listOf(ModelChoice("high", "High")))
    assertEquals(listOf("Model · Opus", "Effort · High"), startSettings(listed))
    val gone = listed.copy(modelId = "old", gonePick = GonePick("old", "Old", "Opus"), effortId = "missing")
    assertEquals(listOf("Model · Opus", "Effort · agent default"), startSettings(gone))
  }

  @Test
  fun `the heading names the project, and none for a thread without a project`() {
    assertEquals("What should the agent do in j3?", formHeading("j3"))
    assertEquals("What should the agent do?", formHeading(null))
    assertEquals("What should the agent do?", formHeading(" "))
  }

  @Test
  fun `the heading of a row is the name of its project, and none for No project`() {
    assertEquals("app", projectNameOf(choices(thread())))
    assertNull(projectNameOf(choices(thread(project = "/s/x"), scratch = true)))
    assertNull(projectNameOf(null))
  }

  @Test
  fun `the branch of a worktree is shown as it will be named from the prompt`() {
    assertEquals("j3/…named from the prompt", branchPreview(""))
    assertEquals("j3/…named from the prompt", branchPreview("  \n "))
    assertEquals("j3/fix", branchPreview("Fix"))
    assertEquals("j3/add-drag-and-drop-of-images-and-files", branchPreview("Add drag-and-drop of images and files onto the composer. Reuse the attach path"))
    // The first line only.
    assertEquals("j3/drop-images", branchPreview("Drop images\nonto the composer"))
    assertEquals("j3/thread", branchPreview("?!…"))
    assertEquals("team/fix", branchPreview("Fix", "team/"))
    assertEquals("team/…named from the prompt", branchPreview("", "team/"))
  }

  @Test
  fun `the branch is shown for the text the worktree is named from - the review comments that wait come first`() {
    assertEquals("Fix the paste", namedFrom("Fix the paste", emptyList()))
    val comment = j3.review.ReviewComment("c1", "src/Box.kt", 3, 3, "val a = 1", "rename this")
    val named = namedFrom("Fix the paste", listOf(comment))
    assertEquals(j3.review.formatReview(listOf(comment), "Fix the paste"), named)
    assertEquals("j3/" + j3.worktrees.slug(named), branchPreview(named))
    assertEquals("j3/review-comments-on-your-changes-lines", branchPreview(named))
    // Nothing typed and nothing that waits: named later.
    assertEquals(BRANCH_NAMED_LATER, branchPreview(namedFrom(" ", emptyList())))
  }

  @Test
  fun `a thread without a project has its project in the row and nothing else`() {
    assertEquals(WhereRow("No project", place = null, from = null, branch = null), whereRow(choices(thread(project = "/s/x"), scratch = true), null, "Fix the paste"))
  }

  @Test
  fun `a folder that is no repository has no place to choose and no branch`() {
    assertEquals(WhereRow("app", place = null, from = null, branch = null), whereRow(choices(thread(worktree = true), isRepository = false, branches = emptyList()), null, "Fix the paste"))
  }

  @Test
  fun `This checkout says the branch it is on, and no branch of its own`() {
    assertEquals(WhereRow("app", place = THIS_CHECKOUT, from = null, branch = null, on = "main"), whereRow(choices(thread()), "main", "Fix the paste"))
  }

  @Test
  fun `a worktree says the branch it starts from and the branch it gets`() {
    assertEquals(WhereRow("app", place = NEW_WORKTREE, from = "release", branch = "j3/fix-the-paste"), whereRow(choices(thread(worktree = true, base = "release")), "main", "Fix the paste"))
    // No base chosen: the branch the checkout is on.
    assertEquals(WhereRow("app", place = NEW_WORKTREE, from = "main", branch = "j3/…named from the prompt"), whereRow(choices(thread(worktree = true)), "main", ""))
  }

  @Test
  fun `a detached checkout offers no worktree and no branch preview`() {
    fun detached(thread: J3Thread) = newThreadChoices(thread, false, switcher, true, listOf("main", "release"), false, listOf("claude" to "Claude Code"), detached = true)
    assertEquals(WhereRow("app", place = THIS_CHECKOUT, from = null, branch = null), whereRow(detached(thread()), null, "Fix"))
    // A thread that asked for a worktree, as the last thread did: the row is This checkout, with no base and no branch.
    val asked = detached(thread(worktree = true, base = "release"))
    assertEquals(false to null, asked.worktree to asked.baseBranch)
    assertEquals(WhereRow("app", place = THIS_CHECKOUT, from = null, branch = null), whereRow(asked, null, "Fix"))
    // The switch is still there, with `New worktree` not to be pressed, and it says why.
    assertEquals(PlaceParts(PlaceKind.CHOICE), placeParts(asked, cloning = false))
    assertEquals(false to "Check out a branch first: this checkout is on no branch", worktreeHalf(asked))
    assertEquals(true to "The agent works in a worktree of its own, on a new branch", worktreeHalf(choices(thread())))
    assertEquals(THIS_CHECKOUT, lockedRowText(asked).split(" · ")[1])
    // On no branch: a repository that was read, of which git said so. A git that was not read, one that could not say, and a folder that is no repository, are not that.
    assertTrue(isDetached(isRepository = true, unread = false, onNoBranch = true))
    assertFalse(isDetached(isRepository = true, unread = false, onNoBranch = false))
    assertFalse(isDetached(isRepository = true, unread = false, onNoBranch = null))
    assertFalse(isDetached(isRepository = true, unread = true, onNoBranch = true))
    assertFalse(isDetached(isRepository = false, unread = false, onNoBranch = true))
  }

  @Test
  fun `the bases a worktree can start from are where the checkout is, then the branches`() {
    assertEquals(listOf("where the checkout is", "main", "release"), baseChoices(choices(thread(worktree = true))))
    assertEquals(1, baseChosen(choices(thread(worktree = true, base = "main"))))
    assertEquals(0, baseChosen(choices(thread(worktree = true))))
  }

  @Test
  fun `the project chooser lists the projects, No project last, and then the two ways to add one`() {
    val entries = projectEntries(choices(thread()))
    assertEquals(listOf("app", "No project", "Choose a folder…", "Clone from a URL…"), entries.labels)
    assertEquals(2, entries.lineBefore)
    assertEquals(0, entries.chosen)
    assertEquals(ProjectPick.Project(SCRATCH_PROJECT), entries.pick(1))
    assertEquals(ProjectPick.Add("Choose a folder…"), entries.pick(2))
    assertEquals(ProjectPick.Add("Clone from a URL…"), entries.pick(3))
    assertNull(entries.pick(4))
    // The project the thread has is not picked again.
    assertNull(entries.pick(0))
  }

  @Test
  fun `Start can be pressed for a prompt or an attachment, in a thread that takes a message`() {
    assertTrue(canStart("Fix", attachments = 0, canSend = true))
    assertTrue(canStart("", attachments = 1, canSend = true))
    assertFalse(canStart("  \n", attachments = 0, canSend = true))
    assertFalse(canStart("Fix", attachments = 2, canSend = false))
  }

  @Test
  fun `in the form Enter is a new line and Command-Enter starts, in a started thread Enter sends`() {
    assertEquals(EnterDoes.NEW_LINE, enterDoes(form = true, command = false, shift = false, running = false, canSteer = false))
    assertEquals(EnterDoes.SEND, enterDoes(form = true, command = true, shift = false, running = false, canSteer = false))
    assertEquals(EnterDoes.NEW_LINE, enterDoes(form = true, command = false, shift = true, running = false, canSteer = false))
    assertEquals(EnterDoes.SEND, enterDoes(form = false, command = false, shift = false, running = false, canSteer = false))
    assertEquals(EnterDoes.NEW_LINE, enterDoes(form = false, command = false, shift = true, running = false, canSteer = false))
    // In a started thread Command-Enter steers a running turn that takes it, and sends otherwise, as it did.
    assertEquals(EnterDoes.STEER, enterDoes(form = false, command = true, shift = false, running = true, canSteer = true))
    assertEquals(EnterDoes.SEND, enterDoes(form = false, command = true, shift = false, running = true, canSteer = false))
    assertEquals(EnterDoes.SEND, enterDoes(form = false, command = true, shift = false, running = false, canSteer = false))
  }

  @Test
  fun `the tab is the form until the thread has a message, and while a clone or the first steps are drawn`() {
    assertEquals(TabShows.FORM, tabShows(row = choices(thread()), firstSteps = false, items = 0))
    assertEquals(TabShows.CONVERSATION, tabShows(row = choices(thread()).copy(locked = true), firstSteps = false, items = 1))
    assertEquals(TabShows.FORM, tabShows(row = null, firstSteps = true, items = 0))
    // Not known yet whether the thread has started: the empty ground, not a conversation that goes again.
    assertEquals(TabShows.NOTHING, tabShows(row = null, firstSteps = false, items = 0))
    assertEquals(TabShows.CONVERSATION, tabShows(row = null, firstSteps = false, items = 3))
    // A thread that could not be read says so, in the place of the conversation.
    assertEquals(TabShows.CONVERSATION, tabShows(row = null, firstSteps = false, items = 0, problem = true))
  }

  @Test
  fun `a form whose row is being worked out again stays the form, with its box`() {
    // The thread moved to another project: its row is not known for a moment.
    assertEquals(TabShows.FORM, tabShows(row = null, firstSteps = false, items = 0, before = TabShows.FORM))
    assertEquals(TabShows.NOTHING, tabShows(row = null, firstSteps = false, items = 0, before = TabShows.NOTHING))
    assertEquals(TabShows.NOTHING, tabShows(row = null, firstSteps = false, items = 0, before = null))
    assertEquals(TabShows.CONVERSATION, tabShows(row = null, firstSteps = false, items = 2, before = TabShows.FORM))
  }

  @Test
  fun `the tooltip of the agent button says the shortcut of its action when it has one`() {
    assertEquals("Agent, model and effort (⇧⌘M)", pickerTip("⇧⌘M"))
    assertEquals("Agent, model and effort", pickerTip(null))
    assertEquals("Agent, model and effort", pickerTip(""))
  }

  @Test
  fun `the words of the form are readable on their grounds in both themes`() {
    for (dark in listOf(true, false)) for (ink in formInks(dark)) assertTrue(ink.readable || j3.ui.acceptedLow(ink, dark), "${if (dark) "dark" else "light"}: ${ink.line()}")
  }
}
