package j3.ui.windows

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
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
import j3.ui.addJ3ComposeTab
import j3.ui.chat.LineIcon
import j3.ui.dragFile
import j3.ui.kit.EmptyState
import j3.ui.kit.GalleryIcons
import j3.ui.kit.IslandTab
import j3.ui.kit.Kit
import j3.ui.kit.KitField
import j3.ui.kit.KitList
import j3.ui.kit.KitListState
import j3.ui.kit.KitRadius
import j3.ui.kit.KitRow
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import j3.ui.kit.KitTooltip
import j3.ui.kit.OverflowIslandTabs
import j3.ui.kit.RowShown
import j3.ui.kit.SectionLabel
import j3.ui.kit.kitFocusRing
import j3.ui.kit.kitListRowBehaviour
import j3.ui.kit.rememberRowShown
import j3.ui.panel.ThreadPanelController
import j3.ui.panel.ThreadPanelState
import j3.ui.quietRowSaid
import j3.workspace.J3Workspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.withContext
import javax.swing.JComponent

private const val ARTIFACTS_EVERY_MS = 1_000L
private const val ARTIFACTS_AGAIN_MS = 20_000L

private fun ThreadPanelState.artifactThread() = ArtifactPlace.Thread(threadId, projectPath.takeUnless { scratch })

