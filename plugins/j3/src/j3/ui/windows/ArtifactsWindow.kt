package j3.ui.windows

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.ex.CustomComponentAction
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import j3.artifacts.ArtifactChip
import j3.artifacts.ArtifactKind
import j3.artifacts.ArtifactPlace
import j3.artifacts.ArtifactRow
import j3.artifacts.PlacePick
import j3.artifacts.artifactActions
import j3.artifacts.artifactChips
import j3.artifacts.artifactPiece
import j3.artifacts.artifactsEmpty
import j3.artifacts.namesThreads
import j3.artifacts.placeChoices
import j3.artifacts.placeShown
import j3.artifacts.shownArtifacts
import j3.ui.J3Palette
import j3.ui.addJ3ComposeTab
import j3.ui.panel.ThreadPanelController
import j3.ui.shadeColor
import j3.workspace.J3Workspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.ui.component.Text
import javax.swing.JComponent

private const val ARTIFACTS_EVERY_MS = 1_000L
private const val ARTIFACTS_AGAIN_MS = 20_000L

/** Where the user is, as the Artifacts window names it. */
internal fun artifactPlaceOf(place: j3.repos.Place?): ArtifactPlace = when (place) {
  is j3.repos.Place.Thread -> ArtifactPlace.Thread(place.threadId, place.project)
  is j3.repos.Place.Project -> ArtifactPlace.Project(place.project)
  is j3.repos.Place.All, null -> ArtifactPlace.All
}

/** What the window shows at this moment, for a dev run and for the header's choice. */
internal object ArtifactsShown {
  val place = MutableStateFlow<ArtifactPlace>(ArtifactPlace.All)
  val rows = MutableStateFlow<List<ArtifactRow>>(emptyList())
  val chips = MutableStateFlow<List<ArtifactChip>>(emptyList())

  /** How many times the rows were made: a dev run waits for the one after its change. */
  val made = MutableStateFlow(0L)
}

/**
 * The Artifacts window, on the left stripe after Files (board `Artifacts`): what the agents made, in one place. It
 * follows where the user is, as Files does: the thread in front, else the project, else all projects. Nothing is
 * copied: a row points at the file, the card or the notes where they are.
 */
internal class ArtifactsWindowFactory : ToolWindowFactory, DumbAware {
  override suspend fun isApplicableAsync(project: Project): Boolean = J3Workspace.isWorkspace(project)

  @OptIn(kotlinx.coroutines.FlowPreview::class)
  override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
    val follow = project.service<GitLogFollow>().also { it.start() }
    val sessions = j3.sessions.ThreadSessions.getInstance()
    val reader = ArtifactsReader(sessions.store) { sessions.isDeleting(it) }
    // What the user picked in the header's choice, and where they were then: it holds while they stay there.
    val pick = MutableStateFlow<PlacePick?>(null)
    fun here(): ArtifactPlace = artifactPlaceOf(follow.view.value?.place)
    toolWindow.setTitleActions(listOf(PlaceAction(
      choices = { placeChoices(here()) { id -> sessions.store.get(id)?.title } }, shown = { placeShown(here(), pick.value) },
      pick = { picked -> pick.value = PlacePick(here(), picked).takeIf { picked != here() } },
    )))
    keepHeaderIcons(toolWindow)
    // A window that is hidden reads nothing: no conversation, no notes, no look at a file.
    val showing = MutableStateFlow(toolWindow.isVisible)
    project.messageBus.connect(toolWindow.disposable).subscribe(com.intellij.openapi.wm.ex.ToolWindowManagerListener.TOPIC, object : com.intellij.openapi.wm.ex.ToolWindowManagerListener {
      override fun stateChanged(toolWindowManager: com.intellij.openapi.wm.ToolWindowManager) {
        showing.value = toolWindow.isVisible
      }
    })
    // The rows this window shows now: what a press is checked against, whatever another window shows.
    val local = MutableStateFlow<j3.artifacts.RowsMade?>(null)
    toolWindow.addJ3ComposeTab("") {
      val view by follow.view.collectAsState()
      val picked by pick.collectAsState()
      val visible by showing.collectAsState()
      val place = placeShown(artifactPlaceOf(view?.place), picked)
      // The conversation changes many times a second while an agent writes: looked at once a second at most.
      val revision by remember { sessions.store.revision.sample(ARTIFACTS_EVERY_MS) }.collectAsState(0L)
      // Made off the UI thread: it reads conversations and notes, and looks at files.
      // A file can go, and what was read is kept for a while, with nothing changing in the store: looked at again now and then.
      val tick by produceState(0L) {
        while (true) {
          kotlinx.coroutines.delay(ARTIFACTS_AGAIN_MS)
          value++
        }
      }
      // A pick holds while the user stays where it was made: once they are elsewhere it is over, also when they come back.
      val at = artifactPlaceOf(view?.place)
      androidx.compose.runtime.LaunchedEffect(at) { pick.value?.let { if (it.at != at) pick.value = null } }
      // Made off the UI thread: it reads conversations and notes, and looks at files. A look whose place, or whose
      // window, is no longer the one on show is given up between two threads.
      val made by produceState<j3.artifacts.RowsMade?>(null, place, revision, visible, tick) {
        if (!visible) return@produceState
        val job = coroutineContext[kotlinx.coroutines.Job]
        val read = withContext(Dispatchers.IO) { reader.rows(place) { job?.isActive != false } } ?: return@produceState
        value = j3.artifacts.RowsMade(place, read)
        local.value = value
        ArtifactsShown.place.value = place
        ArtifactsShown.rows.value = read
        ArtifactsShown.chips.value = artifactChips(read)
        ArtifactsShown.made.value++
      }
      // Rows that were made for another place are not shown under this one's name, and cannot be pressed.
      val rows = j3.artifacts.rowsAt(made, place)
      var kind by remember(place) { mutableStateOf<ArtifactKind?>(null) }
      val shownHere = { row: ArtifactRow -> toolWindow.isVisible && j3.artifacts.rowsAt(local.value, placeShown(here(), pick.value))?.any { it.id == row.id } == true }
      ArtifactsContent(place, rows, kind, { kind = it }, open = { row -> act(project, reader, row, "Open", shownHere) }) { row -> showRowMenu(project, reader, row, shownHere) }
    }
  }
}

