package j3.ui.chat

import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.diff.util.FileEditorBase
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import j3.agents.AgentDefinitions
import j3.sessions.ThreadSessions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import javax.swing.JComponent

/** Shows a thread's chat in an editor tab. */
internal class ThreadEditor(project: Project, private val threadFile: ThreadVirtualFile) : FileEditorBase() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val component: JComponent
  private val model: ChatViewModel

  init {
    val sessions = ThreadSessions.getInstance()
    val thread = sessions.store.get(threadFile.threadId)
    val agent = AgentDefinitions.orMissing(thread?.agentId ?: "")
    model = ChatViewModel(threadFile.threadId, sessions.store, sessions.get(threadFile.threadId), agent.name, agent.modes, scope, sessions.comments,
                              agentNames = AgentDefinitions.all().map { it.name }, agents = AgentDefinitions.all(), allAgents = AgentDefinitions::all, agentsChanged = AgentDefinitions.revision,
                              // The switcher's own list, kept by the thread list's controller: no file system here.
                              projects = { project.service<j3.ui.ThreadsController>().projectChoices() },
                              projectChanged = { project.service<j3.projects.RootAttacher>().sync() },
                              firstSteps = project.service<j3.ui.ThreadsController>().firstSteps,
                              cloneTabs = project.service<j3.ui.ThreadsController>().cloneTabs, known = sessions.knownModels, checks = sessions.modelChecks,
                              // The scan that Details makes for "Agent setup": names and descriptions of the skills only.
                              readSkills = { agentId, folder -> j3.setup.readSetupSkills(agentId, folder) },
                              runTerminal = project.service<j3.ui.panel.ThreadPanelController>().runTerminal,
                              uncommitted = { folder -> j3.git.hasUncommitted(folder) },
                              confirmStop = { question -> j3.sessions.askToStop(project, question) },
                              askSwitch = SwitchAsker { asking, key -> askSwitch(project, asking, key) },
                              versions = ThreadVersions.ofApp())
    component = chatPanel(model, project, threadFile.threadId)
  }

  /** For the dev commands: a press of Send in the box of this tab with [text] in it. */
  internal suspend fun sendForDev(text: String): Boolean = model.sendFromBox(text)

  /** For the dev commands: the lines over the box of this tab about its agent, and the presses in the one about its version. */
  internal val stateForDev: ChatState get() = model.state.value
  internal suspend fun answerForDev(set: j3.threads.QuestionSet, answers: List<j3.threads.QuestionAnswer>?): Boolean = model.answerQuestions(set, answers)
  internal fun continueForDev() = model.continueAgent()
  internal suspend fun issueForDev(id: String, action: j3.talk.IssueCardAction) = model.pressIssue(id, action)
  internal suspend fun boardForDev(board: j3.talk.GitHubBoardOption?) = model.pickBoard(board)
  internal val versionLineForDev: VersionLine? get() = model.versionLine.value
  internal fun versionActionForDev(link: VersionLink) = model.versionLine.value?.let { model.versionAction(link, it) }
  internal fun hideVersionForDev() = model.versionLine.value?.let(model::hideVersion)

  /** For the dev commands: the presses of a card "Run this yourself" of this tab, as the card makes them. */
  internal fun runYourselfForDev(key: String) = model.runYourself(key)
  internal fun sendRunResultForDev(key: String, run: Int): Boolean = model.sendRunResult(key, run)
  internal fun removeQueuedForDev(id: String) = model.removeQueued(id)
  internal fun dismissRunForDev(key: String) = model.dismissRun(key)

  /** For the dev commands: a pick of the model [id] and a choice of the agent [id] in the picker of this tab, as a click makes them. */
  internal fun selectModelForDev(id: String) = model.selectModel(id)
  internal fun setAgentForDev(id: String) = model.setAgent(id)

  override fun getComponent(): JComponent = component
  override fun getPreferredFocusedComponent(): JComponent = component
  override fun getName(): String = "Thread"
  override fun getFile(): VirtualFile = threadFile

  override fun dispose() {
    // Before the view stops listening: a clone that ends after this starts nothing for this tab.
    model.closed()
    scope.cancel()
    super.dispose()
  }
}

internal class ThreadEditorProvider : FileEditorProvider, DumbAware {
  // Not for a thread that is being deleted: its tab would make a session that outlives the thread.
  override fun accept(project: Project, file: VirtualFile): Boolean = file is ThreadVirtualFile && !ThreadSessions.getInstance().isDeleting(file.threadId)
  override fun acceptRequiresReadAction(): Boolean = false
  override fun createEditor(project: Project, file: VirtualFile): FileEditor = ThreadEditor(project, file as ThreadVirtualFile)
  override fun getEditorTypeId(): String = "J3ThreadEditor"
  override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR
}
