package j3.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import j3.ui.J3Palette
import j3.ui.SCRATCH_PROJECT
import j3.ui.shadeColor
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip

/** The question at the head of the form: `What should the agent do in j3?`; with no project `What should the agent do?`. */
fun formHeading(projectName: String?): String = if (projectName.isNullOrBlank()) "What should the agent do?" else "What should the agent do in $projectName?"

/** The name of the project of [row] for the heading; null for a thread without a project, and while the row is not known. */
fun projectNameOf(row: NewThreadChoices?): String? =
  row?.takeIf { it.project != SCRATCH_PROJECT }?.let { choices -> choices.projects.firstOrNull { it.path == choices.project }?.name }

/** What stands for the branch of a worktree while the prompt is blank. */
const val BRANCH_NAMED_LATER = "j3/…named from the prompt"

/** What the row says when git could not be read in the folder of the project. */
const val GIT_UNREAD = "git could not be read"

/** What the base chooser says for no base branch. */
const val WHERE_CHECKOUT_IS = "where the checkout is"

/**
 * The branch a new worktree gets for [prompt], as [j3.worktrees.WorktreeManager.create] names it. Git is not asked:
 * a name that is taken gets `-2`, `-3` at Start, and the branch widget then says the real name.
 */
fun branchPreview(prompt: String): String = if (prompt.isBlank()) BRANCH_NAMED_LATER else "j3/" + j3.worktrees.slug(prompt)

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
const val START_TIP = "Start the thread (⌘⏎)"

