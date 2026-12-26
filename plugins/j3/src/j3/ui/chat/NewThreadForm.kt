package j3.ui.chat

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import j3.ui.SCRATCH_PROJECT
import j3.ui.kit.ComposerLimits
import j3.ui.kit.Kit
import j3.ui.kit.KitColor
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.KitTooltip
import org.jetbrains.jewel.ui.component.Text
import java.text.MessageFormat
import java.util.ResourceBundle

private val formLabels by lazy { ResourceBundle.getBundle("messages.J3NewThreadForm") }
private fun formLabel(key: String, vararg values: String) = MessageFormat.format(formLabels.getString(key), *values)

internal fun placeHint(row: NewThreadChoices, cloning: Boolean): String? {
  if (placeParts(row, cloning).kind != PlaceKind.CHOICE) return null
  return formLabel(if (row.worktree) "worktree" else "checkout")
}

internal fun startSettings(state: ChatState): List<String> {
  val default = formLabel("default")
  val last = state.newThread?.lastReportedModel?.takeIf { it.isNotBlank() }
  val model = when {
    state.gonePick != null -> state.gonePick.instead
    state.modelId != null -> chosen(state.models, state.modelId)?.label ?: formLabel("requested", state.modelId)
    last != null -> formLabel("last", last)
    else -> default
  }
  val effort = when {
    state.effortId == null -> default
    state.efforts.isEmpty() -> formLabel("requested", state.effortId)
    else -> chosen(state.efforts, state.effortId)?.label ?: default
  }
  return listOf(formLabel("model", model), formLabel("effort", effort))
}

/** The question at the head of the form: `What should the agent do in j3?`; with no project `What should the agent do?`. */
fun formHeading(projectName: String?): String = if (projectName.isNullOrBlank()) "What should the agent do?" else "What should the agent do in $projectName?"

/** The name of the project of [row] for the heading; null for a thread without a project, and while the row is not known. */
fun projectNameOf(row: NewThreadChoices?): String? =
  row?.takeIf { it.project != SCRATCH_PROJECT }?.let { choices -> choices.projects.firstOrNull { it.path == choices.project }?.name }

/** What stands for the branch of a worktree while the prompt is blank. */
const val BRANCH_NAMED_LATER = "j3/…named from the prompt"

/** What the row says when git could not be read in the folder of the project. */
const val GIT_UNREAD = "git could not be read"

/** What the row says on a computer without git. */
const val GIT_MISSING = "Git is not installed"

/** What the base chooser says for no base branch. */
const val WHERE_CHECKOUT_IS = "where the checkout is"

/**
 * The branch a new worktree gets for [prompt], as [j3.worktrees.WorktreeManager.create] names it. Git is not asked:
 * a name that is taken gets `-2`, `-3` at Start, and the branch widget then says the real name.
 */
fun branchPreview(prompt: String, prefix: String = j3.worktrees.branchPrefixOf(j3.worktrees.WorktreeRoot.prefix)): String =
  if (prompt.isBlank()) prefix + BRANCH_NAMED_LATER.removePrefix("j3/") else prefix + j3.worktrees.slug(prompt)

/**
 * The text a new worktree is named from: what the session is handed as the message, which is the review comments
 * that wait and then what was typed ([j3.review.formatReview]).
 */
fun namedFrom(prompt: String, comments: List<j3.review.ReviewComment>): String = j3.review.formatReview(comments, prompt)

/**
 * The first line of the box in words: the [project]; the [place] that is chosen, null when no worktree is on offer;
 * for a worktree the branch it starts [from] and the [branch] it gets; for the checkout the branch it is [on], null
 * when it is on none or that was not read.
 */
data class WhereRow(val project: String, val place: String?, val from: String?, val branch: String?, val on: String? = null)

