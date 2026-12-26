package j3.ui.panel

import com.intellij.ide.impl.ProjectUtil
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.wm.WindowManager
import com.intellij.util.ui.JBUI
import j3.agents.AgentDefinitions
import j3.agents.ownTerminal
import j3.sessions.HandOver
import j3.sessions.ThreadSessions
import j3.sessions.VisitLink
import j3.sessions.VisitStart
import j3.threads.TerminalVisit
import j3.ui.chat.SwitchDialogSize
import j3.ui.chat.ThreadFiles
import j3.ui.chat.VisitDialog
import j3.ui.chat.refusalWords
import j3.ui.chat.visitWord
import j3.ui.windows.J3Window
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Takes a thread to the terminal program of its agent and back, on the user's word (#30): the question, the terminal, and its end. */
@Service(Service.Level.PROJECT)
class TerminalVisitStarter(private val project: Project, private val scope: CoroutineScope) {
  /** `Continue in Terminal`: asks once for each thread, then closes the agent of j3 and opens the terminal. */
  fun go(threadId: String) {
    scope.launch(Dispatchers.EDT) {
      val sessions = ThreadSessions.getInstance()
      val thread = sessions.store.get(threadId) ?: return@launch
      val name = AgentDefinitions.byId(thread.agentId)?.name ?: thread.agentId
      if (!thread.terminalAsked) {
        val window = WindowManager.getInstance().getFrame(project)
        val narrow = window != null && window.width <= JBUI.scale(SwitchDialogSize.narrowWindow)
        if (!VisitDialog(project, thread.agentId, name, narrow).showAndGet()) return@launch
      }
      val result = withContext(Dispatchers.IO) {
        if (!thread.terminalAsked) sessions.store.update(threadId) { it.copy(terminalAsked = true) }
        sessions.getOrNull(threadId)?.handOver { visit, folder -> start(threadId, name, visit, folder) }
      }
      when (result) {
        HandOver.InTerminal -> {
          front(project, threadId)
        }
        // It changed since the menu was open.
        is HandOver.Refused -> project.service<j3.ui.ThreadsController>().sayBar(refusalWords(result.why, name))
        // The line over the box says the others.
        HandOver.NotClosed, is HandOver.NotStarted, HandOver.Ended, null -> {}
      }
    }
  }

  private suspend fun start(threadId: String, name: String, visit: TerminalVisit, folder: String): VisitStart {
    val program = ownTerminal(visit.agentId, visit.sessionId) ?: return VisitStart(null)
    // The line over the box offered `End and return` meanwhile, or a Stop came. It is asked again right before the launch.
    val stopped = { VisitLink.shared.launchOver(threadId) }
    if (stopped()) return VisitStart(null)
    val started = CompletableDeferred<String?>()
    val ended = CompletableDeferred<Int?>()
    val title = ThreadSessions.getInstance().store.get(threadId)?.title.orEmpty()
    project.service<ThreadTerminals>().runOwnProgram(threadId, visitWord("tab.name", name, title), folder, program, stopped, { started.complete(it) }, { ended.complete(it) })
    started.await()?.let { return VisitStart(null, it) }
    if (stopped()) end(threadId)
    return VisitStart(ended)
  }

  /** `Show terminal`. The terminal is in the window in which it was opened: that one comes to the front. */
  fun show(threadId: String) {
    scope.launch(Dispatchers.EDT) {
      val open = ProjectManager.getInstance().openProjects.filter { !it.isDisposed }
      val there = windowToShow(open, { it.serviceIfCreated<ThreadTerminals>()?.runsOwnProgram(threadId) == true }, { it.serviceIfCreated<ThreadTerminals>()?.hasOwnProgram(threadId) == true }) ?: project
      if (there != project) ProjectUtil.focusProjectWindow(there, true)
      front(there, threadId)
    }
  }

  /** The Terminal window shows the terminals of the thread in front: so the thread comes first. On the UI thread. */
  private fun front(window: Project, threadId: String) {
    FileEditorManager.getInstance(window).openFile(window.service<ThreadFiles>().file(threadId), true)
    window.service<ThreadPanelController>().showWindow(J3Window.TERMINAL)
    window.service<ThreadTerminals>().showOwnProgram(threadId)
  }

  /** `End and return`: the program ends with its terminal, and its end is the way back. */
  fun end(threadId: String) {
    // The program may not be there yet: its start asks for this.
    VisitLink.shared.askEnd(threadId)
    for (open in ProjectManager.getInstance().openProjects) if (!open.isDisposed) open.serviceIfCreated<ThreadTerminals>()?.closeOwnProgram(threadId)
  }
}