/** Every colour of words of the form on its ground, in the theme [dark]: for the states sheet and its test. */
fun formInks(dark: Boolean): List<j3.ui.Ink> {
  fun of(shade: j3.ui.Shade) = if (dark) shade.dark else shade.light
  val box = of(J3Palette.hover)
  return listOf(
    j3.ui.Ink("heading of the form", of(J3Palette.text), of(J3Palette.panel)), j3.ui.Ink("word between two parts", of(J3Palette.boxDim), box),
    j3.ui.Ink("branch of the worktree", of(J3Palette.soft), box), j3.ui.Ink("half that is on", of(J3Palette.text), of(J3Palette.selection)),
    j3.ui.Ink("half that is off", of(J3Palette.soft), box), j3.ui.Ink("agent button", of(J3Palette.text), of(J3Palette.markGround)),
    j3.ui.Ink("permissions button", of(J3Palette.text), box), j3.ui.Ink("key of Start", of(J3Palette.boxDim), box),
    // Start is the main button: white on the accent, the one ink the boards draw under the limit ([j3.ui.KNOWN_LOW_CONTRAST]).
    j3.ui.Ink("main button", of(J3Palette.onAccent), of(J3Palette.accent)),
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
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text(heading, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold)
    if (first != null) {
      val lead = headLead(first.clone, first.added)
      Text(buildAnnotatedString {
        withStyle(SpanStyle(color = shadeColor(J3Palette.dim))) { append(lead) }
        withStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = shadeColor(J3Palette.soft))) { append(first.folder) }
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
  val dim = shadeColor(J3Palette.boxDim)
  val soft = shadeColor(J3Palette.soft)
  val where = whereRow(row, row.checkoutBranch, prompt)
  val parts = placeParts(row, cloning)
  FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    @Composable fun word(text: String) = Text(text, color = dim, fontSize = 12.5.sp, modifier = Modifier.align(Alignment.CenterVertically))
    @Composable fun mono(text: String) = Text(text, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = soft, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                               modifier = Modifier.align(Alignment.CenterVertically))
    // A select: the projects are a list that grows ([j3.ui.choiceControl]). Under a line, the ways to add one.
    val entries = projectEntries(row)
    j3.ui.J3Select(
      items = entries.labels, selected = entries.chosen.coerceAtLeast(0), onSelect = { index -> entries.pick(index)?.let(onProject) },
      modifier = Modifier.widthIn(min = 100.dp, max = 220.dp).align(Alignment.CenterVertically), name = "project", lineBefore = entries.lineBefore,
    )
    when (parts.kind) {
      PlaceKind.NONE -> {}
      // Whether the folder is a repository is not known: no place is offered, and none is said to be missing.
      PlaceKind.UNREAD -> {
        word("· $GIT_UNREAD ·")
        Text(TRY_AGAIN, color = JewelTheme.globalColors.outlines.focused, fontSize = 12.5.sp, maxLines = 1, softWrap = false,
             modifier = Modifier.align(Alignment.CenterVertically).clickable(onClick = onRetry))
      }
      PlaceKind.CLONING -> word("· the place can be chosen when the clone is done")
      PlaceKind.THIS_FOLDER -> {
        word("in")
        Text("this folder", fontSize = 12.5.sp, modifier = Modifier.align(Alignment.CenterVertically))
        word("· no git, so no worktree to choose")
      }
      PlaceKind.CHOICE -> {
        word("in")
        // Two fixed choices: a segmented control ([j3.ui.choiceControl] gives pills for them).
        val (offered, tip) = worktreeHalf(row)
        Box(Modifier.align(Alignment.CenterVertically)) { PlaceSwitch(row.worktree, offered, tip) { wanted -> if (wanted != row.worktree) onWorktree(wanted) } }
        where.from?.let { from ->
          word("from")
          val branches = listOf<String?>(null) + row.baseBranches
          // The branches are a list that grows. The field says the branch the worktree starts from, also when that is where the checkout is.
          j3.ui.J3Select(
            items = baseChoices(row), selected = baseChosen(row),
            onSelect = { index -> if (index in branches.indices && branches[index] != row.baseBranch) onBase(branches[index]) },
            modifier = Modifier.widthIn(min = 80.dp, max = 240.dp).align(Alignment.CenterVertically), name = "base", fieldText = from, mono = true,
          )
        }
        // In a narrow tab the word and its branch go to the next line together.
        where.branch?.let { branch ->
          Row(Modifier.align(Alignment.CenterVertically), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("branch", color = dim, fontSize = 12.5.sp, maxLines = 1, softWrap = false)
            Text(branch, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
        where.on?.let { branch ->
          word("on")
          mono(branch)
        }
      }
    }
  }
}

/** `This checkout | New worktree`: two halves in one outline, the chosen one filled. */
@Composable
internal fun PlaceSwitch(worktree: Boolean, worktreeOffered: Boolean = true, worktreeTip: String = WORKTREE_TIP, onChoose: (Boolean) -> Unit) {
  val line = shadeColor(J3Palette.strongLine)
  val shape = RoundedCornerShape(6.dp)
  @Composable fun half(label: String, on: Boolean, tip: String, choose: Boolean, offered: Boolean = true) {
    Tooltip(tooltip = { Text(tip) }) {
      // A half that cannot be pressed is dim, and its tooltip says why.
      Text(label, maxLines = 1, softWrap = false, fontSize = 12.5.sp,
           color = if (!offered) shadeColor(J3Palette.quiet) else if (on) JewelTheme.globalColors.text.normal else shadeColor(J3Palette.soft),
           modifier = Modifier.background(if (on) j3.ui.themeColor(j3.ui.ThemeKeys.SELECTION, J3Palette.selection) else Color.Transparent)
             .clickable(enabled = !on && offered) { onChoose(choose) }.padding(horizontal = 10.dp, vertical = 2.dp))
    }
  }
  Row(Modifier.clip(shape).border(1.dp, line, shape).height(androidx.compose.foundation.layout.IntrinsicSize.Min)) {
    half(THIS_CHECKOUT, !worktree, "The agent works in the project folder itself", choose = false)
    Box(Modifier.width(1.dp).fillMaxHeight().background(line))
    half(NEW_WORKTREE, worktree, worktreeTip, choose = true, offered = worktreeOffered)
  }
}

/** Start: the one filled button of the form. */
@Composable
internal fun StartButton(enabled: Boolean, onClick: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  val under by source.collectIsHoveredAsState()
  val hovered = j3.ui.LocalShown.current?.hovered ?: under
  val shape = RoundedCornerShape(6.dp)
  val look = j3.ui.diff.buttonLook(main = true, on = false, enabled = enabled, hover = hovered, dark = JewelTheme.isDark)
  Tooltip(tooltip = { Text(START_TIP) }) {
    Box(Modifier.clip(shape).background(look.ground?.let { j3.ui.argb(it) } ?: Color.Transparent).border(1.dp, j3.ui.argb(look.line), shape)
          .hoverable(source).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 12.dp, vertical = 3.dp)) {
      Text("Start", color = j3.ui.argb(look.text), fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
    }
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
internal fun StartFrom(state: ChatState, model: ChatViewModel) {
  // One card to continue a thread, and up to two prompts used before.
  val cards = listOfNotNull(state.continueCard?.let { it to { model.toggleContinue(state.continueSource); Unit } }) + state.recent.map { (card, text) -> card to { model.useRecent(text) } }
  androidx.compose.runtime.SideEffect { StartFromSeen.at[model.threadId] = cards.map { it.first } }
  if (cards.isEmpty()) return
  StartFromCards(cards)
}

/** The heading and the cards of `Start from`, as board 4 draws them. */
@Composable
internal fun StartFromCards(cards: List<Pair<StartCard, () -> Unit>>) {
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text("START FROM", color = shadeColor(J3Palette.boxDim), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.44.sp)
    for ((card, press) in cards) {
      val shape = RoundedCornerShape(8.dp)
      Column(Modifier.fillMaxWidth().clip(shape).border(1.dp, shadeColor(if (card.chosen) J3Palette.accent else J3Palette.line), shape).clickable(onClick = press)
               .padding(horizontal = 10.dp, vertical = 8.dp)) {
        Text(card.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(card.line, color = shadeColor(J3Palette.boxDim), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
  }
}

/**
 * The tab of a thread that has no message: the question, the [box] with where the thread works, the prompt and who
 * answers, and under it the ways to start from something. For a project that has had no thread yet the first steps
 * and what j3 found stand there; a clone that makes the folder has its line above the box.
 */
@Composable
internal fun NewThreadForm(state: ChatState, model: ChatViewModel, tab: ThreadTabActions, box: @Composable () -> Unit) {
  val first = state.firstSteps
  val heading = formHeading(first?.name ?: projectNameOf(state.newThread))
  // A project just added is drawn from the top, its last line at the foot of the tab; the form alone stands in the middle.
  Box(Modifier.fillMaxSize(), contentAlignment = if (first != null) Alignment.TopCenter else Alignment.Center) {
    val frame = Modifier.widthIn(max = 760.dp).fillMaxWidth()
    Column(
      if (first != null) frame.fillMaxHeight().padding(start = 32.dp, end = 32.dp, top = 28.dp, bottom = 20.dp) else frame.padding(24.dp),
      verticalArrangement = Arrangement.spacedBy(if (first != null) 16.dp else 18.dp),
    ) {
      FormHead(heading, first)
      first?.clone?.let { clone -> CloneCard(clone, cancel = tab.cancelClone, retry = { tab.retryClone(clone.folder) }) }
      state.readProblem?.let { Text(it, color = JewelTheme.globalColors.text.warning) }
      state.gone?.let { gone -> GoneFolderBar(gone, model, tab.settle) }
      box()
      if (first == null) StartFrom(state, model)
      if (first != null) {
        FirstStepsBlock(first, { model.initGit() }, tab.firstSteps)
        Spacer(Modifier.weight(1f))
        FirstStepsFoot(first)
      }
    }
  }
}
