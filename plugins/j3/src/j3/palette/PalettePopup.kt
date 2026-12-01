package j3.palette

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.WindowManager
import com.intellij.util.ui.JBUI
import j3.sessions.ThreadSessions
import j3.ui.ThreadsController
import j3.ui.chat.FindRequests
import j3.workspace.J3Workspace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.asContextElement
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
import java.awt.Component
import java.awt.Dimension
import java.awt.KeyboardFocusManager
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JComponent

/**
 * What the palette searches: the threads, the text of their messages, and j3's actions. The message index is built
 * off the UI thread the first time the palette opens, and then follows the store.
 */
@Service(Service.Level.PROJECT)
internal class PaletteService(private val scope: CoroutineScope) {
  private val sessions = ThreadSessions.getInstance()
  private val index = MessageIndex(MAX_THREADS)

  /** Goes up when the messages that can be found changed. */
  val revision get() = index.revision

  /** Threads that changed since the index last looked at them. */
  private val dirty: MutableSet<String> = ConcurrentHashMap.newKeySet()
  private val started = AtomicBoolean(false)

  /** A project's name by its folder. Working it out asks the file system. */
  private val projectNames = ConcurrentHashMap<String, String>()

  private val feeder = MessageIndexFeeder(index, { sessions.store.list() }, { sessions.store.get(it) }, { j3.threads.visibleItems(sessions.store.peekTranscript(it)) }, MAX_THREADS)

  /** Starts building the message index, once. */
  fun ensureIndex() {
    if (!started.compareAndSet(false, true)) return
    // Listening starts first, so a change made while the index is built is not missed.
    scope.launch(Dispatchers.IO) { sessions.store.changes.collect { dirty += it } }
    scope.launch(Dispatchers.IO) {
      attempt { feeder.build() }
      // An agent that writes changes its thread many times a second. The index looks once a second.
      while (true) {
        delay(FOLLOW_MS)
        val ids = ArrayList(dirty)
        dirty.removeAll(ids.toSet())
        attempt { feeder.changed(ids) }
      }
    }
  }

  /** Whatever goes wrong with one look at the threads, the index goes on following them. */
  private fun attempt(work: () -> Unit) {
    try {
      work()
    }
    catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    }
    catch (e: Exception) {
      com.intellij.openapi.diagnostic.Logger.getInstance(PaletteService::class.java).warn("j3 palette: the message index could not be brought up to date", e)
    }
  }

  /**
   * The threads among [only] with a message that holds [query], at most [limit], for the thread list's search. Never
   * on the UI thread. [goOn] is asked before each message; false gives the search up.
   */
  fun searchMessages(query: String, limit: Int, only: Set<String>, goOn: () -> Boolean): List<PaletteItem.MessageItem> = index.searchThreads(query, limit, only, goOn)

  /** The names of the files of [folder], listed off the UI thread, once for an opening of the palette ([j3.ui.chat.listFiles]: git's list, which starts nothing a repository configures, or a walk that follows no link). */
  fun listing(folder: String, scope: CoroutineScope): kotlinx.coroutines.Deferred<List<String>> =
    scope.async(Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.LAZY) {
      try { j3.ui.chat.listFiles(java.nio.file.Path.of(folder)) } catch (_: java.nio.file.InvalidPathException) { emptyList() }
    }

  /**
   * What [ask] finds for a user who is at [where]. Never on the UI thread: it reads the threads, asks the file
   * system about folders, and goes through the index. Given up as soon as the palette asks something else.
   */
  suspend fun search(ask: PaletteAsk, where: PaletteWhere, commands: List<PaletteItem.CommandItem>, files: kotlinx.coroutines.Deferred<List<String>>? = null): PaletteResults = withContext(Dispatchers.IO) {
    val job = currentCoroutineContext()[Job]
    // The folder is listed once for an opening of the palette; a search that needs the list waits for it, and is given up like any other.
    val inText = PaletteSection.TEXT in searches(ask.scope) && ask.query.trim().length >= TEXT_QUERY_MIN && where.folder != null
    // The text is searched a moment after the last key: a search that the next key ends is not begun.
    if (inText) delay(TEXT_PAUSE_MS)
    val listed = if (files != null && ask.query.isNotBlank() && (PaletteSection.FILES in searches(ask.scope) || inText)) files.await() else null
    val values = j3.settings.J3SettingsService.getInstance().values.value
    val sources = PaletteSources(
      sessions.store.list(), { query, limit, only -> index.searchThreads(query, limit, only) { job?.isActive != false } }, commands,
      files = listed, settings = { query, limit -> j3.settings.settingItems(values, query, limit) },
      // j3's own reader over the names the listing gave, here off the UI thread: no program is started, a link is
      // never read through, and the search ends at its limits or within one file's read of the next thing asked.
      text = { query ->
        val folder = where.folder
        if (folder == null || listed == null) TextFound(emptyList(), false)
        else try {
          searchText(java.nio.file.Path.of(folder), listed, query, TextLimits(maxHits = limitFor(PaletteScope.TEXT)), nowMs = System::currentTimeMillis, goOn = { job?.isActive != false })
        }
        catch (_: java.nio.file.InvalidPathException) { TextFound(emptyList(), false) }
      },
    )
    val found = searchPalette(ask, where, sources, project = { projectNames.computeIfAbsent(it.projectPath) { _ -> projectName(it) } })
    job?.ensureActive()
    found
  }

  private companion object {
    const val MAX_THREADS = 500
    const val FOLLOW_MS = 1_000L
  }
}

