package j3.ui.windows

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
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
import j3.artifacts.ArtifactLine
import j3.artifacts.ArtifactPlace
import j3.artifacts.ArtifactRow
import j3.artifacts.PlacePick
import j3.artifacts.artifactActions
import j3.artifacts.artifactChips
import j3.artifacts.artifactLines
import j3.artifacts.artifactPiece
import j3.artifacts.artifactsEmpty
import j3.artifacts.namesThreads
import j3.artifacts.placeChoices
import j3.artifacts.placeShown
import j3.artifacts.quiet
import j3.artifacts.turnFact
import j3.artifacts.shownArtifacts
import j3.ui.J3Palette
import j3.ui.QuietRow
import j3.ui.QuietRowLook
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
import org.jetbrains.jewel.foundation.theme.JewelTheme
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

/** The outline of the empty window's box (board `Artifacts`: #43454A). */
private val CHIP_LINE = j3.ui.Shade(0xC9CCD6, 0x43454A)

/** The line icons of the rows, 16 px, stroked as j3's icons are: those of board `Panels` where it draws them, else board `ArtifactsMore`. */
private val PAGE_ICON = listOf("M3.5 2.5h9A1.5 1.5 0 0 1 14 4v8a1.5 1.5 0 0 1-1.5 1.5h-9A1.5 1.5 0 0 1 2 12V4a1.5 1.5 0 0 1 1.5-1.5Z", "M2 5.5h12")
private val DOCUMENT_ICON = listOf(
  "M9.33 2H4.67a1.33 1.33 0 0 0-1.33 1.33v9.33a1.33 1.33 0 0 0 1.33 1.33h6.67a1.33 1.33 0 0 0 1.33-1.33V5.33z", "M9.33 2v3.33h3.33M6 8.67h4M6 11.33h2.67",
)
private val PICTURE_ICON = listOf(
  "M3.33 3h9.33a1.33 1.33 0 0 1 1.33 1.33v7.33a1.33 1.33 0 0 1-1.33 1.33H3.33A1.33 1.33 0 0 1 2 11.67V4.33A1.33 1.33 0 0 1 3.33 3Z",
  "M4.93 6.67a1.07 1.07 0 1 0 2.14 0a1.07 1.07 0 1 0-2.14 0Z", "M3 12l3.33-3.33 2.33 2.33 2-2 2.67 2.67",
)
private val PIN_ICON = listOf("M6 2h4l-.5 4 2 2H4.5l2-2z", "M8 8v6")
// Not drawn on the board: in the same hand.
private val PLAN_ICON = listOf("M3 3.5h1.5M6 3.5h7M3 8h1.5M6 8h7M3 12.5h1.5M6 12.5h7")
private val RESULT_ICON = listOf("M13.67 8a5.67 5.67 0 1 1-11.33 0a5.67 5.67 0 1 1 11.33 0Z", "M5.53 8.2l1.73 1.73 3.2-3.53")
private val NOTES_ICON = listOf("M3.33 2.67h6.67l2.67 2.67v8H3.33z", "M6 7.33h4M6 9.67h4M6 12h2")
private val SEARCH_ICON = listOf("M11.33 7.33a4 4 0 1 1-8 0a4 4 0 1 1 8 0Z", "M13.33 13.33l-3-3")
private val CHEVRON_RIGHT = listOf("M6 4l4 4-4 4")
private val CHEVRON_DOWN = listOf("M4 6l4 4 4-4")

internal fun artifactIcon(kind: ArtifactKind): List<String> = when (kind) {
  ArtifactKind.PAGE -> PAGE_ICON
  ArtifactKind.DOCUMENT -> DOCUMENT_ICON
  ArtifactKind.PICTURE -> PICTURE_ICON
  ArtifactKind.PLAN -> PLAN_ICON
  ArtifactKind.RESULT -> RESULT_ICON
  ArtifactKind.NOTES -> NOTES_ICON
}

