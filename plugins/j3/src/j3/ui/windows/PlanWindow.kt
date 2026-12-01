package j3.ui.windows

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ex.ToolWindowEx
import j3.agents.AgentDefinition
import j3.agents.AgentDefinitions
import j3.permissions.PermissionMode
import j3.permissions.description
import j3.permissions.warning
import j3.threads.J3Thread
import j3.threads.TranscriptItem
import j3.threads.visibleItems
import j3.ui.addJ3ComposeTab
import j3.ui.chat.BuildChoice
import j3.ui.chat.PlanFoot
import j3.ui.chat.ThreadPlan
import j3.ui.chat.planFoot
import j3.ui.chat.planHeader
import j3.ui.chat.planNote
import j3.ui.chat.threadPlan
import j3.ui.panel.ThreadPanelController
import j3.workspace.J3Workspace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip

/** How many tabs of drafts that are in no file are remembered. */
private const val DRAFT_TABS_KEPT = 8

/** How often, at most, the conversation of the thread in front is read again for its plan while an agent writes. */
private const val PLAN_EVERY_MS = 300L

/**
 * What the Plan window shows: the [plan] of the thread [threadId] that is in front, what stands beside the title
 * ([header]), the [note] under the steps, and the [foot]. Made of one reading of the conversation, off the UI thread.
 */
data class PlanFront(
  val threadId: String, val plan: ThreadPlan, val header: String, val note: String, val foot: PlanFoot,
  /** Every draft of the thread, in order, for Plan history. */
  val drafts: List<j3.ui.chat.PlanDraft> = emptyList(),
  /** The folder the thread works in, where its plans are saved, and its project. */
  val folder: String = "", val project: String = "",
)

/** Which of the two actions of the header are there: [open] the plan as a file, and its [history]. */
data class PlanActions(val open: Boolean, val history: Boolean)

/**
 * The actions of the header for what the window shows. A plan that is steps only is no text to open, and has no
 * history: both are there for a thread with a draft. With nothing in front there is neither.
 */
fun planActions(front: PlanFront?): PlanActions = PlanActions(open = front?.plan?.draft != null, history = front?.drafts?.isNotEmpty() == true)

/** What opening a draft opens. */
sealed interface OpenPlan {
  /** The file the approved draft was written to, from the top of the thread's folder: a read-only tab of that file. */
  data class Saved(val relative: String) : OpenPlan

  /** The text of the draft in a read-only tab called [name], with no file on disk. */
  data class Text(val name: String, val text: String) : OpenPlan
}

/**
 * What "Open the plan as a file" opens for [draft]: its file, when it was approved and written to one; else its
 * text, in a tab that has no file. Nothing is written for a plan the user has not approved.
 */
fun openPlan(draft: j3.ui.chat.PlanDraft): OpenPlan =
  draft.savedAs?.takeIf { draft.state == j3.ui.chat.DraftState.APPROVED }?.let { OpenPlan.Saved(it) } ?: OpenPlan.Text(j3.ui.chat.draftTabName(draft), draft.text)


/**
 * The Plan window's content for the thread in front: [thread] with its conversation [items] as they are kept, and
 * its [agent], null for one that j3 has no definition of. Null, and the window is not on its stripe, with no thread
 * in front and for a thread with no plan. What a rewind cut is not read ([visibleItems]).
 */
fun planFront(thread: J3Thread?, items: List<TranscriptItem>, agent: AgentDefinition?): PlanFront? {
  if (thread == null) return null
  val plan = threadPlan(visibleItems(items)) ?: return null
  // An agent nobody knows says nothing about its answers: as one the user added.
  val known = agent ?: AgentDefinition(thread.agentId, thread.agentId) { error("not an agent to start") }
  return PlanFront(
    thread.id, plan, planHeader(plan), planNote(plan, plan.draft?.savedAs), planFoot(plan, known, thread.permissionMode, thread.modeBeforePlan),
    drafts = j3.ui.chat.planDrafts(visibleItems(items)), folder = thread.workDir, project = thread.projectPath,
  )
}

/**
 * What the window shows of [held] while the tab of the thread [visible] is in front: only what was read for that
 * very thread. What was read for the thread before is not shown, and not approved, in the moment before this one's is read.
 */
