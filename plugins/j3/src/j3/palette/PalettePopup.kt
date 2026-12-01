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
import androidx.compose.ui.graphics.toComposeImageBitmap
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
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

  /**
   * What [folder] is at this opening of the palette, looked at off the UI thread at once, before anything is asked:
   * what it was when it was attached ([attached]), and for a folder nobody attached (one that is no root of the
   * code) what it is now. Null for a folder that cannot be looked at.
   */
  fun identity(folder: String, scope: CoroutineScope, attached: () -> j3.code.RootIdentity?): kotlinx.coroutines.Deferred<j3.code.RootIdentity?> =
    scope.async(Dispatchers.IO) {
      try { attached() ?: j3.code.rootIdentity(j3.checkpoints.jdkFileSystem().getPath(folder)) } catch (_: java.nio.file.InvalidPathException) { null }
    }

  /**
   * The names of the files of [folder], listed off the UI thread, once for an opening of the palette
   * ([j3.ui.chat.listFiles]: git's list, which starts nothing a repository configures, or a walk that follows no
   * link), with what the folder was at the opening ([was]). A folder that is not held any more ([held]) is not listed.
   */
  fun listing(folder: String, scope: CoroutineScope, was: kotlinx.coroutines.Deferred<j3.code.RootIdentity?>, held: (j3.code.RootIdentity?) -> Boolean): kotlinx.coroutines.Deferred<FolderListing> =
    scope.async(Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.LAZY) {
      val identity = was.await()
      try {
        FolderListing(identity, if (held(identity)) j3.ui.chat.listFiles(java.nio.file.Path.of(folder)) else emptyList())
      }
      catch (_: java.nio.file.InvalidPathException) { FolderListing(null, emptyList()) }
    }

  /**
   * What [ask] finds for a user who is at [where]. Never on the UI thread: it reads the threads, asks the file
   * system about folders, and goes through the index. Given up as soon as the palette asks something else.
   */
  suspend fun search(
    ask: PaletteAsk, where: PaletteWhere, commands: List<PaletteItem.CommandItem>, files: kotlinx.coroutines.Deferred<FolderListing>? = null,
    /** Whether the folder in front may be read now ([folderHeld]), given what it was at the opening. Asks the disk. */
    held: (j3.code.RootIdentity?) -> Boolean = { it != null },
    symbols: (folder: String, query: String, limit: Int) -> List<j3.code.SymbolRow> = { _, _, _ -> emptyList() },
  ): PaletteResults = withContext(Dispatchers.IO) {
    val job = currentCoroutineContext()[Job]
    // The folder is listed once for an opening of the palette; a search that needs the list waits for it, and is given up like any other.
    val inText = PaletteSection.TEXT in searches(ask.scope) && ask.query.trim().length >= TEXT_QUERY_MIN && where.folder != null
    // The text is searched a moment after the last key: a search that the next key ends is not begun.
    if (inText) delay(TEXT_PAUSE_MS)
    val listed = if (files != null && ask.query.isNotBlank() && (PaletteSection.FILES in searches(ask.scope) || inText)) files.await() else null
    val values = j3.settings.J3SettingsService.getInstance().values.value
    val sources = PaletteSources(
      sessions.store.list(), { query, limit, only -> index.searchThreads(query, limit, only) { job?.isActive != false } }, commands,
      files = listed?.paths, settings = { query, limit -> j3.settings.settingItems(values, query, limit) },
      // From the code index, which is in memory; a folder that was not read yet gives none, and is read for the next ask.
      symbols = { query, limit -> where.folder?.let { folder -> symbols(folder, query, limit).map(::symbolItem) }.orEmpty() },
      // j3's own reader over the names the listing gave, here off the UI thread: no program is started, a link is
      // never read through, and the search ends at its limits or within one file's read of the next thing asked.
      text = { query ->
        val folder = where.folder
        if (folder == null || listed == null) TextFound(emptyList(), false)
        else try {
          // Under the folder that was attached and no other: one nobody could record is not read.
          if (!held(listed.identity)) TextFound(emptyList(), false, moved = true)
          else searchText(
            j3.checkpoints.jdkFileSystem().getPath(folder), listed.paths, query, TextLimits(maxHits = limitFor(PaletteScope.TEXT)), nowMs = System::currentTimeMillis,
            goOn = { job?.isActive != false }, expected = listed.identity,
          )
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

/** The files of a folder as they were listed for an opening of the palette ([paths]), and what the folder was then ([identity]; null for one that could not be looked at). */
internal class FolderListing(val identity: j3.code.RootIdentity?, val paths: List<String>)

/** Search everywhere (board `Palette`): the scope tabs, the field, and under it threads with their messages, files, text and actions. Enter opens or runs the selected row; ⌘Enter opens it beside; ⌥Enter adds it to the message. */
internal object PalettePopup {
  /** Opens the palette 90 px under the top of the j3 window, in its middle. Call on the UI thread. */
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
    // What the folder was when the window attached it; a folder that is no root of the code is held to what it is now, at this opening.
    val nav = j3.nav.CodeNav.of(project)
    fun isRoot(folder: String) = nav.roots().any { it.root.trimEnd('/') == folder.trimEnd('/') }
    val wasRoot = where.folder?.let(::isRoot) == true
    // Off the UI thread: whether the folder in front is still attached, if it was, and still the folder it was at this opening.
    fun held(was: j3.code.RootIdentity?): Boolean {
      val folder = where.folder ?: return false
      return try { folderHeld(wasRoot, isRoot(folder), was) { j3.code.sameRoot(j3.checkpoints.jdkFileSystem().getPath(folder), it) } } catch (_: java.nio.file.InvalidPathException) { false }
    }
    val identity = where.folder?.let { folder -> service.identity(folder, scope) { nav.identityOf(folder) } }
    val files = where.folder?.let { folder -> identity?.let { service.listing(folder, scope, it, ::held) } }
    // The names of the code are asked for from an index that may still be read: when its first reading ends, the same ask is made once more.
    val readings = MutableStateFlow(0L)
    val ends = ConcurrentHashMap<String, IndexEnds>()
    where.folder?.trimEnd('/')?.let { ends[it] = IndexEnds(nav.index.status(it).phase) }
    val unwatch = if (where.folder == null) null else nav.index.onChange { root ->
      if (ends.computeIfAbsent(root.trimEnd('/')) { IndexEnds(j3.code.IndexPhase.NONE) }.at(nav.index.status(root).phase)) readings.update { it + 1 }
    }
    val model = PaletteModel(scope, PaletteAsk(initialQuery, initialScope), service.revision.combine(readings) { messages, code -> messages + code }) { ask ->
      service.search(ask, where, commands, files, ::held) { folder, query, limit -> nav.engine.symbols(folder, query, limit) }
    }
    val ui = Dispatchers.EDT + com.intellij.openapi.application.ModalityState.any().asContextElement()
    var popup: JBPopup? = null

    /** On the UI thread, after the palette has closed and the focus is back where it was: what [act] says. */
    fun perform(act: PaletteAct) {
      if (project.isDisposed) return
      val threads = project.service<ThreadsController>()
      fun thread(id: String, beside: Boolean) {
        if (!beside) return threads.actions.open(id)
        val sessions = ThreadSessions.getInstance()
        if (sessions.store.get(id) == null || sessions.isDeleting(id)) return
        val file = project.service<j3.ui.chat.ThreadFiles>().file(id)
        val manager = com.intellij.openapi.fileEditor.ex.FileEditorManagerEx.getInstanceEx(project)
        val options = com.intellij.openapi.fileEditor.impl.FileEditorOpenOptions(requestFocus = true)
        val column = columnBeside(project)
        if (column.window != null) manager.openFile(file, column.window, options)
        else manager.openFile(file, null, options.copy(openMode = com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl.OpenMode.RIGHT_SPLIT))
      }
      when (act) {
        is PaletteAct.OpenThread -> thread(act.threadId, act.beside)
        is PaletteAct.OpenMessage -> {
          thread(act.threadId, act.beside)
          FindRequests.open(act.threadId, act.query)
        }
        // The action itself is run, with its own checks and questions: the palette adds no way around them.
        is PaletteAct.Run -> ActionManager.getInstance().getAction(act.actionId)?.let { ActionManager.getInstance().tryToExecute(it, null, context, PLACE, true) }
        // The page the setting is on: the settings window cannot be told which control.
        is PaletteAct.OpenSetting -> j3.settings.SettingsPage.entries.firstOrNull { it.id == act.pageId }?.let { j3.settings.showJ3Settings(project, it) }
        // Into the message box of the thread that was in front, at its caret, with what is there kept; the box takes the caret. Nothing is sent.
        is PaletteAct.Mention -> {
          threads.actions.open(act.threadId)
          j3.ui.chat.ComposerRequests.insertWhenShown(act.threadId, act.text + " ")
        }
        is PaletteAct.OpenFile, is PaletteAct.OpenSymbol -> {}
      }
    }

    /** A key on the row [item], found for [asked]. False when the key does nothing on that row: the palette stays as it is. */
    fun press(key: PaletteKey, item: PaletteItem, asked: PaletteAsk): Boolean {
      val act = act(key, item, where, asked.query) ?: return false
      if (act is PaletteAct.OpenFile) {
        // Opened through the check of the Files window: a path that is gone, or that leads out of the thread's folder, opens nothing, and the palette stays and says so.
        val folder = where.folder ?: return false
        scope.launch(ui) {
          val owner = where.projectPath?.let { j3.ui.files.Owner(where.threadId, it, folder) }
          // Opened only under the folder that was attached: asked off the UI thread, as the last thing before the tab opens.
          val was = identity?.await()
          val moved = java.util.concurrent.atomic.AtomicBoolean(was == null)
          val placed = if (was == null) j3.ui.right.Placed.REFUSED else j3.ui.right.openPlaced(
            project, folder, act.path, owner = owner, line = act.line, column = if (act.beside) ({ columnBeside(project) }) else null,
            inside = { held(was).also { moved.set(!it) } },
            // From memory, right before the tab opens: a folder that was detached meanwhile opens nothing.
            stillWanted = { (!wasRoot || isRoot(folder)).also { if (!it) moved.set(true) } },
          )
          val opened = placed != j3.ui.right.Placed.REFUSED && placed != j3.ui.right.Placed.NOT_WANTED
          // A file that was not found is not looked for further: the folder may be another one, with no such file in it.
          if (!opened && !moved.get()) moved.set(!withContext(Dispatchers.IO) { held(was) })
          lastOpened = opened
          if (opened) popup?.cancel() else model.say(fileRefusal(act.path, folder, moved.get()))
        }
        return true
      }
      if (act is PaletteAct.OpenSymbol) {
        // As a click on a name: found again, and opened through the checks of a reading of its root. What is gone says so here.
        scope.launch(ui) {
          val said = j3.nav.openSymbol(project, act.target, if (act.beside) ({ columnBeside(project) }) else null)
          lastOpened = said == null
          if (said == null) popup?.cancel() else model.say(said)
        }
        return true
      }
      popup?.cancel()
      ApplicationManager.getApplication().invokeLater { perform(act) }
      return true
    }

    val panel = j3.ui.j3ComposePanel { PalettePanel(model, where, ::rowIcon, { key, item, asked -> press(key, item, asked) }) { popup?.cancel() } }
    val width = JBUI.scale(PALETTE_WIDTH)
    fun height(shown: PaletteShown): Int {
      val results = shown.results
      val lines = (if (results.stoppedEarly) 1 else 0) + (if (shown.asked?.let { emptyLine(it, where, results) } != null) 1 else 0)
      return JBUI.scale(paletteHeight(listOf(results.threads.size, results.symbols.size, results.files.size, results.text.size, results.actions.size).filter { it > 0 }, lines))
    }
    panel.preferredSize = Dimension(width, height(model.shown.value))
    popup = JBPopupFactory.getInstance().createComponentPopupBuilder(panel, panel)
      .setRequestFocus(true).setFocusable(true).setMovable(false).setResizable(false)
      .setCancelOnClickOutside(true).setCancelOnWindowDeactivation(true).setCancelKeyEnabled(true)
      // The board's outline; the corners are the window's own, which the system rounds.
      .setBorderColor(com.intellij.ui.JBColor(PALETTE_LINE.light, PALETTE_LINE.dark))
      .createPopup()
    Disposer.register(popup) {
      unwatch?.invoke()
      scope.cancel()
    }
    val root = frame?.rootPane
    if (root != null && root.isShowing) popup.show(com.intellij.ui.awt.RelativePoint(root, java.awt.Point((root.width - width) / 2, JBUI.scale(PALETTE_TOP))))
    else popup.showCenteredInCurrentWindow(project)
    // As high as its rows, up to the height where they scroll.
    fun fit() {
      val shownPopup = popup
      if (shownPopup.isDisposed || !shownPopup.isVisible) return
      val wanted = Dimension(width, height(model.shown.value))
      if (shownPopup.size != wanted) shownPopup.size = wanted
    }
    scope.launch(ui) { model.shown.collect { fit() } }
    // Rows that were there before the window was: it takes its first size as it comes up, and its right one after.
    scope.launch(ui) { for (wait in listOf(60L, 200L, 600L)) { delay(wait); fit() } }
    lastPanel = panel
    lastPopup = popup
    lastPress = { key -> model.ask.value.let { now -> model.toRun(now)?.let { press(key, it, now) } } }
    return model
  }

  /** On the UI thread: the column a row opens in with ⌘Enter ([besideColumn]): the other column of the middle when it has two, else a new one to the right of the tab in front. */
  private fun columnBeside(project: Project): j3.ui.right.TabColumn {
    val manager = com.intellij.openapi.fileEditor.ex.FileEditorManagerEx.getInstanceEx(project)
    val columns = manager.splitters.getWindows().sortedBy { it.component.locationOnScreenOrNull()?.x ?: 0 }
    val at = besideColumn(columns.size, columns.indexOf(manager.currentWindow))
    return j3.ui.right.TabColumn(at?.let { columns[it] })
  }

  private fun java.awt.Component.locationOnScreenOrNull(): java.awt.Point? = if (isShowing) locationOnScreen else null

  /** On the UI thread: the picture a row starts with that is the platform's or the Files window's: the type mark of a file (the one the Files window draws), the icon of an action. */
  private fun rowIcon(item: PaletteItem): RowIcon? {
    val icon: javax.swing.Icon = when (item) {
      is PaletteItem.FileItem -> j3.ui.files.TypeMarkIcon(j3.ui.right.typeMark(item.path.substringAfterLast('/')))
      is PaletteItem.CommandItem -> ActionManager.getInstance().getAction(item.actionId)?.templatePresentation?.icon ?: return null
      else -> return null
    }
    val w = icon.iconWidth
    val h = icon.iconHeight
    if (w <= 0 || h <= 0) return null
    val image = java.awt.image.BufferedImage(w * 2, h * 2, java.awt.image.BufferedImage.TYPE_INT_ARGB)
    val g = image.createGraphics()
    try {
      g.scale(2.0, 2.0)
      icon.paintIcon(null, g, 0, 0)
    }
    finally {
      g.dispose()
    }
    val unit = JBUI.scale(1f)
    return RowIcon(image.toComposeImageBitmap(), w / unit, h / unit)
  }

  /** For a dev command: presses a key on the selected row of the palette opened last, as the field does. Null when the rows are not those of what the palette says; false when the key does nothing on the row. */
  @Volatile
  var lastPress: ((PaletteKey) -> Boolean?)? = null
    private set

  /** For a dev command: whether the last file row that was pressed opened. */
  @Volatile
  var lastOpened: Boolean? = null
    private set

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
