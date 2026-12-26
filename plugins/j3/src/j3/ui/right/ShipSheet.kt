package j3.ui.right

import j3.ui.kit.Kit
import j3.ui.kit.KitButton
import j3.ui.kit.ButtonKind
import j3.ui.kit.KitSpace
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import j3.git.PushPlan
import j3.git.PushResult
import j3.pulls.GhProblem
import j3.pulls.GhResult
import j3.pulls.PullRef
import j3.pulls.PullState
import j3.pulls.PullsService
import j3.pulls.ShipEnd
import j3.pulls.ShipPlan
import j3.pulls.ShipSheet
import j3.pulls.ShipStep
import j3.pulls.StepEnd
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.jetbrains.jewel.ui.component.Checkbox
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextArea
import org.jetbrains.jewel.ui.component.TextField

/*
 * The sheet behind `Commit & PR` and `Push & create PR…` (board `Ship` 1–3): everything it will do, before it does
 * it; then each step as it runs; and when it stopped half-way, what was done and only the step that is left. One
 * press of the button, whose words name every step, does them; nothing is pushed or created without it.
 */

private object ShipSize {
  const val content = 560
  const val width = 580
  const val height = 380
  const val label = 92
}

/** What the sheet needs of a thread at the press: its folder and branch, the files to commit and the message. */
internal data class ShipFacts(
  val threadId: String, val threadTitle: String, val workDir: String, val branch: String, val base: String, val baseCommit: String?,
  val selection: j3.git.CommitSelection, val message: String, val push: PushPlan, val slug: String?, val pull: PullRef?,
)

/** Where the sheet of a thread stands. */
internal sealed interface ShipView {
  data object Reading : ShipView
  data class Ready(val facts: ShipFacts, val plan: ShipPlan, val sheet: ShipSheet) : ShipView
  data class Running(val facts: ShipFacts, val steps: List<ShipStep>, val done: List<ShipStep>, val commit: String?, val button: String) : ShipView
  data class Ended(val facts: ShipFacts, val end: ShipEnd, val problem: GhProblem?, val title: String, val body: String, val draft: Boolean) : ShipView

  /** The branch could not be read: nothing was done. */
  data class Failed(val reason: String) : ShipView
}

const val SHIP_NOT_READ: String = "The branch could not be read. Nothing was done."
const val SHIP_NO_BRANCH: String = "This thread has no branch of its own to push."

/** The sheet of each thread and its runs: reads off the UI thread, one run at a time per thread. */
@Service(Service.Level.PROJECT)
internal class ShipController(private val project: Project, private val scope: CoroutineScope) {
  /** Every change of a sheet's state, one at a time ([j3.pulls.ShipStates]): nothing that comes late writes over what is newer. */
  private val states = j3.pulls.ShipStates<ShipView>()
  val views: StateFlow<Map<String, ShipView>> = states.views

  /** git of a push in a dev home reads no configuration of the user's and has no transport but files. */
  private val gitEnv: Map<String, String> = j3.pulls.shipGitEnvironment(j3.pulls.inDevHome())
  private val store get() = j3.sessions.ThreadSessions.getInstance().store
  private val pulls get() = project.service<PullsService>()

  /** How many runs started: what a dev run checks a second press against. */
  val starts = java.util.concurrent.atomic.AtomicInteger()

  /** The files the Changes list showed last for each thread: what `Commit & PR` of the thread bar commits. */
  private val shownSelections = java.util.concurrent.ConcurrentHashMap<String, j3.git.CommitSelection>()

  fun shown(threadId: String, selection: j3.git.CommitSelection) {
    shownSelections[threadId] = selection
  }

  /** `Commit & PR` of the thread bar: the sheet, with what the Changes list shows for the thread; nothing to commit when it shows nothing. */
  fun openFromBar(threadId: String) = open(threadId, shownSelections[threadId] ?: j3.git.CommitSelection(emptyList(), emptyList(), null))


