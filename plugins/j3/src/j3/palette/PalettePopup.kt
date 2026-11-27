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
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.bridge.JewelComposePanel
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

  /** Threads that changed since the index last looked at them. */
  private val dirty: MutableSet<String> = ConcurrentHashMap.newKeySet()
  private val started = AtomicBoolean(false)

  /** A project's name by its folder. Working it out asks the file system. */
  private val projectNames = ConcurrentHashMap<String, String>()

  /** Starts building the message index, once. */
  fun ensureIndex() {
    if (!started.compareAndSet(false, true)) return
    val store = sessions.store
    // Listening starts first, so a change made while the index is built is not missed.
    scope.launch(Dispatchers.IO) { store.changes.collect { dirty += it } }
    scope.launch(Dispatchers.IO) {
      // Newest first in the list; put oldest first, so that the newest count as put last.
      for (thread in store.list().take(MAX_THREADS).asReversed()) index.put(thread.id, thread.title, store.peekTranscript(thread.id))
      // An agent that writes changes its thread many times a second. The index looks once a second.
      while (true) {
        delay(FOLLOW_MS)
        for (id in dirty.toList()) {
          dirty -= id
          val thread = store.get(id)
          if (thread == null) index.remove(id) else index.put(id, thread.title, store.peekTranscript(id))
        }
      }
    }
  }

  /** Never on the UI thread: it reads the threads, asks the file system about folders, and goes through the index. */
  suspend fun search(query: String, commands: List<PaletteItem.CommandItem>): PaletteResults = withContext(Dispatchers.IO) {
    val job = currentCoroutineContext()[Job]
    PaletteResults(
      searchThreads(sessions.store.list(), query, project = { projectNames.computeIfAbsent(it.projectPath) { _ -> projectName(it) } }),
      // Given up as soon as the user has typed on.
      index.search(query) { job?.isActive != false },
      searchCommands(commands, query),
    )
  }

  private companion object {
    const val MAX_THREADS = 500
    const val FOLLOW_MS = 1_000L
  }
}

/** What the palette shows at this moment. */
internal class PaletteModel(scope: CoroutineScope, initialQuery: String, private val search: suspend (String) -> PaletteResults) {
  val query = MutableStateFlow(initialQuery)
  val results = MutableStateFlow(PaletteResults())
  val selected = MutableStateFlow(0)

  /** The query the results on show belong to; null before the first results. */
  val searched = MutableStateFlow<String?>(null)

  init {
    // A new query ends the search for the one before it: typing never waits for a search.
    scope.launch {
      query.collectLatest { wanted ->
        results.value = search(wanted)
        selected.value = 0
        searched.value = wanted
      }
    }
  }

  fun move(forward: Boolean) {
    selected.value = moveSelection(results.value.all.size, selected.value, forward)
  }

  fun current(): PaletteItem? = results.value.all.getOrNull(selected.value)
}

/** The command palette: a field, and under it threads, messages and commands. Enter opens or runs the selected row. */
internal object PalettePopup {
  /** Opens the palette in the middle of the j3 window. Call on the UI thread. */
  fun show(project: Project, initialQuery: String = ""): PaletteModel {
    val frame = WindowManager.getInstance().getFrame(project)
    // What the commands act on is what had the focus before the palette took it.
    val context: Component? = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner?.takeIf { frame != null && javax.swing.SwingUtilities.isDescendingFrom(it, frame) }
                              ?: frame?.rootPane
    val commands = commands(context)
    val service = project.service<PaletteService>()
    service.ensureIndex()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val model = PaletteModel(scope, initialQuery) { service.search(it, commands) }
    var popup: JBPopup? = null
    fun run(item: PaletteItem) {
      val asked = model.query.value
      popup?.cancel()
      // After the popup has closed and the focus is back where it was.
      ApplicationManager.getApplication().invokeLater {
        if (project.isDisposed) return@invokeLater
        when (item) {
          is PaletteItem.ThreadItem -> project.service<ThreadsController>().actions.open(item.threadId)
          is PaletteItem.MessageItem -> {
            project.service<ThreadsController>().actions.open(item.threadId)
            FindRequests.open(item.threadId, asked.trim())
          }
          // The action itself is run, with its own checks and questions: the palette adds no way around them.
          is PaletteItem.CommandItem -> ActionManager.getInstance().getAction(item.actionId)?.let {
            ActionManager.getInstance().tryToExecute(it, null, context, PLACE, true)
          }
        }
      }
    }
    val panel = JewelComposePanel { Palette(model, ::run) { popup?.cancel() } }
    panel.preferredSize = Dimension(JBUI.scale(620), JBUI.scale(440))
    popup = JBPopupFactory.getInstance().createComponentPopupBuilder(panel, panel)
      .setRequestFocus(true).setFocusable(true).setMovable(false).setResizable(false)
      .setCancelOnClickOutside(true).setCancelOnWindowDeactivation(true).setCancelKeyEnabled(true)
      .createPopup()
    Disposer.register(popup) { scope.cancel() }
    popup.showCenteredInCurrentWindow(project)
    lastPanel = panel
    return model
  }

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
      val event = AnActionEvent.createEvent(action, dataContext, null, PLACE, ActionUiKind.NONE, null)
      ActionUtil.updateAction(action, event)
      val name = event.presentation.text
      if (!event.presentation.isEnabled || !isPaletteCommand(id, name)) return@mapNotNull null
      PaletteItem.CommandItem(id, name.orEmpty(), KeymapUtil.getFirstKeyboardShortcutText(action))
    }.sortedBy { it.name.lowercase() }
  }

  const val PLACE = "j3.Palette"
}

@Composable
private fun Palette(model: PaletteModel, run: (PaletteItem) -> Unit, close: () -> Unit) {
  val results by model.results.collectAsState()
  val selected by model.selected.collectAsState()
  val searched by model.searched.collectAsState()
  val field = rememberTextFieldState(model.query.value)
  val focus = remember { FocusRequester() }
  LaunchedEffect(Unit) { focus.requestFocus() }
  LaunchedEffect(Unit) { snapshotFlow { field.text.toString() }.collect { model.query.value = it } }
  val colors = JewelTheme.globalColors
  val current = results.all.getOrNull(selected)
  Column(Modifier.fillMaxSize().background(colors.panelBackground).padding(10.dp)) {
    TextField(
      state = field, placeholder = { Text("Search threads, messages and commands", color = colors.text.info) },
      modifier = Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when (event.key) {
          Key.DirectionDown -> { model.move(true); true }
          Key.DirectionUp -> { model.move(false); true }
          Key.Enter, Key.NumPadEnter -> { model.current()?.let(run); true }
          Key.Escape -> { close(); true }
          else -> false
        }
      },
    )
    Column(Modifier.fillMaxWidth().weight(1f).padding(top = 6.dp).verticalScroll(rememberScrollState())) {
      Section("Threads", results.threads, current, run) { it.title to it.detail }
      Section("In messages", results.messages, current, run) { it.snippet to it.threadTitle }
      Section("Commands", results.commands, current, run) { it.name to it.shortcut }
      if (searched != null && results.all.isEmpty()) Text("No matches", color = colors.text.info, modifier = Modifier.padding(8.dp))
    }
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

/** Opens the command palette. Only in the j3 window. */
internal class PaletteAction : DumbAwareAction() {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    e.presentation.isEnabledAndVisible = e.project?.let { J3Workspace.isWorkspace(it) } == true
  }

  override fun actionPerformed(e: AnActionEvent) {
    e.project?.let { PalettePopup.show(it) }
  }
}
