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
import androidx.compose.foundation.layout.height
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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

  /** A thread whose artifacts were asked for (`All artifacts…`): the window shows that thread's. */
  val askedThread = MutableStateFlow<ArtifactPlace.Thread?>(null)
}

/** `All artifacts…` of Details: the Artifacts window, shown, filtered to the thread [threadId] of the project [project]. On the UI thread. */
internal fun showArtifactsOf(project: Project, threadId: String, projectPath: String?) {
  ArtifactsShown.askedThread.value = ArtifactPlace.Thread(threadId, projectPath)
  com.intellij.openapi.wm.ToolWindowManager.getInstance(project).getToolWindow(J3Window.ARTIFACTS.id)?.activate(null)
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
    val reader = ArtifactsReader(sessions.store, deleting = { sessions.isDeleting(it) })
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
      // `All artifacts…` of Details picks that thread, where the user is now.
      val asked by ArtifactsShown.askedThread.collectAsState()
      androidx.compose.runtime.LaunchedEffect(asked) {
        val thread = asked ?: return@LaunchedEffect
        pick.value = PlacePick(here(), thread).takeIf { thread != here() }
        ArtifactsShown.askedThread.value = null
      }
      // A pick holds while the user stays where it was made: once they are elsewhere it is over, also when they come back.
      val at = artifactPlaceOf(view?.place)
      androidx.compose.runtime.LaunchedEffect(at) { pick.value?.let { if (it.at != at) pick.value = null } }
      // The lines of threads whose page links were more than the window takes.
      var more by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
      // Made off the UI thread: it reads conversations and notes, and looks at files. A look whose place, or whose
      // window, is no longer the one on show is given up between two threads.
      // The hosts of pages: a host removed takes its pages out at once.
      val pageHosts by remember { j3.settings.J3SettingsService.getInstance().values.map { it.artifactHosts }.distinctUntilChanged() }.collectAsState(emptyList())
      val made by produceState<j3.artifacts.RowsMade?>(null, place, revision, visible, tick, pageHosts) {
        if (!visible) return@produceState
        val job = coroutineContext[kotlinx.coroutines.Job]
        val looked = withContext(Dispatchers.IO) { reader.read(place) { job?.isActive != false } } ?: return@produceState
        val read = looked.rows
        more = looked.more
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
      val values by j3.settings.J3SettingsService.getInstance().values.collectAsState()
      var query by remember(place) { mutableStateOf("") }
      ArtifactsContent(
        place, rows, kind, { kind = it }, open = { row -> act(project, reader, row, "Open", shownHere) }, menu = { row -> showRowMenu(project, reader, row, shownHere) },
        pinned = values.artifactPins, query = query, onQuery = { query = it }, more = more.takeIf { rows != null }.orEmpty(),
        openThread = { id -> project.service<j3.ui.ThreadsController>().actions.open(id) },
      )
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
      // A page opens in the browser on this press only, and only an https address of an allowed host: the row was made of no other.
      row.kind == ArtifactKind.PAGE -> row.link?.takeIf { it.startsWith("https://") && j3.ui.chat.opensInBrowser(it) }?.let { com.intellij.ide.BrowserUtil.browse(it) }
      path != null -> controller.openDocument(row.threadId, path, row.folder)
      row.kind == ArtifactKind.NOTES -> controller.openNotes(row.threadId)
      // A result and a check are cards of the conversation: they are opened where they stand.
      else -> inThread()
    }
    "Open Source" -> if (path != null) controller.openDocument(row.threadId, path, row.folder, source = true)
    "Show in Thread", "Open the thread" -> inThread()
    "Pin", "Unpin" -> j3.settings.J3SettingsService.getInstance().change { it.copy(artifactPins = j3.artifacts.pinsAfter(it.artifactPins, row.id, pin = action == "Pin")) }
    "Copy link" -> row.link?.let { j3.ui.chat.copyToClipboard(it) }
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
  val pinned = row.id in j3.settings.J3SettingsService.getInstance().values.value.artifactPins
  for (action in artifactActions(row, pinned)) {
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
  return j3.ui.selectPopup(null, group, com.intellij.ide.DataManager.getInstance().getDataContext(component), icons = true)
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

/** The line icons of the rows (board `ArtifactsMore`), 16 px, stroked as j3's icons are. */
private val PAGE_ICON = listOf("M3.5 2.5h9A1.5 1.5 0 0 1 14 4v8a1.5 1.5 0 0 1-1.5 1.5h-9A1.5 1.5 0 0 1 2 12V4a1.5 1.5 0 0 1 1.5-1.5Z", "M2 5.5h12")
private val DOCUMENT_ICON = listOf("M4 2h5.5L12 4.5V14H4z", "M6 7.5h4M6 10h4")
private val PICTURE_ICON = listOf("M3.5 3h9A1.5 1.5 0 0 1 14 4.5v7a1.5 1.5 0 0 1-1.5 1.5h-9A1.5 1.5 0 0 1 2 11.5v-7A1.5 1.5 0 0 1 3.5 3Z", "M4.8 6.5a1.2 1.2 0 1 0 2.4 0a1.2 1.2 0 1 0-2.4 0Z", "M3 12l3.5-3.5 2.5 2.5 2-2 2.5 2.5")
private val PIN_ICON = listOf("M6 2h4l-.5 4 2 2H4.5l2-2z", "M8 8v6")
// Not drawn on the board: in the same hand.
private val PLAN_ICON = listOf("M3 3.5h1.5M6 3.5h7M3 8h1.5M6 8h7M3 12.5h1.5M6 12.5h7")
private val RESULT_ICON = listOf("M13.5 8a5.5 5.5 0 1 1-11 0a5.5 5.5 0 1 1 11 0Z", "M5.5 8.2l1.8 1.8 3.3-3.6")
private val NOTES_ICON = listOf("M3 2.5h7.5L13 5v8.5H3z", "M5.5 7h5M5.5 9.5h5M5.5 12h3")

internal fun artifactIcon(kind: ArtifactKind): List<String> = when (kind) {
  ArtifactKind.PAGE -> PAGE_ICON
  ArtifactKind.DOCUMENT -> DOCUMENT_ICON
  ArtifactKind.PICTURE -> PICTURE_ICON
  ArtifactKind.PLAN -> PLAN_ICON
  ArtifactKind.RESULT -> RESULT_ICON
  ArtifactKind.NOTES -> NOTES_ICON
}

/**
 * The window's content as board `ArtifactsMore` draws it: the tabs, the filter, the pinned rows with their pin and
 * a rule under them, the rest newest first, the line of each thread whose links were more than it takes, or the
 * dashed box of an empty window. [rows] is null until they were first made.
 */
@OptIn(ExperimentalLayoutApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun ArtifactsContent(
  place: ArtifactPlace, rows: List<ArtifactRow>?, kind: ArtifactKind?, onKind: (ArtifactKind?) -> Unit, open: (ArtifactRow) -> Unit, menu: (ArtifactRow) -> Unit,
  pinned: List<String> = emptyList(), query: String = "", onQuery: (String) -> Unit = {}, more: List<Pair<String, String>> = emptyList(), openThread: (String) -> Unit = {},
) {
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
    val chosen = kind?.takeIf { wanted -> chips.any { it.kind == wanted } }
    // As the board `Filters` draws a switch: underlined tabs, 6 by 10 around the row, a line under it.
    val line = shadeColor(J3Palette.line)
    j3.ui.TabsRow(
      j3.artifacts.artifactTabs(chips), chips.indexOfFirst { it.kind == chosen }, { at -> chips.getOrNull(at)?.let { onKind(it.kind) } },
      Modifier.fillMaxWidth().drawBehind { drawRect(line, topLeft = androidx.compose.ui.geometry.Offset(0f, size.height - 1.dp.toPx()), size = androidx.compose.ui.geometry.Size(size.width, 1.dp.toPx())) }
        .padding(horizontal = 10.dp, vertical = 6.dp),
      name = "artifacts",
    )
    val named = namesThreads(place)
    val shown = j3.artifacts.artifactRows(rows, chosen, query, pinned)
    val pins = pinned.toHashSet()
    val lastPinned = shown.indexOfLast { it.id in pins }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(4.dp)) {
      val field = androidx.compose.foundation.text.input.rememberTextFieldState(query)
      androidx.compose.runtime.LaunchedEffect(field) { androidx.compose.runtime.snapshotFlow { field.text.toString() }.collect { onQuery(it) } }
      org.jetbrains.jewel.ui.component.TextField(state = field, placeholder = { Text("Filter artifacts", color = dim) }, modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp))
      shown.forEachIndexed { at, row ->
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
            .clickable(onClickLabel = if (row.dim) "Open the thread" else "Open") { open(row) }
            .padding(horizontal = 10.dp, vertical = 6.dp),
          horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
          j3.ui.chat.LineIcon(artifactIcon(row.kind), dim)
          Column(Modifier.weight(1f)) {
            Text(row.title, color = words, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            // Under it: its host or what else it says, its thread where the window shows more than one, its turn.
            val under = listOfNotNull(row.detail.takeIf { it.isNotEmpty() }, row.fact.takeIf { it.isNotEmpty() }, row.threadTitle.takeIf { named && it.isNotEmpty() }, row.tail.takeIf { it.isNotEmpty() })
            if (under.isNotEmpty()) Text(under.joinToString(" · "), color = dim, fontSize = 12.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
          if (row.id in pins) j3.ui.chat.LineIcon(PIN_ICON, dim)
        }
        // A rule under the pinned rows.
        if (at == lastPinned && at < shown.lastIndex) Box(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp).height(1.dp).background(line))
      }
      for ((threadId, words) in more) Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("$words ·", color = dim, fontSize = 12.sp)
        Text("Open the thread", color = shadeColor(J3Palette.link), fontSize = 12.sp, modifier = Modifier.clickable { openThread(threadId) })
      }
    }
  }
}