/** [WhereRow] for [row], a checkout on [checkoutBranch], and what the box holds ([prompt]). */
fun whereRow(row: NewThreadChoices, checkoutBranch: String?, prompt: String): WhereRow {
  val project = row.projects.firstOrNull { it.path == row.project }?.name ?: NO_PROJECT
  return when {
    !row.canWorktree -> WhereRow(project, place = null, from = null, branch = null)
    row.worktree -> WhereRow(project, NEW_WORKTREE, from = row.baseBranch ?: checkoutBranch ?: WHERE_CHECKOUT_IS, branch = branchPreview(prompt))
    else -> WhereRow(project, THIS_CHECKOUT, from = null, branch = null, on = checkoutBranch)
  }
}

/** The list of the base chooser: where the checkout is, then the branches. */
fun baseChoices(row: NewThreadChoices): List<String> = listOf(WHERE_CHECKOUT_IS) + row.baseBranches

/** The row of [baseChoices] that is chosen. */
fun baseChosen(row: NewThreadChoices): Int = row.baseBranch?.let { row.baseBranches.indexOf(it) + 1 }?.coerceAtLeast(0) ?: 0

/** What a row of the project chooser does: moves the thread to a project, or adds one in a way of [j3.projects.ADD_PROJECT_WAYS]. */
sealed interface ProjectPick {
  data class Project(val path: String) : ProjectPick
  data class Add(val way: String) : ProjectPick
}

/**
 * The list of the project chooser: the [labels], with a line before the row [lineBefore], and the row that is
 * [chosen]. The projects, `No project` last, then the ways to add a project.
 */
class ProjectEntries(val labels: List<String>, val lineBefore: Int, val chosen: Int, private val picks: List<ProjectPick>) {
  /** What the row [index] does; null for the project the thread has, and for no row. */
  fun pick(index: Int): ProjectPick? = picks.getOrNull(index)?.takeIf { index != chosen }
}

/** [ProjectEntries] for [row]. The third way of [j3.projects.ADD_PROJECT_WAYS], no project, is a row of the projects. */
fun projectEntries(row: NewThreadChoices): ProjectEntries {
  val ways = j3.projects.ADD_PROJECT_WAYS.filter { it != NO_PROJECT }
  return ProjectEntries(
    labels = row.projects.map { it.name } + ways, lineBefore = row.projects.size, chosen = row.projects.indexOfFirst { it.path == row.project },
    picks = row.projects.mapNotNull { choice -> choice.path?.let { ProjectPick.Project(it) } } + ways.map { ProjectPick.Add(it) },
  )
}

/** Whether Start can be pressed: there is a prompt or an attachment, and the thread takes a message. */
fun canStart(text: String, attachments: Int, canSend: Boolean): Boolean = canSend && (text.isNotBlank() || attachments > 0)

/** What Enter does in the box. */
enum class EnterDoes { NEW_LINE, SEND, STEER }

/**
 * What Enter does. In the form Enter is a new line and ⌘⏎ starts: a first prompt is often several lines. In a
 * started thread Enter sends, ⇧⏎ is a new line, and ⌘⏎ hands the message to a turn that runs and takes it.
 */
fun enterDoes(form: Boolean, command: Boolean, shift: Boolean, running: Boolean, canSteer: Boolean): EnterDoes = when {
  shift -> EnterDoes.NEW_LINE
  form -> if (command) EnterDoes.SEND else EnterDoes.NEW_LINE
  command && running && canSteer -> EnterDoes.STEER
  else -> EnterDoes.SEND
}

/** What the tab of a thread draws. */
enum class TabShows { NOTHING, FORM, CONVERSATION }

/**
 * The tab is the form while the thread has no message ([row] is there and not locked), and while the first steps of
 * its project or a clone are drawn ([firstSteps]). Until the row is known, a tab with no line ([items]) and no
 * [problem] to say draws nothing: not a conversation that gives way to the form a moment later. A tab that was the
 * form [before] stays it meanwhile.
 */
fun tabShows(row: NewThreadChoices?, firstSteps: Boolean, items: Int, problem: Boolean = false, before: TabShows? = null): TabShows = when {
  firstSteps -> TabShows.FORM
  row?.locked == false -> TabShows.FORM
  // A form whose thread moved to another project: its row is worked out again, and its box stays.
  row == null && items == 0 && !problem && before == TabShows.FORM -> TabShows.FORM
  row == null && items == 0 && !problem -> TabShows.NOTHING
  else -> TabShows.CONVERSATION
}