fun frontFor(visible: String?, held: PlanFront?): PlanFront? = held?.takeIf { it.threadId == visible }

/**
 * Follows the thread whose tab is in front and keeps what the Plan window shows of it ([front]). The window is on
 * its stripe only while that is something: with a file or a diff in front, with no tab, and for a thread with no
 * plan, it is not, and it holds nothing of the thread before. j3 never opens it.
 */
@Service(Service.Level.PROJECT)
internal class PlanWindowFollow(private val project: Project, private val scope: CoroutineScope) {
  private val _front = MutableStateFlow<PlanFront?>(null)
  val front: StateFlow<PlanFront?> = _front

  @OptIn(FlowPreview::class)
  fun start() {
    val controller = project.service<ThreadPanelController>()
    val sessions = j3.sessions.ThreadSessions.getInstance()
    scope.launch {
      // The conversation changes many times a second while an agent writes; a change of the tab is followed at once.
      combine(controller.visible, sessions.store.revision.sample(PLAN_EVERY_MS).onStart { emit(0L) }) { id, _ -> id }.collectLatest { id ->
        // Another tab came to the front: what is held is of the thread before, and goes before anything is read.
        if (_front.value?.threadId != id) {
          _front.value = null
          withContext(Dispatchers.EDT) { showOnStripe() }
        }
        val made = withContext(Dispatchers.Default) {
          val thread = id?.let { sessions.store.get(it) }
          planFront(thread, if (thread == null) emptyList() else sessions.store.peekTranscript(thread.id), thread?.let { AgentDefinitions.byId(it.agentId) })
        }
        _front.value = made
        withContext(Dispatchers.EDT) { showOnStripe() }
      }
    }
  }

  /** The tabs of the drafts that are in no file, by thread and review: a draft that is opened again comes to the front. On the UI thread only. */
  private val draftTabs = object : LinkedHashMap<String, j3.ui.files.PlanDraftFile>() {
    // A few are kept, so that a draft opened again comes to the front; the text of every draft ever opened is not.
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, j3.ui.files.PlanDraftFile>?): Boolean = size > DRAFT_TABS_KEPT
  }

  /**
   * Opens [draft] of the thread [threadId], which is the one in front: the file it was saved to, as a read-only tab,
   * or its text in a tab that has no file ([openPlan]). A file that is gone, or that is not inside the thread's
   * folder any more, links followed, is not opened: the text is. Nothing is written.
   */
  fun open(threadId: String, draft: j3.ui.chat.PlanDraft) {
    scope.launch(Dispatchers.EDT) {
      val held = _front.value?.takeIf { it.threadId == threadId } ?: return@launch
      val what = openPlan(draft)
      val opened = what is OpenPlan.Saved && held.folder.isNotEmpty() &&
                   j3.ui.right.openInEditor(project, held.folder, what.relative, owner = j3.ui.files.Owner(threadId, held.project, held.folder)) { _front.value?.threadId == threadId }
      if (opened || project.isDisposed) return@launch
      val key = "$threadId/${draft.key}"
      val file = draftTabs[key]?.takeIf { it.isValid && it.draft == draft.text } ?: j3.ui.files.PlanDraftFile(j3.ui.chat.draftTabName(draft), draft.text).also { draftTabs[key] = it }
      com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project).openFile(file, true)
    }
  }

  /** Puts the window on its stripe or takes it off, as [front] says. On the UI thread. */
  fun showOnStripe() {
    if (project.isDisposed) return
    val window = ToolWindowManager.getInstance(project).getToolWindow(J3Window.PLAN.id) ?: return
    val wanted = _front.value != null
    if (window.isAvailable != wanted) window.setAvailable(wanted)
  }
}

/** The Plan window, on the right stripe between Changes and Details: the steps of the plan of the thread in front, and its approval. */
internal class PlanWindowFactory : ToolWindowFactory, DumbAware {
  override suspend fun isApplicableAsync(project: Project): Boolean = J3Workspace.isWorkspace(project)

  // Not on the stripe until a thread with a plan is in front: said the way the platform asks for it, not by a change made while the window is being registered.
  override fun shouldBeAvailable(project: Project): Boolean = project.service<PlanWindowFollow>().front.value != null

