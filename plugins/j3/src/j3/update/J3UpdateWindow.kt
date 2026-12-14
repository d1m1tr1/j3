package j3.update

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import j3.ui.J3Palette
import j3.ui.shadeColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import java.nio.file.Path
import javax.swing.Action
import javax.swing.JComponent

/*
 * The window of Check for Updates (issue #18, drawing J3Update.png). Not modal: the user goes on working while it
 * downloads. Its words are [updateView]'s; it draws them and turns a press into a call of [J3Updates].
 */

/** What a press of the window does: the button's words, the link at the left, the link to the switch, Show all. */
internal class UpdateWindowActions(
  val press: (String, UpdateState) -> Unit,
  val left: (UpdateState) -> Unit,
  val settings: () -> Unit,
  val showAll: (String) -> Unit,
)

/** The window. One per app: [J3CheckForUpdates] brings it to the front again. [preview], for a dev run, is a state and a system that it shows in place of the service's. */
internal class J3UpdateWindow(private val project: Project?, private val updates: J3Updates, private val preview: Pair<UpdateState, Os>? = null) :
  DialogWrapper(project, null, false, IdeModalityType.MODELESS, false) {
  init {
    title = CHECK_FOR_UPDATES
    init()
  }

  override fun createActions(): Array<Action> = emptyArray()

  override fun createCenterPanel(): JComponent {
    val actions = UpdateWindowActions(
      press = { words, state -> press(words, state) },
      left = { state -> BrowserUtil.browse(pageOf(state)) },
      settings = { j3.settings.showJ3Settings(project, j3.settings.SettingsPage.AGENTS, "agents.j3versions") },
      showAll = { page -> if (notesLinkOpens(page) && page.startsWith(RELEASES_PAGES)) BrowserUtil.browse(page) },
    )
    org.jetbrains.jewel.foundation.enableNewSwingCompositing()
    return j3.ui.j3ComposePanel {
      val live by updates.state.collectAsState()
      val state = preview?.first ?: live
      // The time of drawing, anew each minute, and the threads at work, counted again whenever a thread changes.
      val now by produceState(System.currentTimeMillis()) {
        while (true) {
          kotlinx.coroutines.delay(60_000)
          value = System.currentTimeMillis()
        }
      }
      val working by produceState(0) {
        value = withContext(Dispatchers.IO) { workingThreads() }
        j3.sessions.ThreadSessions.getInstance().store.changes.collect { value = withContext(Dispatchers.IO) { workingThreads() } }
      }
      // The version file is read once, off the UI thread.
      val own by produceState(J3UpdateDev.own ?: "") { value = J3UpdateDev.own ?: withContext(Dispatchers.IO) { j3.J3Version.own ?: j3.J3Version.shown } }
      val view = updateView(state, own, if (preview != null) 2 else working, now, preview?.second ?: currentOs())
      androidx.compose.runtime.SideEffect { primary = view.primary?.let { it to state } }
      j3.ui.chat.ProvideChatMarkdown { UpdateBody(view, state, actions, measured = ::fit) }
    }.also {
      it.preferredSize = java.awt.Dimension(com.intellij.util.ui.JBUI.scale(WIDTH), com.intellij.util.ui.JBUI.scale(180))
      panel = it
    }
  }

  private var panel: JComponent? = null

  /** The blue button of what the window shows now, and the state it is for: Enter presses it. On the UI thread. */
  private var primary: Pair<String, UpdateState>? = null

  override fun createSouthPanel(): JComponent? {
    rootPane?.registerKeyboardAction({ primary?.let { (words, state) -> press(words, state) } },
      javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ENTER, 0), JComponent.WHEN_IN_FOCUSED_WINDOW)
    return null
  }

  /** The window is as high as its body, which changes with each state. [pixels] are of the Compose root. */
  private fun fit(pixels: Int) {
    val host = panel ?: return
    val height = j3.ui.hostHeight(pixels, com.intellij.ui.scale.JBUIScale.sysScale(host))
    if (height <= 0 || host.preferredSize.height == height) return
    host.preferredSize = java.awt.Dimension(com.intellij.util.ui.JBUI.scale(WIDTH), height)
    host.revalidate()
    // Not while Compose measures: the window is packed after it.
    javax.swing.SwingUtilities.invokeLater { if (!isDisposed) window?.pack() }
  }

  /** The width of the drawing's window. */
  private companion object {
    const val WIDTH = 452
  }

  private fun press(words: String, state: UpdateState) {
    when (words) {
      LATER, CLOSE, HIDE -> close(OK_EXIT_CODE)
      DOWNLOAD -> {
        updates.download()
        project?.let { showProgressWhileDownloading(it) }
      }
      CANCEL -> updates.cancel()
      TRY_AGAIN -> {
        if (state is UpdateState.Failed && state.asset != null) updates.download() else updates.check()
        project?.let { showProgressWhileDownloading(it) }
      }
      OPEN_INSTALLER -> (state as? UpdateState.Ready)?.file?.let { openInstaller(it) }
      // Off the UI thread: on Linux it asks the system which program shows folders.
      else -> (state as? UpdateState.Ready)?.file?.let { file -> com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread { com.intellij.ide.actions.RevealFileAction.openFile(file) } }
    }
  }
}

/** The page that `Open on GitHub` opens: the release's own when it is one of j3's, else the newest. */
internal fun pageOf(state: UpdateState): String {
  val release = when (state) {
    is UpdateState.Answer -> (state.look as? Look.Newer)?.release
    is UpdateState.Downloading -> state.release
    is UpdateState.Proving -> state.release
    is UpdateState.Ready -> state.release
    is UpdateState.Failed -> state.release
    else -> null
  }
  return release?.page?.takeIf { it.startsWith(RELEASES_PAGES) } ?: RELEASES_LATEST_PAGE
}