/** The tooltip of the agent button, with the [shortcut] of its action when it has one. */
fun pickerTip(shortcut: String?): String = "Agent, model and effort" + if (shortcut.isNullOrBlank()) "" else " ($shortcut)"

/** The tooltip of Start. */
val START_TIP: String = "Start the thread (${commandKey("⏎")})"

/** Every colour of words of the form on its ground, in the theme [dark]: for the states sheet and its test. */
fun formInks(dark: Boolean): List<j3.ui.Ink> {
  fun of(color: KitColor) = color.of(dark)
  val box = of(KitColor.SurfaceFrame)
  return listOf(
    j3.ui.Ink("heading of the form", of(KitColor.Ink), of(KitColor.SurfaceIsland)),
    j3.ui.Ink("word between two parts", of(KitColor.InkMuted), box),
    j3.ui.Ink("branch of the worktree", of(KitColor.Ink), box),
    j3.ui.Ink("half that is on", of(KitColor.Ink), of(KitColor.Selection)),
    j3.ui.Ink("half that is off", of(KitColor.Ink), box),
    j3.ui.Ink("agent button", of(KitColor.Ink), box),
    j3.ui.Ink("permissions button", of(KitColor.Ink), box),
    j3.ui.Ink("key of Start", of(KitColor.InkMuted), box),
    j3.ui.Ink(j3.ui.kit.PRIMARY_BUTTON, of(KitColor.InkOnAccent), of(KitColor.Accent)),
  )
}

/** For a dev run: what the form of a thread draws now, by its thread. */
internal object FormSeen {
  class Said(val heading: String, val where: WhereRow?, val start: Boolean, val prompt: String, val focused: Boolean, val placeholder: String = "")

  val at = java.util.concurrent.ConcurrentHashMap<String, Said>()
}

/**
 * The head of the form: the question, and for a project that has had no thread yet the line under it, which says
 * when it was added or that it is being cloned, and its folder.
 */
@Composable
internal fun FormHead(heading: String, first: FirstStepsState?) {
  Column(verticalArrangement = Arrangement.spacedBy(S.s1)) {
    Text(heading, style = Kit.type.title)
    if (first != null) {
      val lead = headLead(first.clone, first.added)
      Text(buildAnnotatedString {
        withStyle(SpanStyle(color = Kit.colors.inkMuted)) { append(lead) }
        withStyle(SpanStyle(fontFamily = Kit.type.code.fontFamily, fontSize = Kit.type.code.fontSize, color = Kit.colors.ink)) { append(first.folder) }
      })
    }
  }
}

