package j3.nav

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.awt.RelativePoint
import j3.code.IndexPhase
import j3.code.IndexStatus
import j3.code.capMark
import j3.code.ui.capNoticeContent
import j3.code.ui.indexBar
import j3.code.ui.indexBarContent
import j3.code.ui.indexHoverContent
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing.space
import j3.ui.kit.StatusSurface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.awt.BorderLayout
import java.awt.Point
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.Timer
import kotlin.coroutines.CoroutineContext

/** What the index line last said, in kinds and counts: for a dev command. */
internal object IndexLineShown {
  @Volatile var last: String = ""
  @Volatile var notices: Int = 0
}

/**
 * The code index in the bottom bar (board `IndexStatus`), for the root of the file in front: while the root is read
 * for the first time, how far the reading is, in [slot]; nothing once it is read, and a quiet mark when it stopped
 * at the cap. The pointer over [crumbs] says what is indexed. The first time a root stops at the cap a notice says
 * so, once for the root. Everything here is on the UI thread; the index is only asked what it holds.
 */
internal class IndexLine(private val project: Project, private val crumbs: JComponent, private val slot: JPanel) {
  private var file: VirtualFile? = null
  private var shown: Any? = null
  private var hover: JBPopup? = null
  @Volatile private var shownRoot: String? = null

  private fun status(): IndexStatus? = file?.let { project.getServiceIfCreated(CodeNav::class.java)?.engine?.status(it.path) }

  fun start(scope: CoroutineScope, ui: CoroutineContext, front: () -> VirtualFile?) {
    // A capped index may never report a new value. Rebuild its measured line when Swing changes the theme or font.
    slot.addPropertyChangeListener("UI") {
      scope.launch(ui) {
        if (shown != null) {
          show(front()?.takeIf { it.isInLocalFileSystem && !it.isDirectory }, refresh = true)
        }
      }
    }
    val nav = CodeNav.of(project)
    // Only what is said of the root of the file in front, and one look for all that came together.
    val waiting = java.util.concurrent.atomic.AtomicBoolean()
    val off = nav.index.onChange { changed ->
      if (changed == shownRoot && waiting.compareAndSet(false, true)) scope.launch(ui) {
        waiting.set(false)
        show(front()?.takeIf { it.isInLocalFileSystem && !it.isDirectory })
      }
    }
    // A root that is no longer the folder that was attached says so at once.
    val offMoved = nav.onMoved { moved ->
      if (moved == shownRoot) scope.launch(ui) { show(front()?.takeIf { it.isInLocalFileSystem && !it.isDirectory }) }
    }
    scope.coroutineContext[kotlinx.coroutines.Job]?.invokeOnCompletion { off(); offMoved() }
    // The plugins' reading of files begins and ends: said in front of their files.
    project.messageBus.connect(scope).subscribe(com.intellij.openapi.project.DumbService.DUMB_MODE, object : com.intellij.openapi.project.DumbService.DumbModeListener {
      override fun enteredDumbMode() { scope.launch(ui) { show(front()?.takeIf { it.isInLocalFileSystem && !it.isDirectory }) } }
      override fun exitDumbMode() { scope.launch(ui) { show(front()?.takeIf { it.isInLocalFileSystem && !it.isDirectory }) } }
    })
    crumbs.addMouseListener(object : MouseAdapter() {
      override fun mouseEntered(e: MouseEvent) {
        val content = status()?.takeIf { it.phase == IndexPhase.READY }?.let { indexHoverContent(it, appLook()) } ?: return
        hover?.cancel()
        hover = JBPopupFactory.getInstance().createComponentPopupBuilder(content, null).setRequestFocus(false).setFocusable(false).setShowBorder(false).setShowShadow(false).createPopup().also {
          it.show(RelativePoint(crumbs, Point(0, -content.preferredSize.height - space(KitSpace.s1_5))))
        }
      }

      override fun mouseExited(e: MouseEvent) {
        hover?.cancel()
        hover = null
      }
    })
  }

  /** Shows what is to be said of the root of [front], a file on disk, or nothing. */
  fun show(front: VirtualFile?, refresh: Boolean = false) {
    file = front
    val status = status()
    shownRoot = status?.root
    // Another folder at the root's path: nothing of it is read, and that is all there is to say of it.
    val moved = status?.root?.takeIf { CodeNav.of(project).moved(it) }?.let { j3.code.rootMovedLine(it) }
      // A file of Java, Kotlin or Python: what the IDE's plugins are doing, or that no JDK was found (board `IndexStatus`, 5).
      ?: front?.let { pluginBarLine(project, it.name) }
    val bar = if (moved != null) null else status?.let { indexBar(it) }
    val mark = if (moved != null) null else status?.let { capMark(it) }
    val now: Any? = moved ?: bar ?: mark
    if (refresh || now != shown) {
      shown = now
      slot.removeAll()
      val content = if (bar != null && status != null) indexBarContent(status, appLook())
                    else (moved ?: mark)?.let { message -> StatusSurface().label().apply { text = message } }
      if (content != null) slot.add(content, BorderLayout.CENTER)
      slot.revalidate()
      slot.repaint()
      IndexLineShown.last = when {
        moved != null && front != null && j3.code.pluginLanguage(front.name) -> "plugin '$moved'"
        moved != null -> "moved"
        bar != null -> "bar percent=${bar.percent} warn=${bar.warn}"
        mark != null -> "mark"
        else -> ""
      }
    }
    // Once for a root, when its reading stopped at the cap.
    if (moved == null && status != null && status.capped && status.phase == IndexPhase.READY && CodeNav.of(project).index.capNoticeDue(status.root)) {
      IndexLineShown.notices++
      val content = capNoticeContent(status, appLook())
      val popup = JBPopupFactory.getInstance().createComponentPopupBuilder(content, null).setRequestFocus(false).setFocusable(false).setShowBorder(false).setCancelOnClickOutside(true).createPopup()
      popup.show(RelativePoint(crumbs, Point(0, -content.preferredSize.height - space(KitSpace.s2))))
      Timer(NOTICE_MS) { popup.cancel() }.apply { isRepeats = false }.start()
    }
  }

  private companion object {
    const val NOTICE_MS = 10_000
  }
}

/**
 * What the bottom bar says in front of a file of Java, Kotlin or Python: `Reading Java sources · 38%` while the
 * platform reads files, the line of a missing JDK for Java and Kotlin, else nothing. Reads what is kept in memory.
 */
internal fun pluginBarLine(project: Project, fileName: String): String? {
  val lang = j3.code.langOf(fileName)?.takeIf { it in j3.code.PLUGIN_LANGUAGES } ?: return null
  if (com.intellij.openapi.project.DumbService.isDumb(project)) return readingLine(lang, readingPercent(project))
  val plugins = project.getServiceIfCreated(PluginNav::class.java) ?: return null
  return if (lang != j3.code.Lang.PYTHON && plugins.jdk == JdkState.None) NO_JDK_LINE else null
}