/**
 * The window's content as board `Panels`, section 1, draws it: the tabs on one line, the filter, then the lines of
 * [artifactLines]. The pinned rows stand first with their pin and a rule under them. The other rows stand under the
 * heads of their turns, and a run of clean checks is one line that opens in place. Under them is the line of each
 * thread whose links were more than the window takes. An empty window has the tab `All 0` over a dashed box. [rows] is null until they
 * were first made. [openAtFirst] holds the runs that are open when the place is first shown.
 */
@Composable
internal fun ArtifactsContent(
  place: ArtifactPlace, rows: List<ArtifactRow>?, kind: ArtifactKind?, onKind: (ArtifactKind?) -> Unit, open: (ArtifactRow) -> Unit, menu: (ArtifactRow) -> Unit,
  pinned: List<String> = emptyList(), query: String = "", onQuery: (String) -> Unit = {}, more: List<Pair<String, String>> = emptyList(), openThread: (String) -> Unit = {},
  openAtFirst: Set<String> = emptySet(),
) {
  val dim = shadeColor(J3Palette.dim)
  val quiet = shadeColor(J3Palette.quiet)
  // The runs of clean checks the user opened, for this place.
  var opened by remember(place) { mutableStateOf(openAtFirst) }
  Column(Modifier.fillMaxSize().background(shadeColor(J3Palette.panel))) {
    if (rows == null) return@Column
    val chips = artifactChips(rows)
    val chosen = kind?.takeIf { wanted -> chips.any { it.kind == wanted } }
    // Underlined tabs on one line, a line under them; those with no room are under `•••`.
    val line = shadeColor(J3Palette.line)
    j3.ui.TabsRow(
      j3.artifacts.artifactTabs(chips), chips.indexOfFirst { it.kind == chosen }, { at -> chips.getOrNull(at)?.let { onKind(it.kind) } },
      Modifier.fillMaxWidth().drawBehind { drawRect(line, topLeft = androidx.compose.ui.geometry.Offset(0f, size.height - 1.dp.toPx()), size = androidx.compose.ui.geometry.Size(size.width, 1.dp.toPx())) }
        .padding(horizontal = 10.dp, vertical = 6.dp),
      name = "artifacts", oneLine = true,
    )
    // `All` always has a tab: an empty window draws `All 0` over its dashed box.
    if (rows.isEmpty()) {
      val box = shadeColor(CHIP_LINE)
      Box(Modifier.padding(10.dp).fillMaxWidth().drawBehind {
        drawRoundRect(box, cornerRadius = CornerRadius(8.dp.toPx()), style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))))
      }.padding(18.dp), contentAlignment = Alignment.Center) {
        Text(artifactsEmpty(place), color = dim, textAlign = TextAlign.Center)
      }
      return@Column
    }
    // The filter stays over the list when the list scrolls.
    FilterField(query, onQuery)
    val shown = j3.artifacts.artifactRows(rows, chosen, query, pinned)
    val pins = pinned.toHashSet()
    val lines = artifactLines(shown, pins, named = namesThreads(place), fold = chosen == null && query.isBlank(), open = opened)
    val lastPinned = lines.indexOfLast { it is ArtifactLine.Item && it.pinned }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 4.dp, end = 4.dp, bottom = 6.dp)) {
      lines.forEachIndexed { at, item ->
        when (item) {
          is ArtifactLine.Head -> Text(
            item.words, color = quiet, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.04.em, maxLines = 1, softWrap = false,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 10.dp, bottom = 3.dp),
          )
          is ArtifactLine.Fold -> FoldLine(item) { opened = if (item.open) opened - item.id else opened + item.id }
          is ArtifactLine.Item -> {
            val row = item.row
            QuietRow(
              artifactIcon(row.kind), row.title, tail = row.detail, fact = if (item.pinned) row.turnFact() else row.fact,
              strong = !row.quiet(), tip = row.path,
              trailing = if (item.pinned) ({ j3.ui.chat.LineIcon(PIN_ICON, quiet) }) else null,
              onMenu = { menu(row) }, onClick = { open(row) },
            )
          }
        }
        // A rule under the pinned rows.
        if (at == lastPinned && at < lines.lastIndex) Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp).height(1.dp).background(line))
      }
      for ((threadId, words) in more) Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("$words ·", color = dim, fontSize = 12.sp)
        Text("Open the thread", color = shadeColor(J3Palette.link), fontSize = 12.sp, modifier = Modifier.clickable { openThread(threadId) })
      }
    }
  }
}