/**
 * The first line of the box: the project, `in` the place, and `on` the branch of the checkout or `from` the base and
 * the `branch` the worktree gets, which follows the prompt as it is typed. A word is drawn only before a part that
 * is drawn. Each choice applies at once. While a clone makes the folder there is no place to choose.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WhereLine(
  row: NewThreadChoices, cloning: Boolean, prompt: String, onProject: (ProjectPick) -> Unit, onWorktree: (Boolean) -> Unit, onBase: (String?) -> Unit,
  onRetry: () -> Unit = {},
) {
  val dim = Kit.colors.inkMuted
  val soft = Kit.colors.ink
  val where = whereRow(row, row.checkoutBranch, prompt)
  val parts = placeParts(row, cloning)
  FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s1_5), verticalArrangement = Arrangement.spacedBy(S.s1_5)) {
    @Composable fun word(text: String) = Text(text, color = dim, style = Kit.type.secondary, modifier = Modifier.align(Alignment.CenterVertically))
    @Composable fun mono(text: String) = Text(text, style = Kit.type.code, color = soft, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                               modifier = Modifier.align(Alignment.CenterVertically))
    // A select: the projects are a list that grows ([j3.ui.choiceControl]). Under a line, the ways to add one.
    val entries = projectEntries(row)
    j3.ui.J3Select(
      items = entries.labels, selected = entries.chosen.coerceAtLeast(0), onSelect = { index -> entries.pick(index)?.let(onProject) },
      modifier = Modifier.widthIn(min = ComposerLimits.projectMin, max = ComposerLimits.projectMax).align(Alignment.CenterVertically), name = "project", lineBefore = entries.lineBefore,
    )
    when (parts.kind) {
      PlaceKind.NONE -> {}
      // Whether the folder is a repository is not known: no place is offered, and none is said to be missing.
      PlaceKind.UNREAD, PlaceKind.NO_GIT -> {
        word("· ${if (parts.kind == PlaceKind.NO_GIT) GIT_MISSING else GIT_UNREAD} ·")
        Text(TRY_AGAIN, color = Kit.colors.link, style = Kit.type.secondary, maxLines = 1, softWrap = false,
             modifier = Modifier.align(Alignment.CenterVertically).clickable(onClick = onRetry))
      }
      PlaceKind.CLONING -> word("· the place can be chosen when the clone is done")
      PlaceKind.THIS_FOLDER -> {
        word("in")
        Text("this folder", style = Kit.type.secondary, modifier = Modifier.align(Alignment.CenterVertically))
        word("· no git, so no worktree to choose")
      }
      PlaceKind.CHOICE -> {
        word("in")
        // Two fixed choices: tabs ([j3.ui.choiceControl]).
        val (offered, tip) = worktreeHalf(row)
        Box(Modifier.align(Alignment.CenterVertically)) { PlaceSwitch(row.worktree, offered, tip) { wanted -> if (wanted != row.worktree) onWorktree(wanted) } }
        where.from?.let { from ->
          word("from")
          val branches = listOf<String?>(null) + row.baseBranches
          // The branches are a list that grows. The field says the branch the worktree starts from, also when that is where the checkout is.
          j3.ui.J3Select(
            items = baseChoices(row), selected = baseChosen(row),
            onSelect = { index -> if (index in branches.indices && branches[index] != row.baseBranch) onBase(branches[index]) },
            modifier = Modifier.widthIn(min = ComposerLimits.branchMin, max = ComposerLimits.branchMax).align(Alignment.CenterVertically), name = "base", fieldText = from, mono = true,
          )
        }
        // In a narrow tab the word and its branch go to the next line together.
        where.branch?.let { branch ->
          Row(Modifier.align(Alignment.CenterVertically), horizontalArrangement = Arrangement.spacedBy(S.s1_5), verticalAlignment = Alignment.CenterVertically) {
            Text("branch", color = dim, style = Kit.type.secondary, maxLines = 1, softWrap = false)
            Text(branch, style = Kit.type.code, color = soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
        where.on?.let { branch ->
          word("on")
          mono(branch)
        }
      }
    }
  }
  placeHint(row, cloning)?.let { Text(it, style = Kit.type.secondary, color = Kit.colors.inkMuted) }
}

/** `This checkout`, `New worktree`: two fixed choices, as the tabs of every switch of j3 (board `Filters`). */
@Composable
internal fun PlaceSwitch(worktree: Boolean, worktreeOffered: Boolean = true, worktreeTip: String = WORKTREE_TIP, onChoose: (Boolean) -> Unit) {
  // A word that cannot be picked is quiet, and its tooltip says why.
  val words = listOf(
    j3.ui.TabWord(THIS_CHECKOUT, tip = "The agent works in the project folder itself"),
    j3.ui.TabWord(NEW_WORKTREE, enabled = worktreeOffered, tip = worktreeTip),
  )
  j3.ui.TabsRow(words, if (worktree) 1 else 0, { at -> onChoose(at == 1) }, name = "place")
}

/** Start: the one filled button of the form. */
@Composable
internal fun StartButton(enabled: Boolean, onClick: () -> Unit) {
  KitTooltip(START_TIP) {
    j3.ui.kit.KitButton("Start", onClick, kind = j3.ui.kit.ButtonKind.Primary, enabled = enabled)
  }
}

/** For a dev run: the cards under the box of a thread, by its thread. */
internal object StartFromSeen {
  val at = java.util.concurrent.ConcurrentHashMap<String, List<StartCard>>()
}

/**
 * `Start from`, under the box: the ways to start from something, as cards. A press changes the form and nothing
 * else: nothing is sent to an agent before Start. With no card the heading is not drawn.
 */