/** The threads at work in every workspace: in a turn, waiting on the user in one, or with agents in the background. */
internal fun workingThreads(): Int = j3.sessions.ThreadSessions.getInstance().store.list().count {
  it.state == j3.threads.ThreadState.WORKING || it.state == j3.threads.ThreadState.WAITING || it.backgroundAgents > 0
}

/** Calls made 13: opens the image the user pressed for, off the UI thread. j3 does not quit, mount or copy anything. */
internal fun openInstaller(file: Path) {
  com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread {
    runCatching {
      when (currentOs()) {
        Os.MAC -> com.intellij.execution.configurations.GeneralCommandLine("/usr/bin/open", file.toString()).createProcess()
        else -> java.awt.Desktop.getDesktop().open(file.toFile())
      }
    }
  }
}

/** The body of the window: the title, the notes, the bar, the lines, the facts and the foot. */
@Composable
internal fun UpdateBody(view: UpdateView, state: UpdateState, actions: UpdateWindowActions, measured: (Int) -> Unit = {}) {
  val blue = shadeColor(J3Palette.blue)
  val dim = shadeColor(J3Palette.dim)
  // As high as it needs, whatever the window is now: the window follows ([J3UpdateWindow.fit]).
  Column(Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true).onSizeChanged { measured(it.height) }.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    // The design system's dialog title: 600, 16 on 22.
    Text(view.title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp, modifier = Modifier.semantics { heading() })
    view.notes?.let { (text, cut) ->
      val shape = RoundedCornerShape(6.dp)
      // At most 12 lines of the notes' text, and a scroll for the rest.
      Box(
        Modifier.fillMaxWidth().heightIn(max = (12 * 18 + 16).dp).border(1.dp, shadeColor(J3Palette.line), shape).background(shadeColor(J3Palette.panel), shape)
          .verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
      ) {
        j3.ui.chat.MarkdownMessage(text, onLink = { url -> if (notesLinkOpens(url)) BrowserUtil.browse(url) })
      }
      if (cut) Row {
        Text(SHOW_ALL, color = blue, fontSize = 12.sp, modifier = Modifier.clickable(role = Role.Button) { actions.showAll(pageOf(state)) })
        Text(" · $NOTES_CUT", color = dim, fontSize = 12.sp)
      }
    }
    view.meter?.let { (what, how) ->
      Row(Modifier.fillMaxWidth()) {
        Text(what, fontSize = 12.sp)
        Box(Modifier.weight(1f))
        Text(how, fontSize = 12.sp)
      }
    }
    view.bar?.let { done ->
      Box(Modifier.fillMaxWidth().height(4.dp).background(shadeColor(J3Palette.line), RoundedCornerShape(2.dp))) {
        Box(Modifier.fillMaxWidth(done).height(4.dp).background(shadeColor(J3Palette.accent), RoundedCornerShape(2.dp)))
      }
    }
    for (line in view.lines) UpdateLine(line)
    view.settingsLink?.let { Text(it, color = blue, fontSize = 12.sp, modifier = Modifier.clickable(role = Role.Button, onClick = actions.settings)) }
    if (view.facts.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
      for (fact in view.facts) Row(Modifier.semantics(mergeDescendants = true) { contentDescription = "${fact.label}: ${fact.value}" }) {
        Text(fact.label, color = dim, fontSize = 12.sp, modifier = Modifier.width(90.dp))
        val link = fact.link
        val code = fact.code?.takeIf { fact.value.startsWith(it) }
        val mono = org.jetbrains.jewel.foundation.theme.JewelTheme.editorTextStyle.fontFamily
        if (link == null && code != null) Text(
          // A file name in the editor's family, the rest of the value as the others.
          androidx.compose.ui.text.buildAnnotatedString {
            withStyle(androidx.compose.ui.text.SpanStyle(fontFamily = mono)) { append(code) }
            append(fact.value.removePrefix(code))
          },
          fontSize = 12.sp,
        )
        else if (link == null) Text(fact.value, fontSize = 12.sp)
        else Text(fact.value, color = blue, fontSize = 12.sp, modifier = Modifier.clickable(role = Role.Button) { if (notesLinkOpens(link)) BrowserUtil.browse(link) })
      }
    }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      view.left?.let { Text(it, color = blue, fontSize = 12.sp, modifier = Modifier.clickable(role = Role.Button) { actions.left(state) }) }
      Box(Modifier.weight(1f))
      for (button in view.buttons) {
        if (button == view.primary) DefaultButton(onClick = { actions.press(button, state) }) { Text(button) }
        else OutlinedButton(onClick = { actions.press(button, state) }) { Text(button) }
      }
    }
  }
}

/** A line: a tick in green, a cross in red, amber or dim words; a screen reader hears `Passed: …` or `Failed: …`. */
@Composable
private fun UpdateLine(line: Pair<String, Tone>) {
  val (text, tone) = line
  Row(Modifier.semantics(mergeDescendants = true) { contentDescription = lineSaid(line) }, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    when (tone) {
      Tone.PASSED -> Text("✓", color = shadeColor(J3Palette.green), fontSize = 12.sp)
      Tone.FAILED -> Text("✕", color = shadeColor(J3Palette.red), fontSize = 12.sp)
      Tone.AMBER -> Text("⚠", color = shadeColor(J3Palette.amber), fontSize = 12.sp)
      else -> {}
    }
    val color = when (tone) {
      Tone.DIM -> shadeColor(J3Palette.dim)
      else -> org.jetbrains.jewel.foundation.theme.JewelTheme.globalColors.text.normal
    }
    Text(text, color = color, fontSize = 12.sp)
  }
}