/** Does what the entry [action] of a row's menu says ([artifactActions]). On the UI thread. */
internal fun act(project: Project, reader: ArtifactsReader, row: ArtifactRow, action: String, /** Whether the window still shows the row, asked when a list for it is ready to open. */ shown: (ArtifactRow) -> Boolean = { true }) {
  val controller = project.service<ThreadPanelController>()
  val path = row.path
  val application = com.intellij.openapi.application.ApplicationManager.getApplication()
  fun inThread() {
    // The message the turn began with: found off the UI thread, in the conversation as it is now.
    application.executeOnPooledThread {
      val key = reader.turnKey(row)
      application.invokeLater {
        if (project.isDisposed) return@invokeLater
        if (key != null) showInThread(project, row.threadId, key) else project.service<j3.ui.ThreadsController>().actions.open(row.threadId)
      }
    }
  }
  when (action) {
    "Open" -> when {
      path != null -> controller.openDocument(row.threadId, path, row.folder)
      row.kind == ArtifactKind.NOTES -> controller.openNotes(row.threadId)
      // A result and a check are cards of the conversation: they are opened where they stand.
      else -> inThread()
    }
    "Open Source" -> if (path != null) controller.openDocument(row.threadId, path, row.folder, source = true)
    "Show in Thread" -> inThread()
    j3.ui.chat.SEND_TO_THREAD, j3.ui.chat.ASK_ANOTHER_THREAD ->
      // The list opens for the row that was pressed, while the window still shows it.
      j3.ui.chat.showSendPopup(project, j3.ui.chat.SendFrom(row.threadId), artifactPiece(row), null, ask = action == j3.ui.chat.ASK_ANOTHER_THREAD) {
        shown(row)
      }
    "Copy Path" -> if (path != null) j3.ui.chat.copyToClipboard(path)
  }
}

/** The menu of a row (board `Artifacts`, 2), at the pointer. On the UI thread. */
internal fun rowMenuPopup(project: Project, reader: ArtifactsReader, row: ArtifactRow, shown: (ArtifactRow) -> Boolean = { true }): com.intellij.openapi.ui.popup.ListPopup? {
  val group = DefaultActionGroup()
  for (action in artifactActions(row)) {
    // As the board draws it: a line before the two that go to another thread.
    if (action == j3.ui.chat.SEND_TO_THREAD) group.addSeparator()
    group.add(object : DumbAwareAction(action) {
      init {
        if (action == "Open") shortcutSet = com.intellij.openapi.actionSystem.CustomShortcutSet(javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ENTER, 0))
      }
      override fun getActionUpdateThread() = ActionUpdateThread.EDT
      override fun actionPerformed(e: AnActionEvent) = act(project, reader, row, action, shown)
    })
  }
  val component = com.intellij.openapi.wm.WindowManager.getInstance().getFrame(project)?.rootPane ?: return null
  return j3.ui.selectPopup(null, group, com.intellij.ide.DataManager.getInstance().getDataContext(component))
}

private fun showRowMenu(project: Project, reader: ArtifactsReader, row: ArtifactRow, shown: (ArtifactRow) -> Boolean) {
  val popup = rowMenuPopup(project, reader, row, shown) ?: return
  java.awt.MouseInfo.getPointerInfo()?.location?.let { popup.show(com.intellij.ui.awt.RelativePoint(it)) } ?: popup.showCenteredInCurrentWindow(project)
}