/** Search everywhere: a field, and under it threads with their messages, files and actions. Enter opens or runs the selected row. */
internal object PalettePopup {
  /** Opens the palette in the middle of the j3 window. Call on the UI thread. */
  fun show(project: Project, initialQuery: String = "", initialScope: PaletteScope = PaletteScope.ALL): PaletteModel {
    val frame = WindowManager.getInstance().getFrame(project)
    // What the commands act on is what had the focus before the palette took it.
    val context: Component? = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner?.takeIf { frame != null && javax.swing.SwingUtilities.isDescendingFrom(it, frame) }
                              ?: frame?.rootPane
    val commands = commands(context)
    val service = project.service<PaletteService>()
    service.ensureIndex()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val where = whereNow(project)
    val files = where.folder?.let { service.listing(it, scope) }
    val model = PaletteModel(scope, PaletteAsk(initialQuery, initialScope), service.revision) { service.search(it, where, commands, files) }
    var popup: JBPopup? = null
    fun run(item: PaletteItem, asked: PaletteAsk) {
      if (item is PaletteItem.FileItem || item is PaletteItem.TextItem) {
        // Opened through the check of the Files window: a path that is gone, or that leads out of the thread's folder, opens nothing, and the palette stays and says so.
        val folder = where.folder ?: return
        val path = (item as? PaletteItem.FileItem)?.path ?: (item as PaletteItem.TextItem).path
        scope.launch(Dispatchers.EDT + com.intellij.openapi.application.ModalityState.any().asContextElement()) {
          val owner = where.projectPath?.let { j3.ui.files.Owner(where.threadId, it, folder) }
          if (j3.ui.right.openInEditor(project, folder, path, owner = owner, line = (item as? PaletteItem.TextItem)?.line)) popup?.cancel() else model.say(cannotOpen(path))
        }
        return
      }
      popup?.cancel()
      // After the popup has closed and the focus is back where it was.
      ApplicationManager.getApplication().invokeLater {
        if (project.isDisposed) return@invokeLater
        when (item) {
          is PaletteItem.ThreadItem -> project.service<ThreadsController>().actions.open(item.threadId)
          is PaletteItem.MessageItem -> {
            project.service<ThreadsController>().actions.open(item.threadId)
            FindRequests.open(item.threadId, asked.query.trim())
          }
          // The action itself is run, with its own checks and questions: the palette adds no way around them.
          is PaletteItem.CommandItem -> ActionManager.getInstance().getAction(item.actionId)?.let {
            ActionManager.getInstance().tryToExecute(it, null, context, PLACE, true)
          }
          // The page the setting is on: the settings window cannot be told which control.
          is PaletteItem.SettingItem -> j3.settings.SettingsPage.entries.firstOrNull { it.id == item.pageId }?.let { j3.settings.showJ3Settings(project, it) }
          is PaletteItem.FileItem, is PaletteItem.TextItem -> {}
        }
      }
    }
    val panel = j3.ui.j3ComposePanel { Palette(model, where, ::run) { popup?.cancel() } }
    panel.preferredSize = Dimension(JBUI.scale(620), JBUI.scale(440))
    popup = JBPopupFactory.getInstance().createComponentPopupBuilder(panel, panel)
      .setRequestFocus(true).setFocusable(true).setMovable(false).setResizable(false)
      .setCancelOnClickOutside(true).setCancelOnWindowDeactivation(true).setCancelKeyEnabled(true)
      .createPopup()
    Disposer.register(popup) { scope.cancel() }
    popup.showCenteredInCurrentWindow(project)
    lastPanel = panel
    lastPopup = popup
    return model
  }

  /** On the UI thread: where the user is, from what is kept in memory: the thread in front, its project and the folder it works in. */
  internal fun whereNow(project: Project): PaletteWhere {
    val thread = project.service<j3.ui.panel.ThreadPanelController>().selectedThreadId()?.let { ThreadSessions.getInstance().store.get(it) }
    return PaletteWhere(thread?.id, thread?.projectPath, thread?.workDir)
  }

  /** The palette opened last, for a dev command to close. */
  @Volatile
  var lastPopup: JBPopup? = null
    private set

  /** The panel of the palette opened last, for a dev command to draw. */
  @Volatile
  var lastPanel: JComponent? = null
    private set