  /**
   * A press of `Commit & PR` or `Push & create PR…` for [threadId], with the files the Changes list shows
   * ([selection]): the sheet opens and says what it will do. `gh` is asked for the branch's pull request now, as
   * this is a press. Nothing else runs.
   */
  fun open(threadId: String, selection: j3.git.CommitSelection, show: Boolean = true) {
    // While a run goes, the sheet shows it, and nothing is read.
    val asked = states.ask(threadId)
    if (asked == null) {
      if (show) ShipDialog(project, this, threadId).show()
      return
    }
    states.put(threadId, ShipView.Reading)
    if (show) ShipDialog(project, this, threadId).show()
    scope.launch(Dispatchers.IO) {
      var pullRead: PullRef? = null
      var pullAsked = false
      val view: ShipView = try {
        read(threadId, selection) { ref -> pullRead = ref; pullAsked = true } ?: ShipView.Failed(SHIP_NO_BRANCH)
      }
      catch (e: kotlinx.coroutines.CancellationException) {
        throw e
      }
      catch (_: Exception) {
        ShipView.Failed(SHIP_NOT_READ)
      }
      // Only onto the very reading it was asked for; and only then is what gh said of the branch kept.
      // Decided under the states' lock, written after it: the thread's file is never written while a sheet waits for that lock.
      if (states.read(threadId, asked, view) && pullAsked) try { states.keepRead(threadId, asked) { store.setPull(threadId, pullRead, asked = true) } } catch (_: Exception) {}
    }
  }

  /** Reads what the sheet of [threadId] shows; [pullRead] is told what `gh` said of the branch's pull request, kept by the caller only for a reading that lands. */
  private fun read(threadId: String, selection: j3.git.CommitSelection, pullRead: (PullRef?) -> Unit): ShipView.Ready? {
    val thread = store.get(threadId) ?: return null
    val branch = thread.branch ?: return null
    if (j3.threads.Scratch.isScratch(thread.projectPath)) return null
    val workDir = thread.workDir
    // The base the thread chose, else the repository's own default branch as git knows it here: never a guess.
    val originHead = try { j3.git.runGit(workDir, "symbolic-ref", "-q", "refs/remotes/origin/HEAD").takeIf { it.ok }?.output } catch (_: Exception) { null }
    val base = j3.pulls.pullBase(thread.baseBranch, originHead)
    val message = project.service<j3.ui.panel.ThreadPanelController>().right.commitDraftOf(threadId).message
    // The push first: the pull request goes to the repository of the very address the push goes to.
    val push = j3.git.pushPlan(workDir, branch, gitEnv)
    val slug = (push as? PushPlan.Ready)?.let { pulls.slugForAddress(it.address) }
    var problem: GhProblem? = null
    var pull = thread.pull
    if (slug != null) when (val read = pulls.gh.ofBranch(workDir, slug, branch)) {
      is GhResult.Done -> j3.pulls.parsePulls(read.output, slug)?.let { list ->
        pull = j3.pulls.branchPull(list, branch, System.currentTimeMillis())
        pullRead(pull)
      }
      is GhResult.Problem -> problem = read.problem
    }
    val ahead = runCatching { j3.git.readBranchState(workDir, thread.baseBranch, thread.baseCommit)?.ahead }.getOrNull()
    val facts = ShipFacts(threadId, thread.title, workDir, branch, base.orEmpty(), thread.baseCommit, selection, message, push, slug, pull)
    // j3 pushes before it makes a pull request, every time: a tracking ref says nothing of where j3 pushed.
    val planned = j3.pulls.shipPlan(selection.paths.size, message, ahead, pushed = false, pull, problem, slug, push)
    // Without a base no pull request can be asked for: the sheet says why, and nothing runs.
    val plan = if (base == null && ShipStep.CREATE in planned.steps) planned.copy(steps = emptyList(), refusal = j3.pulls.SHIP_NO_BASE) else planned
    val known = j3.repos.RepoService.getInstance()
    var displaySlug = slug
    val repos = if (thread.worktreePath == null) {
      j3.pulls.pullRepositories(workDir, known.repos.value[thread.projectPath]?.repos) {
        displaySlug = slug ?: pulls.slugOf(workDir)
        displaySlug
      }
    }
    else known.worktreeRepos.value[threadId].orEmpty().filter { it.root == workDir || it.root.startsWith("$workDir/") }
    val others = j3.changes.otherRepos(workDir, repos)
    val changed = if (others.isEmpty()) emptySet() else {
      val reads = j3.changes.readRepoChanges(others, j3.changes.ChangesReader(), max = others.size, environment = gitEnv)
      reads.filter { j3.changes.repoFileCount(listOf(it)) > 0 }.mapTo(HashSet()) { it.repo.root }
    }
    val sheet = j3.pulls.shipSheet(plan, selection.paths.size, message, thread.title, branch, push, slug, base.orEmpty(), pull?.takeIf { it.state == PullState.OPEN })
    return ShipView.Ready(facts, plan, sheet.copy(repositories = j3.pulls.shipRepositories(repos, workDir, displaySlug, changed)))
  }