  override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
    val follow = project.service<PlanWindowFollow>()
    val controller = project.service<ThreadPanelController>()
    toolWindow.addJ3ComposeTab("") {
      val held by follow.front.collectAsState()
      val visible by controller.visible.collectAsState()
      // Nothing of a thread that is no longer in front. What is picked and pressed is one thread's: another thread starts anew.
      frontFor(visible, held)?.let { now ->
        androidx.compose.runtime.key(now.threadId) {
          PlanWindowView(now) { key, choice, revision ->
            // Asked once more at the press: the answer goes to the thread that is in front, or nowhere.
            if (frontFor(controller.visible.value, follow.front.value)?.threadId == now.threadId) controller.answer(now.threadId, key, choice, revision)
          }
        }
      }
    }
    // Beside the title, dim: `draft 1 · 0 of 4`.
    (toolWindow as? ToolWindowEx)?.setTabActions(DimTitleAction { follow.front.value?.header })
    // What the window shows now, and nothing of a thread that is no longer in front.
    fun shown(): PlanFront? = frontFor(controller.visible.value, follow.front.value)
    val open = object : com.intellij.openapi.project.DumbAwareAction("Open the Plan as a File", "Open the plan as a file", J3Icons.OpenPlan) {
      override fun getActionUpdateThread() = com.intellij.openapi.actionSystem.ActionUpdateThread.EDT
      override fun update(e: com.intellij.openapi.actionSystem.AnActionEvent) {
        e.presentation.isEnabledAndVisible = planActions(shown()).open
      }

      override fun actionPerformed(e: com.intellij.openapi.actionSystem.AnActionEvent) {
        val now = shown() ?: return
        now.plan.draft?.let { follow.open(now.threadId, it) }
      }
    }
    val history = object : com.intellij.openapi.project.DumbAwareAction("Plan History", "Plan history", J3Icons.PlanHistory) {
      override fun getActionUpdateThread() = com.intellij.openapi.actionSystem.ActionUpdateThread.EDT
      override fun update(e: com.intellij.openapi.actionSystem.AnActionEvent) {
        e.presentation.isEnabledAndVisible = planActions(shown()).history
      }

      override fun actionPerformed(e: com.intellij.openapi.actionSystem.AnActionEvent) {
        val now = shown() ?: return
        val zone = java.time.ZoneId.systemDefault()
        val group = com.intellij.openapi.actionSystem.DefaultActionGroup()
        // The newest draft first. A row opens its draft: the file of an approved one, the text of any other.
        for (draft in j3.ui.chat.planHistory(now.drafts)) group.add(object : com.intellij.openapi.project.DumbAwareAction(j3.ui.chat.historyRow(draft, zone)) {
          init {
            templatePresentation.setText(j3.ui.chat.historyRow(draft, zone), false)
          }

          override fun actionPerformed(e: com.intellij.openapi.actionSystem.AnActionEvent) = follow.open(now.threadId, draft)
        })
        val popup = j3.ui.selectPopup(null, group, e.dataContext)
        val from = e.inputEvent?.component
        if (from != null && from.isShowing) popup.showUnderneathOf(from) else popup.showInBestPositionFor(e.dataContext)
      }
    }
    toolWindow.setTitleActions(listOf(open, history))
  }
}

/** The text of the note, with the path in it in the font of code, as its board has it. */
internal fun noteText(note: String): AnnotatedString = buildAnnotatedString {
  var at = 0
  for (path in Regex("docs/plans/\\S*?(?=[.]?(\\s|$))").findAll(note)) {
    append(note, at, path.range.first)
    withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(path.value) }
    at = path.range.last + 1
  }
  append(note, at, note.length)
}

/**
 * The Plan window as its board draws it, top to bottom: the steps with the agent's ticks, which are not to press;
 * the note in its dashed box; and at the foot, only while the review of the plan waits, `When it builds` with the
 * permissions to build in and `Approve plan and build`. [onApprove] gets the key of the review, the agent's own
 * answer, and the version of the review that was drawn: the answer the card of the plan gives for the same choice.
 */