/** Where the window looks, as a choice in its header (board `Artifacts`: `Fix paste ▾`): where the user is, and each wider place. */
internal class PlaceAction(
  private val choices: () -> List<Pair<ArtifactPlace, String>>, private val shown: () -> ArtifactPlace, private val pick: (ArtifactPlace) -> Unit,
) : DumbAwareAction(), CustomComponentAction {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  private fun label(): String = choices().firstOrNull { it.first == shown() }?.second?.let { headerWords(it) } ?: j3.artifacts.ALL_PROJECTS

  override fun update(e: AnActionEvent) {
    e.presentation.text = label()
    e.presentation.description = "Whose artifacts are listed"
  }

  override fun actionPerformed(e: AnActionEvent) {}

  override fun createCustomComponent(presentation: Presentation, place: String): JComponent = HeaderChoice { component ->
    val group = DefaultActionGroup()
    for ((choice, words) in choices()) group.add(object : DumbAwareToggleAction(words) {
      override fun getActionUpdateThread() = ActionUpdateThread.EDT
      override fun isSelected(e: AnActionEvent) = shown() == choice
      override fun setSelected(e: AnActionEvent, state: Boolean) {
        pick(choice)
        (component as? HeaderChoice)?.let {
          it.text = label()
          it.revalidate()
          it.repaint()
        }
      }
    })
    j3.ui.selectPopup(null, group, com.intellij.ide.DataManager.getInstance().getDataContext(component)).showUnderneathOf(component)
  }.apply {
    text = presentation.text
    toolTipText = presentation.description
  }

  override fun updateCustomComponent(component: JComponent, presentation: Presentation) {
    (component as? HeaderChoice)?.let { if (it.text != presentation.text) it.text = presentation.text }
  }
}

private val MONO = FontFamily.Monospace

/** The outline of a chip that is not chosen, and of the empty window's box (board `Artifacts`: #43454A). */
private val CHIP_LINE = j3.ui.Shade(0xC9CCD6, 0x43454A)

/** The window's content as the board draws it: the chips, the rows, or the dashed box of an empty window. [rows] is null until they were first made. */
@OptIn(ExperimentalLayoutApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun ArtifactsContent(place: ArtifactPlace, rows: List<ArtifactRow>?, kind: ArtifactKind?, onKind: (ArtifactKind?) -> Unit, open: (ArtifactRow) -> Unit, menu: (ArtifactRow) -> Unit) {
  val dim = shadeColor(J3Palette.dim)
  Column(Modifier.fillMaxSize().background(shadeColor(J3Palette.panel))) {
    if (rows == null) return@Column
    if (rows.isEmpty()) {
      val line = shadeColor(CHIP_LINE)
      Box(Modifier.padding(10.dp).fillMaxWidth().drawBehind {
        drawRoundRect(line, cornerRadius = CornerRadius(8.dp.toPx()), style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))))
      }.padding(18.dp), contentAlignment = Alignment.Center) {
        Text(artifactsEmpty(place), color = dim, textAlign = TextAlign.Center)
      }
      return@Column
    }
    val chips = artifactChips(rows)
    // A chip whose kind has no row any more is not there: the window then shows all.
    val chosen = kind?.takeIf { wanted -> chips.any { it.kind == wanted } }
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      for (chip in chips) {
        val on = chip.kind == chosen
        val shape = RoundedCornerShape(10.dp)
        val ground = if (on) Modifier.background(shadeColor(J3Palette.selection), shape).border(1.dp, shadeColor(J3Palette.selection), shape) else Modifier.border(1.dp, shadeColor(CHIP_LINE), shape)
        Text(
          "${chip.label} ${chip.count}", fontSize = 12.sp, lineHeight = 18.sp, maxLines = 1, softWrap = false,
          modifier = Modifier.clip(shape).then(ground).clickable(role = Role.RadioButton) { onKind(chip.kind) }
            .semantics { contentDescription = "${chip.label}, ${chip.count}" + if (on) ", shown" else "" }.padding(horizontal = 8.dp, vertical = 1.dp),
        )
      }
    }
    val named = namesThreads(place)
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 2.dp, bottom = 6.dp)) {
      for (row in shownArtifacts(rows, chosen)) {
        val words = if (row.dim) dim else shadeColor(J3Palette.text)
        Row(
          Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
            // The right button opens the row's menu; a click, and Enter on the row, opens what the row points at.
            .pointerInput(row.id) {
              awaitPointerEventScope {
                while (true) {
                  val event = awaitPointerEvent()
                  if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) menu(row)
                }
              }
            }
            .clickable(onClickLabel = if (row.dim) "Show in Thread" else "Open") { open(row) }
            .padding(horizontal = 10.dp, vertical = 5.dp),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Text(row.mark, color = dim, fontSize = 11.sp, lineHeight = 18.sp, maxLines = 1, softWrap = false, modifier = Modifier.width(46.dp).alignByBaseline())
          Column(Modifier.weight(1f).alignByBaseline()) {
            // As the board: a title that does not fit beside the turn goes on to a second line; never more.
            Text(row.title, color = words, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val under = listOfNotNull(row.threadTitle.takeIf { named && it.isNotEmpty() }, row.detail.takeIf { it.isNotEmpty() })
            if (under.isNotEmpty()) Text(under.joinToString(" · "), color = dim, fontSize = 12.sp, lineHeight = 18.sp, fontFamily = MONO, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
          if (row.tail.isNotEmpty()) Text(row.tail, color = dim, fontSize = 12.sp, lineHeight = 18.sp, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
        }
      }
    }
  }
}