  /**
   * The press of the sheet's button for [threadId]: its [steps] run in order, the pull request made with [title],
   * [body] and [draft]. While a run of the thread goes, another press starts nothing.
   */
  fun run(threadId: String, facts: ShipFacts, steps: List<ShipStep>, button: String, title: String, body: String, draft: Boolean, previous: ShipEnd? = null) {
    val cleanTitle = j3.pulls.shipTitle(title)
    // Started once while none of the thread goes; its own progress and end land, and nothing else's.
    val run = states.start(threadId, ShipView.Running(facts, steps, emptyList(), null, button)) ?: return
    starts.incrementAndGet()
    scope.launch(Dispatchers.IO) {
      var commit: String? = null
      var problem: GhProblem? = null
      var ran: ShipEnd? = null
      try {
      ran = j3.pulls.runShip(steps, { step ->
        when (step) {
          ShipStep.COMMIT -> when (val made = j3.git.commitFiles(facts.workDir, facts.selection, facts.message, amend = false, base = facts.baseCommit)) {
            is j3.git.CommitResult.Done -> {
              commit = made.id
              // The message went into the commit: the box is emptied, as after a press of Commit.
              project.service<j3.ui.panel.ThreadPanelController>().right.draftCommit(threadId, CommitDraft())
              StepEnd.Done(commit = made.id)
            }
            is j3.git.CommitResult.Refused -> StepEnd.Failed(j3.git.shownLine(made.reason))
          }
          ShipStep.PUSH -> {
            val plan = j3.git.pushPlan(facts.workDir, facts.branch, gitEnv)
            if (plan !is PushPlan.Ready) StepEnd.Failed((plan as PushPlan.Refused).reason)
            // The address the sheet showed, and no other.
            else if (facts.push is PushPlan.Ready && plan.address != facts.push.address) StepEnd.Failed("The address of origin changed since the sheet was shown. Nothing was pushed.")
            else when (val pushed = j3.git.pushBranch(facts.workDir, facts.branch, plan.address, environment = gitEnv)) {
              PushResult.Done -> StepEnd.Done()
              // The branch is on the remote. The run stops here so that the warning is read before a pull request is made.
              is PushResult.Warned -> StepEnd.Failed(pushed.warning)
              is PushResult.Refused -> StepEnd.Failed(pushed.reason)
            }
          }
          ShipStep.CREATE -> {
            val slug = facts.slug
            // A pull request the branch has already, made by a run whose end was not heard, is not made again.
            val there = slug?.let { (pulls.gh.ofBranch(facts.workDir, it, facts.branch) as? GhResult.Done)?.let { read -> j3.pulls.parsePulls(read.output, it) } }
              ?.let { j3.pulls.branchPull(it, facts.branch, System.currentTimeMillis()) }?.takeIf { it.state == PullState.OPEN }
            if (slug == null) StepEnd.Failed(j3.pulls.ghSentence(GhProblem.NotThisRepository))
            else if (cleanTitle.isEmpty()) StepEnd.Failed("The pull request needs a title.")
            else if (there != null) {
              states.keepRun { store.setPull(threadId, there, asked = true) }
              StepEnd.Done(number = there.number)
            }
            else when (val made = pulls.gh.create(facts.workDir, slug, facts.branch, facts.base, cleanTitle, draft, body)) {
              is GhResult.Done -> {
                val number = j3.pulls.createdNumber(made.output, slug)
                if (number != null) states.keepRun { store.setPull(threadId, PullRef(number, PullState.OPEN, draft, "https://github.com/$slug/pull/$number", System.currentTimeMillis()), asked = true) }
                StepEnd.Done(number = number)
              }
              is GhResult.Problem -> {
                problem = made.problem
                StepEnd.Failed(j3.pulls.ghSentence(made.problem))
              }
            }
          }
        }
      }) { done -> states.progress(threadId, run, ShipView.Running(facts, steps, done, commit, button)) }
      }
      finally {
        // However the run ended, the sheet says how; a run of what was left says what came before it too.
        val end = ran ?: ShipEnd(emptyList(), steps.firstOrNull(), j3.pulls.SHIP_STEP_BROKE, null, null, steps)
        j3.changes.FolderAsks.getInstance().ask(facts.workDir, j3.changes.AskWhy.J3_WROTE)
        states.end(threadId, run, ShipView.Ended(facts, if (previous != null) j3.pulls.continued(previous, end) else end, problem, cleanTitle, body, draft))
        try { project.service<j3.ui.panel.ThreadPanelController>().refresh() } catch (_: Exception) {}
      }
    }
  }