/** A file tab keeps its thread. A different thread or project takes precedence. */
internal fun artifactPlaceOf(place: j3.repos.Place?, retained: ArtifactPlace.Thread? = null): ArtifactPlace = when (place) {
  is j3.repos.Place.Thread -> ArtifactPlace.Thread(place.threadId, place.project)
  is j3.repos.Place.Project -> retained?.takeIf {
    (it.project?.let { path -> j3.repos.projectKeyOf(path, false) } ?: j3.repos.NO_PROJECT_FILTER) == place.project
  } ?: ArtifactPlace.Project(place.project)
  is j3.repos.Place.All, null -> retained ?: ArtifactPlace.All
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
    val panel = project.service<ThreadPanelController>().state
    val sessions = j3.sessions.ThreadSessions.getInstance()
    val reader = ArtifactsReader(sessions.store, deleting = { sessions.isDeleting(it) })
    // What the user picked in the header's choice, and where they were then: it holds while they stay there.
    val pick = MutableStateFlow<PlacePick?>(null)
    fun here(): ArtifactPlace = artifactPlaceOf(follow.view.value?.place, panel.value?.artifactThread())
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
      val retained by remember { panel.map { it?.artifactThread() }.distinctUntilChanged() }.collectAsState(panel.value?.artifactThread())
      val picked by pick.collectAsState()
      val visible by showing.collectAsState()
      val at = artifactPlaceOf(view?.place, retained)
      val place = placeShown(at, picked)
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
internal fun artifactIcon(kind: ArtifactKind): List<String> = when (kind) {
  ArtifactKind.PAGE -> PAGE_ICON
  ArtifactKind.DOCUMENT -> DOCUMENT_ICON
  ArtifactKind.PICTURE -> PICTURE_ICON
  ArtifactKind.PLAN -> PLAN_ICON
  ArtifactKind.RESULT -> RESULT_ICON
  ArtifactKind.NOTES -> NOTES_ICON
}

/** Keep the filter and tabs in place as the results scroll. A null list means the reader is still working. */
@Composable
internal fun ArtifactsContent(
  place: ArtifactPlace, rows: List<ArtifactRow>?, kind: ArtifactKind?, onKind: (ArtifactKind?) -> Unit,
  open: (ArtifactRow) -> Unit, menu: (ArtifactRow) -> Unit, pinned: List<String> = emptyList(),
  query: String = "", onQuery: (String) -> Unit = {}, more: List<Pair<String, String>> = emptyList(),
  openThread: (String) -> Unit = {}, openAtFirst: Set<String> = emptySet(),
) {
  var opened by remember(place) { mutableStateOf(openAtFirst) }
  Column(Modifier.fillMaxSize().background(Kit.colors.surfaceIsland)) {
    if (rows == null) return@Column
    val chips = remember(rows) { artifactChips(rows) }
    val selected = chips.indexOfFirst { it.kind == kind }.coerceAtLeast(0)
    val chosen = chips[selected].kind
    OverflowIslandTabs(chips.map { IslandTab(it.label, it.count) }, selected, { onKind(chips[it].kind) }, name = "artifacts")
    if (rows.isEmpty()) {
      val words = artifactsEmpty(place)
      Box(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(S.s4), contentAlignment = Alignment.TopCenter) {
        EmptyState(GalleryIcons.layers, words.substringBefore(". ") + ".", words.substringAfter(". "))
      }
      return@Column
    }
    KitField(query, onQuery, Modifier.fillMaxWidth().padding(S.s2), placeholder = "Filter artifacts", icon = GalleryIcons.search)
    val lines = remember(rows, chosen, query, pinned, opened, place) {
      val shown = j3.artifacts.artifactRows(rows, chosen, query, pinned)
      artifactLines(shown, pinned.toHashSet(), named = namesThreads(place), fold = chosen == null && query.isBlank(), open = opened)
    }
    if (lines.isEmpty()) {
      Box(Modifier.fillMaxWidth().padding(S.s4), contentAlignment = Alignment.Center) {
        BasicText(j3.palette.NO_MATCHES, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                  style = Kit.type.body.copy(color = Kit.colors.inkMuted))
      }
    }
    if (lines.isEmpty() && more.isEmpty()) return@Column
    val list = remember(place, chosen, query) { KitListState() }
    ArtifactList(lines, list, more, open, menu, openThread) { fold ->
      opened = if (fold.open) opened - fold.id else opened + fold.id
    }
  }
}

private fun ArtifactLine.Item.fact(): String = if (pinned) row.turnFact() else row.fact

/** Turn headings do not take the keyboard focus. Each heading follows the first row it describes. */
@Composable
private fun ArtifactList(
  lines: List<ArtifactLine>, state: KitListState, more: List<Pair<String, String>>,
  open: (ArtifactRow) -> Unit, menu: (ArtifactRow) -> Unit, openThread: (String) -> Unit, toggle: (ArtifactLine.Fold) -> Unit,
) {
  val lastPinned = lines.indexOfLast { it is ArtifactLine.Item && it.pinned }
  fun extra(index: Int) = more[index - lines.size]
  fun activate(index: Int) {
    when (val item = lines.getOrNull(index)) {
      is ArtifactLine.Item -> if (!item.row.dim) open(item.row)
      is ArtifactLine.Fold -> toggle(item)
      is ArtifactLine.Head -> Unit
      null -> openThread(extra(index).first)
    }
  }
  KitList(
    count = lines.size + more.size, state = state, modifier = Modifier.fillMaxWidth().padding(horizontal = S.s1),
    enabled = { lines.getOrNull(it) !is ArtifactLine.Head },
    key = { index ->
      when (val item = lines.getOrNull(index)) {
        is ArtifactLine.Head -> "head:" + (lines[index + 1] as ArtifactLine.Item).row.id
        is ArtifactLine.Item -> "row:" + item.row.id
        is ArtifactLine.Fold -> "fold:" + item.id
        null -> "more:" + extra(index).first
      }
    },
    label = { index ->
      when (val item = lines.getOrNull(index)) {
        is ArtifactLine.Item -> quietRowSaid(item.row.title, item.row.detail, item.fact())
        is ArtifactLine.Head -> item.words
        is ArtifactLine.Fold -> quietRowSaid(item.words, "", "", expanded = item.open)
        null -> extra(index).second + " · Open the thread"
      }
    },
    onOpen = { activate(it) }, onMenu = { (lines.getOrNull(it) as? ArtifactLine.Item)?.let { item -> menu(item.row) } },
  ) { index, shown ->
    when (val item = lines.getOrNull(index)) {
      is ArtifactLine.Head -> SectionLabel(item.words, Modifier.padding(horizontal = S.s2))
      is ArtifactLine.Fold -> SectionLabel(item.words, expanded = item.open, onToggle = { toggle(item) }, inList = shown)
      is ArtifactLine.Item -> Column {
        ArtifactItem(item, shown, open, menu)
        if (index == lastPinned && index < lines.lastIndex) {
          Box(Modifier.fillMaxWidth().padding(horizontal = S.s2, vertical = S.s1).height(KitSpace.stroke).background(Kit.colors.border))
        }
      }
      null -> MoreLinks(extra(index).second, shown) { openThread(extra(index).first) }
    }
  }
}

@Composable
private fun ArtifactItem(item: ArtifactLine.Item, shown: RowShown, open: (ArtifactRow) -> Unit, menu: (ArtifactRow) -> Unit) {
  val row = item.row
  val content: @Composable () -> Unit = {
    KitRow(
      AnnotatedString(row.title), lead = { LineIcon(artifactIcon(row.kind), Kit.colors.inkMuted) },
      tail = AnnotatedString(row.detail), fact = item.fact(), strong = !row.quiet(), inList = shown, keepName = true,
      trailing = if (item.pinned) ({ LineIcon(PIN_ICON, Kit.colors.inkMuted) }) else null,
      onMenu = { menu(row) }, onClick = if (row.dim) null else ({ open(row) }),
    )
  }
  if (row.path == null) content()
  else KitTooltip(row.path) {
    // The file as the disk has it: a document that is gone, or that a link leads out of the folder, cannot be dragged.
    val file by androidx.compose.runtime.key(row.folder, row.path, row.dim) {
      androidx.compose.runtime.produceState<String?>(null) {
        val folder = row.folder?.takeIf { !row.dim } ?: return@produceState
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { j3.ui.right.locateFile(java.nio.file.Path.of(folder), row.path)?.file?.toString() }.getOrNull() }
      }
    }
    androidx.compose.foundation.layout.Box(file?.let { Modifier.dragFile(it) } ?: Modifier) { content() }
  }
}

@Composable
private fun MoreLinks(words: String, shown: RowShown, onClick: () -> Unit) {
  val text = buildAnnotatedString {
    append("$words · ")
    withStyle(androidx.compose.ui.text.SpanStyle(color = Kit.colors.link)) { append("Open the thread") }
  }
  BasicText(
    text, Modifier.fillMaxWidth().kitFocusRing(shown.ring, RoundedCornerShape(KitRadius.dp.control))
      .kitListRowBehaviour(rememberRowShown(), text.text, null, onClick).padding(horizontal = S.s2, vertical = S.s1_5),
    style = Kit.type.secondary.copy(color = Kit.colors.inkMuted),
  )
}