@Composable
internal fun StartFrom(state: ChatState, model: ChatViewModel, pullCard: () -> Pair<StartCard, UnderPress>? = { null }) {
  // One card to continue a thread, `Review PR #N` for the newest open pull request read for the project, and up to two prompts used before.
  val pull = androidx.compose.runtime.remember(state) { pullCard() }
  val host = j3.ui.LocalHostPanel.current
  var pullAt by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
  val cards = listOfNotNull(state.continueCard?.let { it to { model.toggleContinue(state.continueSource); Unit } }, pull?.let { (card, press) -> card to { press(host(), pullAt) } }) + state.recent.map { (card, text) -> card to { model.useRecent(text) } }
  androidx.compose.runtime.SideEffect { StartFromSeen.at[model.threadId] = cards.map { it.first } }
  if (cards.isEmpty()) return
  StartFromCards(cards) { card, bounds -> if (card === pull?.first) pullAt = bounds }
}

/** The heading and the cards of `Start from`, as board 4 draws them. */
@Composable
internal fun StartFromCards(cards: List<Pair<StartCard, () -> Unit>>, placed: (StartCard, androidx.compose.ui.geometry.Rect) -> Unit = { _, _ -> }) {
  Column(verticalArrangement = Arrangement.spacedBy(S.s2)) {
    Text("Start from", style = Kit.type.secondary, color = Kit.colors.inkMuted)
    for ((card, press) in cards) {
      val shape = RoundedCornerShape(KitRadius.dp.popup)
      Column(Modifier.fillMaxWidth().onGloballyPositioned { placed(card, it.boundsInRoot()) }.clip(shape).border(KitSpace.stroke, if (card.chosen) Kit.colors.accent else Kit.colors.border, shape).clickable(onClick = press)
               .padding(horizontal = S.s2, vertical = S.s2)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text(card.title, style = Kit.type.bodyStrong, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
          if (card.chosen) j3.ui.Tick(Kit.colors.accentText)
        }
        Text(card.line, color = Kit.colors.inkMuted, style = Kit.type.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
  }
}

/**
 * The tab of a thread that has no message: the question, the [box] with where the thread works, the prompt and who
 * answers, and under it the ways to start from something. For a project that has had no thread yet the first steps
 * and what j3 found stand there; a clone that makes the folder has its line above the box.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NewThreadForm(state: ChatState, model: ChatViewModel, tab: ThreadTabActions, box: @Composable () -> Unit) {
  val first = state.firstSteps
  val heading = formHeading(first?.name ?: projectNameOf(state.newThread))
  // A project just added is drawn from the top, its last line at the foot of the tab; the form alone stands in the middle.
  Box(Modifier.fillMaxSize(), contentAlignment = if (first != null) Alignment.TopCenter else Alignment.Center) {
    val frame = Modifier.widthIn(max = ComposerLimits.form).fillMaxWidth()
    Column(
      frame.verticalScroll(rememberScrollState()).padding(horizontal = S.s6, vertical = S.s4),
      verticalArrangement = Arrangement.spacedBy(S.s4),
    ) {
      FormHead(heading, first)
      first?.clone?.let { clone -> CloneCard(clone, cancel = tab.cancelClone, retry = { tab.retryClone(clone.folder) }) }
      state.readProblem?.let { Text(it, color = Kit.colors.warning) }
      state.gone?.let { gone -> GoneFolderBar(gone, model, tab.settle) }
      Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(S.s1)) {
        box()
        if (state.newThread?.locked == false && state.missingAgent == null) {
          FlowRow(horizontalArrangement = Arrangement.spacedBy(S.s4), verticalArrangement = Arrangement.spacedBy(S.s1)) {
            for (setting in startSettings(state)) Text(setting, style = Kit.type.secondary, color = Kit.colors.inkMuted)
          }
        }
      }
      if (first == null) StartFrom(state, model, tab.pullReviewCard)
      if (first != null) {
        FirstStepsBlock(first, { model.initGit() }, tab.firstSteps)
        FirstStepsFoot(first)
      }
    }
  }
}