  /** The sheet was closed: a run that goes on is kept; anything else of the thread is let go. */
  fun closed(threadId: String) {
    states.close(threadId)
  }

  /** `gh auth login` in a terminal of the project, shown; in a dev run the stand-in, by its full path, and with none nothing. */
  fun signIn(folder: String) {
    val dev = pulls.devGh
    if (dev == null && pulls.inDevHome) return
    val command = if (dev != null) "'" + dev.toString().replace("'", "'\\''") + "' auth login" else "gh auth login"
    project.service<j3.ui.panel.ThreadTerminals>().openIn(j3.ui.windows.projectOwner(folder), folder, "gh auth login") { entry ->
      if (entry == null) return@openIn
      com.intellij.openapi.wm.ToolWindowManager.getInstance(project).getToolWindow(j3.ui.windows.J3Window.TERMINAL.id)?.show()
      entry.widget.widget.sendCommandToExecute(command)
    }
  }

}

/** The sheet as a dialog of its own: no buttons of the platform's, only the board's. */
internal class ShipDialog(project: Project, private val ship: ShipController, private val threadId: String) : DialogWrapper(project, false) {
  init {
    title = "Commit & PR"
    isModal = false
    init()
  }

  override fun createCenterPanel(): javax.swing.JComponent = j3.ui.j3ComposePanel {
    val views by ship.views.collectAsState()
    Box(Modifier.width(ShipSize.content.dp)) { ShipSheetView(views[threadId], ShipSheetActions(
      close = { close(CANCEL_EXIT_CODE) },
      run = { facts, steps, button, title, body, draft, previous -> ship.run(threadId, facts, steps, button, title, body, draft, previous) },
      signIn = { folder -> ship.signIn(folder) },
    )) }
  }.apply { preferredSize = java.awt.Dimension(com.intellij.util.ui.JBUI.scale(ShipSize.width), com.intellij.util.ui.JBUI.scale(ShipSize.height)) }