/** The filter over the list: 28 high on the hover ground, a search icon, no outline; a ring only while it has the keyboard. */
@Composable
private fun FilterField(query: String, onQuery: (String) -> Unit) {
  val field = androidx.compose.foundation.text.input.rememberTextFieldState(query)
  androidx.compose.runtime.LaunchedEffect(field) { androidx.compose.runtime.snapshotFlow { field.text.toString() }.collect { onQuery(it) } }
  val source = remember { MutableInteractionSource() }
  val focused by source.collectIsFocusedAsState()
  val quiet = shadeColor(J3Palette.quiet)
  val text = shadeColor(J3Palette.text)
  val shape = RoundedCornerShape(QuietRowLook.CORNER.dp)
  val ring = if (focused) Modifier.border(1.dp, shadeColor(J3Palette.focus), shape) else Modifier
  androidx.compose.foundation.text.BasicTextField(
    state = field, interactionSource = source, lineLimits = androidx.compose.foundation.text.input.TextFieldLineLimits.SingleLine,
    textStyle = JewelTheme.defaultTextStyle.copy(color = text, fontSize = QuietRowLook.NAME.sp), cursorBrush = SolidColor(text),
    modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp).fillMaxWidth().height(QuietRowLook.HEIGHT.dp).clip(shape)
      .background(shadeColor(J3Palette.hover), shape).then(ring).semantics { contentDescription = "Filter artifacts" },
    decorator = { inner ->
      Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        j3.ui.chat.LineIcon(SEARCH_ICON, quiet, size = 14f)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
          if (field.text.isEmpty()) Text("Filter artifacts", color = quiet, fontSize = QuietRowLook.NAME.sp, maxLines = 1, softWrap = false)
          inner()
        }
      }
    },
  )
}

/** The line of a run of clean checks: a chevron of 11 and its words, quiet; a press opens it in place, a second closes it. */
@Composable
private fun FoldLine(fold: ArtifactLine.Fold, onToggle: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  val focused by source.collectIsFocusedAsState()
  val over = j3.ui.LocalShown.current?.hovered ?: hovered
  val quiet = shadeColor(J3Palette.quiet)
  val shape = RoundedCornerShape(QuietRowLook.CORNER.dp)
  Row(
    Modifier.padding(top = 6.dp).fillMaxWidth().height(QuietRowLook.HEIGHT.dp).clip(shape)
      .background(if (over || focused) shadeColor(J3Palette.hover) else Color.Transparent, shape)
      .then(if (focused) Modifier.border(1.dp, shadeColor(J3Palette.focus), shape) else Modifier)
      .hoverable(source).clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onToggle)
      .semantics { contentDescription = "${fold.words}, ${if (fold.open) "open" else "folded"}" }
      .padding(horizontal = QuietRowLook.PAD.dp),
    horizontalArrangement = Arrangement.spacedBy(QuietRowLook.GAP.dp), verticalAlignment = Alignment.CenterVertically,
  ) {
    Box(Modifier.width(QuietRowLook.ICON.dp), contentAlignment = Alignment.Center) { j3.ui.chat.LineIcon(if (fold.open) CHEVRON_DOWN else CHEVRON_RIGHT, quiet, size = 11f) }
    Text(fold.words, color = quiet, fontSize = QuietRowLook.SMALL.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
  }
}