@Composable
internal fun PlanWindowView(front: PlanFront, onApprove: (key: String, choiceId: String, revision: Int) -> Unit) {
  val soft = j3.ui.shadeColor(j3.ui.J3Palette.soft)
  val dim = j3.ui.shadeColor(j3.ui.J3Palette.dim)
  j3.ui.chat.ProvideChatMarkdown { PlanWindowBody(front, soft, dim, onApprove) }
}

@Composable
private fun PlanWindowBody(front: PlanFront, soft: Color, dim: Color, onApprove: (key: String, choiceId: String, revision: Int) -> Unit) {
  Column(Modifier.fillMaxSize()) {
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
      if (front.plan.steps.isNotEmpty()) Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for (step in front.plan.steps) {
          Row(Modifier.fillMaxWidth().padding(6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
            Box(Modifier.padding(top = 3.dp)) { StepMark(step.done) }
            // What the agent wrote for the step, drawn as its messages are: code, bold and links, not their marks.
            androidx.compose.runtime.key(step.text) { j3.ui.chat.MarkdownMessage(step.text, Modifier.weight(1f)) }
          }
        }
      }
      val dash = j3.ui.shadeColor(j3.ui.J3Palette.strongLine)
      Box(
        Modifier.padding(horizontal = 14.dp, vertical = 6.dp).fillMaxWidth()
          .drawBehind {
            val line = 1.dp.toPx()
            drawRoundRect(dash, Offset(line / 2, line / 2), androidx.compose.ui.geometry.Size(size.width - line, size.height - line), CornerRadius(8.dp.toPx()),
                          style = Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))))
          }
          .padding(horizontal = 10.dp, vertical = 8.dp),
      ) {
        Text(noteText(front.note), color = soft, fontSize = 12.sp)
      }
    }
    val foot = front.foot
    val review = front.plan.review
    if (foot == PlanFoot.None || review == null) return@Column
    val rule = j3.ui.shadeColor(j3.ui.J3Palette.hover)
    Column(
      Modifier.fillMaxWidth().drawBehind { drawLine(rule, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }.padding(horizontal = 12.dp, vertical = 10.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Text("When it builds", color = dim, fontSize = 12.sp)
      // The way that is picked, for this review: another review starts from its own first way.
      var picked by remember(front.threadId, review.key, review.revision, foot) { mutableStateOf((foot as? PlanFoot.Choose)?.chosen) }
      when (foot) {
        is PlanFoot.Choose -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
          Text("Permissions", color = soft)
          val now = picked ?: foot.chosen
          // One way is no choice: it is said, and nothing opens.
          if (foot.choices.size == 1) Text(j3.ui.chat.buildLabel(now), fontSize = 12.sp) else BuildChooser(foot.choices, now) { picked = it }
        }
        is PlanFoot.Plain -> Text(foot.line, color = soft, fontSize = 12.sp)
        is PlanFoot.CardOnly -> Text(foot.line, color = soft, fontSize = 12.sp)
        PlanFoot.None -> {}
      }
      val answer = when (foot) {
        is PlanFoot.Choose -> (picked ?: foot.chosen).choiceId
        is PlanFoot.Plain -> foot.choiceId
        else -> null
      }
      if (answer != null) {
        // One press for a review as it is drawn: a second one answers nothing, and says nothing either.
        var pressed by remember(front.threadId, review.key, review.revision) { mutableStateOf(false) }
        val accent = j3.ui.shadeColor(j3.ui.J3Palette.accent)
        val shape = RoundedCornerShape(6.dp)
        Tooltip(tooltip = { Text("Approve the plan and switch to Normal mode") }) {
          Box(
            Modifier.fillMaxWidth().clip(shape).background(if (pressed) accent.copy(alpha = 0.4f) else accent, shape)
              .clickable(enabled = !pressed, role = Role.Button) { pressed = true; onApprove(review.key, answer, review.revision) }
              .padding(horizontal = 12.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
          ) {
            Text("Approve plan and build", color = Color.White, fontWeight = FontWeight.Medium, maxLines = 1)
          }
        }
      }
    }
  }
}