  override fun createActions(): Array<javax.swing.Action> = emptyArray()
  override fun createSouthPanel(): javax.swing.JComponent? = null

  override fun dispose() {
    // A press of a dev run that this sheet did not take is not left for a later one.
    ShipSheetDev.press.value?.takeIf { it.threadId == threadId }?.let { ShipSheetDev.press.compareAndSet(it, null) }
    ship.closed(threadId)
    super.dispose()
  }
}

/** For a dev run: the thread whose sheet's main button is pressed, as the user presses it. */
internal object ShipSheetDev {
  val press = MutableStateFlow<j3.pulls.ShipPress?>(null)

  /** Presses the main button of the sheet of [threadId] as it is now; nothing when that sheet has none (reading, running). */
  fun pressNow(threadId: String, ship: ShipController) {
    val view = ship.views.value[threadId] ?: return
    press.value = j3.pulls.ShipPress.of(threadId, view) { it is ShipView.Ready || (it is ShipView.Ended && it.end.left.isNotEmpty()) }
  }
}

/** What the sheet's buttons do. */
internal class ShipSheetActions(
  val close: () -> Unit = {},
  val run: (facts: ShipFacts, steps: List<ShipStep>, button: String, title: String, body: String, draft: Boolean, previous: ShipEnd?) -> Unit = { _, _, _, _, _, _, _ -> },
  val signIn: (folder: String) -> Unit = {},
)

/** The sheet's content, for each of its states (board `Ship` 1–3). */
@Composable
internal fun ShipSheetView(view: ShipView?, actions: ShipSheetActions, initialDraft: Boolean? = null) {
  val dim = Kit.colors.inkMuted
  Column(Modifier.fillMaxWidth().padding(horizontal = KitSpace.dp.s4, vertical = KitSpace.dp.s3), verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s2)) {
    when (view) {
      null, ShipView.Reading -> Text("Reading the branch…", color = dim)
      is ShipView.Ready -> Ready(view, actions, initialDraft)
      is ShipView.Running -> {
        for ((done, words) in j3.pulls.shipProgress(view.steps, view.done, view.commit, view.facts.branch)) Step(done, words)
        Row(Modifier.fillMaxWidth()) { Box(Modifier.weight(1f)); Button(view.button, primary = true, enabled = false) {} }
      }
      is ShipView.Ended -> Ended(view, actions)
      is ShipView.Failed -> {
        Text(view.reason, color = Kit.colors.danger)
        Row(Modifier.fillMaxWidth()) { Box(Modifier.weight(1f)); Button("Close", primary = false, enabled = true, onClick = actions.close) }
      }
    }
  }
}

@Composable
private fun Ready(view: ShipView.Ready, actions: ShipSheetActions, initialDraft: Boolean?) {
  val sheet = view.sheet
  val title = remember(view) { TextFieldState(sheet.title) }
  val body = remember(view) { TextFieldState(sheet.body) }
  var draft by remember(view) { mutableStateOf(initialDraft ?: j3.settings.J3SettingsService.getInstance().values.value.pullDrafts) }
  Text(sheet.heading, fontWeight = FontWeight.SemiBold)
  sheet.repositories?.let { Line(j3.pulls.pullWords("repository"), it.name, it.slug) }
  sheet.commitLine?.let { Line("Commit", it) }
  sheet.pushLine?.let { Line("Push", it) }
  sheet.pullLine?.let { Line("Pull request", it) }
  sheet.repositories?.note?.let { Text(it, color = Kit.colors.inkMuted, style = Kit.type.secondary) }
  if (ShipStep.CREATE in view.plan.steps || (view.plan.refusal != null && "create" in sheet.button.lowercase())) {
    Field("Title") { TextField(title, Modifier.fillMaxWidth()) }
    Field("Description") { TextArea(body, Modifier.fillMaxWidth().heightIn(min = (Kit.size.controlH * 2).dp)) }
  }
  sheet.refusal?.let { Text(it, color = Kit.colors.danger) }
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically) {
    if (ShipStep.CREATE in view.plan.steps) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s1_5)) {
      Checkbox(draft, { draft = it })
      Text("Draft", modifier = Modifier.clickable { draft = !draft })
    }
    Box(Modifier.weight(1f))
    Button("Cancel", primary = false, enabled = true, onClick = actions.close)
    val text = j3.pulls.shipTitle(title.text.toString())
    val ready = sheet.refusal == null && (ShipStep.CREATE !in view.plan.steps || text.isNotEmpty())
    val press = { actions.run(view.facts, view.plan.steps, sheet.button, text, body.text.toString(), draft, null) }
    Button(sheet.button, primary = true, enabled = ready, onClick = press)
    // A dev run presses this very button, as the user does.
    val devPress by ShipSheetDev.press.collectAsState()
    androidx.compose.runtime.LaunchedEffect(devPress) {
      val asked = devPress ?: return@LaunchedEffect
      if (asked.isFor(view.facts.threadId, view) && ready && ShipSheetDev.press.compareAndSet(asked, null)) press()
    }
  }
}