  /** j3's actions that can be run where [context] is, by name. */
  private fun commands(context: Component?): List<PaletteItem.CommandItem> {
    val actions = ActionManager.getInstance()
    val dataContext = DataManager.getInstance().getDataContext(context)
    return actions.getActionIdList("j3.").mapNotNull { id ->
      val action = actions.getAction(id)?.takeIf { it !is ActionGroup } ?: return@mapNotNull null
      // Asked here, on the UI thread, only if that is where the action answers. See [isPaletteCommand].
      val onUiThread = action.actionUpdateThread == ActionUpdateThread.EDT
      if (!isPaletteCommand(id, action.templatePresentation.text, onUiThread)) return@mapNotNull null
      val event = AnActionEvent.createEvent(action, dataContext, null, PLACE, ActionUiKind.NONE, null)
      ActionUtil.updateAction(action, event)
      val name = event.presentation.text
      if (!event.presentation.isEnabled || !isPaletteCommand(id, name, onUiThread)) return@mapNotNull null
      PaletteItem.CommandItem(id, name.orEmpty(), KeymapUtil.getFirstKeyboardShortcutText(action))
    }.sortedBy { it.name.lowercase() }
  }

  const val PLACE = "j3.Palette"
}

@Composable
private fun Palette(model: PaletteModel, where: PaletteWhere, run: (PaletteItem, PaletteAsk) -> Unit, close: () -> Unit) {
  val shown by model.shown.collectAsState()
  val results = shown.results
  val field = rememberTextFieldState(model.ask.value.query)
  val focus = remember { FocusRequester() }
  LaunchedEffect(Unit) { focus.requestFocus() }
  LaunchedEffect(Unit) { snapshotFlow { field.text.toString() }.collect { model.type(it) } }
  val colors = JewelTheme.globalColors
  val current = shown.current
  // A row that is clicked is run for what it was found for.
  val click: (PaletteItem) -> Unit = { item -> shown.asked?.let { run(item, it) } }
  Column(Modifier.fillMaxSize().background(colors.panelBackground).padding(10.dp)) {
    TextField(
      state = field, placeholder = { Text("Search", color = colors.text.info) },
      modifier = Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when (event.key) {
          Key.DirectionDown -> { model.move(true); true }
          Key.DirectionUp -> { model.move(false); true }
          // Nothing while the rows belong to an older ask: the row under the selection is not what was asked for.
          Key.Enter, Key.NumPadEnter -> { model.ask.value.copy(query = field.text.toString()).let { now -> model.toRun(now)?.let { run(it, now) } }; true }
          Key.Escape -> { close(); true }
          else -> false
        }
      },
    )
    Column(Modifier.fillMaxWidth().weight(1f).padding(top = 6.dp).verticalScroll(rememberScrollState())) {
      Section("Threads", results.threads, current, click) { row ->
        when (row) {
          is PaletteItem.ThreadItem -> row.title to row.detail
          is PaletteItem.MessageItem -> "${row.threadTitle} · “${row.snippet}”" to row.detail
          else -> "" to ""
        }
      }
      Section("Files", results.files, current, click) { row -> row.path.substringAfterLast('/') to row.path.substringBeforeLast('/', "") }
      Section("Text", results.text, current, click) { row -> row.text to "${row.path}:${row.line}" }
      if (results.stoppedEarly) Text(STOPPED_EARLY, color = colors.text.info, modifier = Modifier.padding(8.dp))
      Section("Actions", results.actions, current, click) { row ->
        when (row) {
          is PaletteItem.CommandItem -> row.name to row.shortcut
          is PaletteItem.SettingItem -> row.name to row.value
          else -> "" to ""
        }
      }
      shown.asked?.let { asked -> emptyLine(asked, where, results)?.let { Text(it, color = colors.text.info, modifier = Modifier.padding(8.dp)) } }
    }
    val said by model.said.collectAsState()
    said?.let { Text(it, color = colors.text.info, modifier = Modifier.padding(8.dp)) }
  }
}

@Composable
private fun <T : PaletteItem> Section(title: String, rows: List<T>, current: PaletteItem?, run: (PaletteItem) -> Unit, texts: (T) -> Pair<String, String>) {
  if (rows.isEmpty()) return
  val colors = JewelTheme.globalColors
  Text(title.uppercase(), color = colors.text.info, fontSize = 11.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 8.dp, top = 8.dp, bottom = 2.dp))
  for (row in rows) {
    val (main, side) = texts(row)
    val isCurrent = row.key == current?.key
    Row(
      Modifier.fillMaxWidth()
        .background(if (isCurrent) colors.outlines.focused.copy(alpha = 0.25f) else androidx.compose.ui.graphics.Color.Transparent, RoundedCornerShape(4.dp))
        .clickable { run(row) }.padding(horizontal = 8.dp, vertical = 5.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(main, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
      if (side.isNotEmpty()) Text(side, color = colors.text.info, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 12.dp))
    }
  }
}

/** Opens the palette. Only in the j3 window. */
internal class PaletteAction : DumbAwareAction() {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    e.presentation.isEnabledAndVisible = e.project?.let { J3Workspace.isWorkspace(it) } == true
  }

  override fun actionPerformed(e: AnActionEvent) {
    e.project?.let { PalettePopup.show(it) }
  }
}