/** The box of a step: empty, or filled with a tick when the agent says the step is done. It is the agent's: nothing happens on a click. */
@Composable
private fun StepMark(done: Boolean) {
  val accent = j3.ui.shadeColor(j3.ui.J3Palette.accent)
  val line = j3.ui.shadeColor(j3.ui.J3Palette.dim)
  val shape = RoundedCornerShape(3.dp)
  Box(Modifier.size(13.dp).background(if (done) accent else Color.Transparent, shape).border(1.dp, if (done) accent else line, shape), contentAlignment = Alignment.Center) {
    if (done) Canvas(Modifier.size(9.dp)) {
      val stroke = 1.6.dp.toPx()
      drawLine(Color.White, Offset(size.width * 0.12f, size.height * 0.55f), Offset(size.width * 0.4f, size.height * 0.82f), stroke, StrokeCap.Round)
      drawLine(Color.White, Offset(size.width * 0.4f, size.height * 0.82f), Offset(size.width * 0.9f, size.height * 0.2f), stroke, StrokeCap.Round)
    }
  }
}

/**
 * The permissions to build in: the mode in force and a chevron, with no outline, as a select whose choices do not fit as tabs. Its list opens above
 * it, since it stands at the foot of the window: each way with the line that says what the mode lets through.
 */
@Composable
private fun BuildChooser(choices: List<BuildChoice>, chosen: BuildChoice, onPick: (BuildChoice) -> Unit) {
  val colors = JewelTheme.globalColors
  val amber = j3.ui.shadeColor(j3.ui.J3Palette.amber)
  var open by remember { mutableStateOf(false) }
  var closedAt by remember { mutableStateOf(0L) }
  var height by remember { mutableStateOf(0) }
  fun close() {
    closedAt = System.currentTimeMillis()
    open = false
  }
  val shape = RoundedCornerShape(6.dp)
  Box {
    Tooltip(tooltip = { Text(j3.ui.chat.buildLabel(chosen)) }) {
      Row(
        Modifier.onSizeChanged { height = it.height }.clip(shape)
          .clickable(role = Role.Button) { if (!open && System.currentTimeMillis() - closedAt > 250) open = true }.padding(horizontal = 8.dp, vertical = 1.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(j3.ui.chat.buildLabel(chosen), fontSize = 12.sp, maxLines = 1, softWrap = false, color = if (chosen.mode == PermissionMode.FULL_ACCESS) amber else colors.text.normal)
        j3.ui.Chevron(colors.text.normal)
      }
    }
    if (!open) return@Box
    androidx.compose.ui.window.Popup(
      alignment = Alignment.BottomEnd, offset = IntOffset(0, -(height + 4)), onDismissRequest = { close() },
      properties = androidx.compose.ui.window.PopupProperties(focusable = true),
      onPreviewKeyEvent = { event -> if (event.key == Key.Escape) { if (event.type == KeyEventType.KeyDown) close(); true } else false },
    ) {
      j3.ui.CloseWhenAppLeft { close() }
      // The list of every select of j3 ([j3.ui.selectLook]).
      val look = j3.ui.selectLook(focused = false, open = true, enabled = true, placeholder = false, dark = JewelTheme.isDark).list
      val list = RoundedCornerShape(look.radius.dp)
      Column(Modifier.width(300.dp).background(j3.ui.argb(look.ground), list).border(1.dp, j3.ui.argb(look.line), list).padding(look.padding.dp)) {
        for (choice in choices) {
          val on = choice == chosen
          // The way in force has a tick at its row's end, and no ground: only the row under the pointer is filled.
          val hover = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
          val over by hover.collectIsHoveredAsState()
          val row = j3.ui.listRowLook(chosen = on, under = over, look)
          Row(
            Modifier.fillMaxWidth().then(row.ground?.let { Modifier.background(j3.ui.argb(it), RoundedCornerShape(look.rowRadius.dp)) } ?: Modifier)
              .hoverable(hover).clickable(role = Role.Button) { onPick(choice); close() }.padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(Modifier.weight(1f)) {
              Text(j3.ui.chat.buildLabel(choice))
              Text(choice.mode.warning ?: choice.mode.description, color = if (choice.mode.warning != null) amber else colors.text.info, fontSize = 12.sp)
            }
            if (on) j3.ui.Tick(colors.text.normal)
          }
        }
      }
    }
  }
}