@Composable
private fun Ended(view: ShipView.Ended, actions: ShipSheetActions) {
  val end = view.end
  val done = end.copy(failed = null, reason = null).sentence(view.facts.branch).takeIf { end.done.isNotEmpty() }
  val failed = end.failed?.let { j3.pulls.shipEnded(emptyList(), it, end.reason, null, null) }
  Text(buildString {
    if (done != null) append(done)
  }.ifEmpty { if (failed == null) end.sentence(view.facts.branch) else "" })
  failed?.let { Text(it, color = Kit.colors.danger) }
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2), verticalAlignment = Alignment.CenterVertically) {
    if (view.problem == GhProblem.NotSignedIn) Button("Sign in in terminal", primary = false, enabled = true) { actions.signIn(view.facts.workDir) }
    Box(Modifier.weight(1f))
    Button("Close", primary = false, enabled = true, onClick = actions.close)
    if (end.left.isNotEmpty()) {
      val button = j3.pulls.shipButton(end.left)
      // Only the step that is left, with what was written for the pull request.
      val press = { actions.run(view.facts, end.left, button, view.title, view.body, view.draft, end) }
      Button(button, primary = true, enabled = true, onClick = press)
      val devPress by ShipSheetDev.press.collectAsState()
      androidx.compose.runtime.LaunchedEffect(devPress) {
        val asked = devPress ?: return@LaunchedEffect
        if (asked.isFor(view.facts.threadId, view) && ShipSheetDev.press.compareAndSet(asked, null)) press()
      }
    }
  }
}

@Composable
private fun Line(label: String, value: String, slug: String? = null) {
  Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s3)) {
    Text(label, color = Kit.colors.inkMuted, modifier = Modifier.width(ShipSize.label.dp))
    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s1), verticalAlignment = Alignment.CenterVertically) {
      Text(value)
      if (slug != null) Text("· $slug", color = Kit.colors.inkMuted, style = Kit.type.secondary)
    }
  }
}

@Composable
private fun Field(label: String, content: @Composable () -> Unit) {
  Column(verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s1)) {
    Text(label, color = Kit.colors.inkMuted, style = Kit.type.secondary)
    content()
  }
}

@Composable
private fun Step(done: Boolean?, words: String) {
  Row(horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s2)) {
    Text(if (done == true) "✓" else "…", color = if (done == true) Kit.colors.success else Kit.colors.inkMuted, modifier = Modifier.width(KitSpace.dp.s4))
    Text(words, fontFamily = null)
  }
}

@Composable
private fun Button(text: String, primary: Boolean, enabled: Boolean, onClick: () -> Unit) {
  KitButton(text, onClick, kind = if (primary) ButtonKind.Primary else ButtonKind.Default, enabled = enabled)
}
