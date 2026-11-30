package j3.settings

import com.intellij.ide.actions.RevealFileAction
import com.intellij.ide.actions.ShowSettingsUtilImpl
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurableGroup
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.options.ex.ConfigurableWrapper
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.ui.CollectionComboBoxModel
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import j3.J3Paths
import j3.agents.AgentDefinitions
import j3.sessions.ThreadSessions
import j3.workspace.J3Workspace
import javax.swing.JComponent
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/**
 * A page of j3's settings over a [PageModel]. [build] makes the page and [show] puts what the model holds into it.
 * [problem] says why the page cannot be applied as it is.
 */
internal abstract class J3Page<T>(private val page: SettingsPage, read: () -> T, write: (T) -> Unit) : SearchableConfigurable {
  protected val service: J3SettingsService = J3SettingsService.getInstance()
  // No change is taken before the settings were read: it would be a change to the defaults.
  protected val model = PageModel(read, { J3SettingsService.getInstance().isLoaded }, write)

  /** The page is open. Only used on the UI thread. */
  private var open = false

  /** [show] is filling the page: what changes then is not the user's doing. */
  protected var showing = false
    private set

  override fun getId(): String = page.id

  override fun getDisplayName(): String = page.title

  protected abstract fun build(): JComponent

  protected abstract fun show()

  protected open fun problem(): String? = null

  /** Puts what the model holds into the page again. */
  protected fun refill() {
    if (open) fill()
  }

  private fun fill() {
    showing = true
    try {
      show()
    }
    finally {
      showing = false
    }
  }

  override fun createComponent(): JComponent {
    val component = build()
    if (!open) {
      open = true
      // The file may be read after the page opened. The page then shows what was read, and can be changed from then on.
      if (!service.isLoaded) {
        com.intellij.util.ui.UIUtil.setEnabledRecursively(component, false)
        service.whenLoaded {
          if (open) {
            com.intellij.util.ui.UIUtil.setEnabledRecursively(component, true)
            model.follow()
            fill()
          }
        }
      }
    }
    fill()
    return component
  }

  override fun isModified(): Boolean = model.isModified

  override fun apply() {
    problem()?.let { throw ConfigurationException(it) }
    model.apply()
  }

  override fun reset() {
    model.reset()
    if (open) fill()
  }

  override fun disposeUIResources() {
    open = false
  }
}

private fun <T> ComboBox<Choice<T>>.offer(choices: List<Choice<T>>, chosen: T) {
  model = CollectionComboBoxModel(choices, choices.firstOrNull { it.value == chosen } ?: choices.first())
}

@Suppress("UNCHECKED_CAST")
private fun <T> ComboBox<Choice<T>>.chosen(): T = (selectedItem as Choice<T>).value

/** The page "General": what a new thread starts with. */
internal class J3GeneralConfigurable : J3Page<NewThreadDefaults>(
  SettingsPage.GENERAL, { J3SettingsService.getInstance().values.value.defaults },
  { defaults -> J3SettingsService.getInstance().change { it.copy(defaults = defaults) } },
) {
  private val agent = j3.ui.J3ComboBox<Choice<String?>>()
  private val modelId = j3.ui.J3ComboBox<Choice<String?>>()
  private val effort = j3.ui.J3ComboBox<Choice<String?>>()
  private val mode = j3.ui.J3ComboBox<Choice<j3.permissions.PermissionMode>>()
  private val worktree = j3.ui.J3ComboBox<Choice<Boolean?>>()
  private val note = JBLabel()

  /** "Selection in a file goes with the next message": a setting of its own beside the defaults of a new thread. */
  private val selection = com.intellij.ui.components.JBCheckBox(SELECTION_SETTING)
  private val selectionModel = PageModel(
    { J3SettingsService.getInstance().values.value.selectionWithMessage }, { J3SettingsService.getInstance().isLoaded },
  ) { on -> J3SettingsService.getInstance().change { it.copy(selectionWithMessage = on) } }

  override fun isModified(): Boolean = super.isModified() || selectionModel.isModified

  override fun apply() {
    super.apply()
    selectionModel.apply()
  }

  override fun reset() {
    selectionModel.reset()
    super.reset()
  }

  private fun modesOf(agentId: String?) = agentId?.let { AgentDefinitions.byId(it)?.modes }

  private var wired = false

  override fun build(): JComponent {
    // Once: the page can be built again, and its lists are the same ones.
    if (!wired) wire()
    return panel {
      group("New threads start with") {
        row("Agent:") { cell(agent).align(AlignX.FILL) }
        row("Model:") { cell(modelId).align(AlignX.FILL) }
        row("Effort:") { cell(effort).align(AlignX.FILL) }
        row("Permission mode:") { cell(mode).align(AlignX.FILL) }
        row("Works in:") { cell(worktree).align(AlignX.FILL) }
        row { cell(note) }
      }
      group("Composer") {
        row { cell(selection) }
      }
    }
  }

  private fun wire() {
    wired = true
    agent.addActionListener { if (!showing) change { withAgent(it, agent.chosen(), modesOf(agent.chosen())) } }
    modelId.addActionListener { if (!showing) change { it.copy(modelId = modelId.chosen()) } }
    effort.addActionListener { if (!showing) change { it.copy(effortId = effort.chosen()) } }
    mode.addActionListener { if (!showing) change { it.copy(permissionMode = mode.chosen()) } }
    worktree.addActionListener { if (!showing) change { it.copy(worktree = worktree.chosen()) } }
    selection.addActionListener { if (!showing) selectionModel.edited = selection.isSelected }
  }

  private fun change(how: (NewThreadDefaults) -> NewThreadDefaults) {
    model.edited = how(model.edited)
    // Another agent has other models and modes. After this event: the list that sent it is not changed under it.
    javax.swing.SwingUtilities.invokeLater { refill() }
  }

  override fun show() {
    val defaults = model.edited
    // What is stored, unless the user changed it on the page.
    selectionModel.follow()
    selection.isSelected = selectionModel.edited
    // The threads j3 has in memory. Not made here: making the store reads the disk, and this is the UI thread.
    val threads = com.intellij.openapi.application.ApplicationManager.getApplication().getServiceIfCreated(ThreadSessions::class.java)?.store?.list().orEmpty()
    agent.offer(agentChoices(AgentDefinitions.all().map { it.id to it.name }, defaults.agentId), defaults.agentId)
    modelId.offer(usedChoices(threads, defaults.agentId, defaults.modelId) { it.modelId }, defaults.modelId)
    effort.offer(usedChoices(threads, defaults.agentId, defaults.effortId) { it.effortId }, defaults.effortId)
    mode.offer(modeChoices(modesOf(defaults.agentId), defaults.permissionMode), defaults.permissionMode)
    worktree.offer(WORKTREE_CHOICES, defaults.worktree)
    modelId.isEnabled = defaults.agentId != null
    effort.isEnabled = defaults.agentId != null
    note.text = if (defaults.agentId == null) "<html>A model and an effort go with one agent: choose the agent first.<br>A mode the thread's agent does not have gives Supervised.</html>"
                else "<html>j3 lists the models and efforts that threads of this agent used.<br>Every other one is chosen in a thread.</html>"
    note.foreground = com.intellij.util.ui.NamedColorUtil.getInactiveTextColor()
  }
}

/** The page "Worktrees": where they are made, and which are removed without a question. */
internal class J3WorktreesConfigurable(private val project: Project? = null) : J3Page<WorktreeSettings>(
  SettingsPage.WORKTREES, { J3SettingsService.getInstance().values.value.worktrees },
  { worktrees -> J3SettingsService.getInstance().change { it.copy(worktrees = worktrees) } },
) {
  private val root = TextFieldWithBrowseButton()
  private val note = JBLabel()
  private val settled = JBCheckBox("Remove the worktree of a settled thread when nothing in it would be lost")
  private val deleted = JBCheckBox("Remove the worktree of a deleted thread when nothing in it would be lost")

  private var wired = false

  private fun wire() {
    wired = true
    root.addBrowseFolderListener(project, FileChooserDescriptorFactory.createSingleFolderDescriptor().withTitle("Folder for Worktrees"))
    root.textField.document.addDocumentListener(object : DocumentListener {
      override fun insertUpdate(e: DocumentEvent) = typed()
      override fun removeUpdate(e: DocumentEvent) = typed()
      override fun changedUpdate(e: DocumentEvent) = typed()
    })
    settled.addActionListener { if (!showing) model.edited = model.edited.copy(cleanSettled = settled.isSelected) }
    deleted.addActionListener { if (!showing) model.edited = model.edited.copy(cleanDeleted = deleted.isSelected) }
  }

  override fun build(): JComponent {
    if (!wired) wire()
    note.foreground = com.intellij.util.ui.NamedColorUtil.getInactiveTextColor()
    return panel {
      group("Where worktrees are made") {
        row("Folder:") { cell(root).align(AlignX.FILL) }
        row { cell(note) }
      }
      group("Clean-up") {
        row { cell(settled) }
        row { cell(deleted) }
        row {
          comment("A worktree is removed only when j3 made it for a thread, nothing in it is uncommitted or untracked, and no commit exists only there. Its branch is kept. Files that git ignores in it, such as build output or a local .env, are deleted with it. j3 looks again just before it removes a worktree. It cannot stop another program that changes the folder at that moment.", 80)
        }
        row {
          button("Clean Up Worktrees…") { j3.worktrees.WorktreeCleanupService.getInstance().byHand(project) }
            .comment("Shows which worktrees of settled and deleted threads can be removed, and which stay and why. Nothing is removed before you say so.", 80)
        }
      }
    }
  }

  private fun typed() {
    note.text = rootNote(root.text)
    // A text that is no path is not kept: the page then cannot be applied.
    if (!showing && rootProblem(root.text) == null) model.edited = model.edited.copy(root = rootSetting(root.text))
  }

  override fun problem(): String? = rootProblem(root.text)

  override fun isModified(): Boolean = super.isModified() || rootProblem(root.text) != null

  override fun show() {
    root.text = model.edited.root.orEmpty()
    note.text = rootNote(root.text)
    settled.isSelected = model.edited.cleanSettled
    deleted.isSelected = model.edited.cleanDeleted
  }
}

/** The page "About": the version, what j3 is built on, and where its data is. */
internal class J3AboutConfigurable(private val project: Project? = null) : SearchableConfigurable {
  override fun getId(): String = SettingsPage.ABOUT.id

  override fun getDisplayName(): String = SettingsPage.ABOUT.title

  override fun createComponent(): JComponent {
    val info = ApplicationInfo.getInstance()
    val home = J3Paths.home()
    return panel {
      group("j3") {
        for ((name, text) in aboutLines(info.fullVersion, buildShown(info.build.asString()), home.toString())) {
          row("$name:") { text(text, 70) }
        }
        row {
          button("Show Data Folder") { RevealFileAction.openDirectory(home) }
          button("Licences…") { com.intellij.ide.actions.AboutAction.perform(project) }
          button("Show Welcome Page") { j3.welcome.WelcomeService.getInstance().forced.value = true }
            .comment("It shows in the middle of the window when no thread is open.")
        }
      }
    }
  }

  override fun isModified(): Boolean = false

  override fun apply() {}
}

/** The pages of j3's settings window, in the order of [SettingsPage]. A platform page that is not there is left out. */
internal fun j3SettingsPages(project: Project): List<Configurable> {
  // The platform's own page, as the platform declares it: under another name its key list stays empty. Taken from
  // its declaration: the tree of all the platform's pages is not built for two of them.
  fun platformPage(page: SettingsPage): Configurable? =
    Configurable.APPLICATION_CONFIGURABLE.extensionList.firstOrNull { it.id == page.id }?.let { ConfigurableWrapper.wrapConfigurable(it) }
  return SettingsPage.entries.mapNotNull { page ->
    when (page) {
      SettingsPage.GENERAL -> J3GeneralConfigurable()
      SettingsPage.AGENTS -> J3AgentsConfigurable(
        dropped = { J3SettingsService.getInstance().values.value.droppedAgentCount },
        // Closed for good, and at once: a warning is no setting that waits for Apply.
        dismissed = { J3SettingsService.getInstance().change { it.copy(droppedAgentCount = 0) } },
      )
      SettingsPage.WORKTREES -> J3WorktreesConfigurable(project)
      SettingsPage.NOTIFICATIONS -> J3SettingsConfigurable()
      SettingsPage.KEYS, SettingsPage.APPEARANCE -> platformPage(page)
      SettingsPage.ABOUT -> J3AboutConfigurable(project)
    }
  }
}

/** Opens j3's settings on [page]. */
internal fun showJ3Settings(project: Project, page: SettingsPage) {
  (com.intellij.openapi.options.ShowSettingsUtil.getInstance() as ShowSettingsUtilImpl).showSettingsDialogLazily(project, null) { pageIn(it, page) }
}

/** j3's pages as the one group of the settings window: the window lists these and nothing else. */
internal class J3SettingsGroup(private val pages: List<Configurable>) : ConfigurableGroup {
  override fun getDisplayName(): String = "j3"
  override fun getConfigurables(): Array<Configurable> = pages.toTypedArray()
}

/** The page [page] among the pages of a settings window. */
internal fun pageIn(groups: List<ConfigurableGroup>, page: SettingsPage): Configurable? =
  groups.flatMap { it.configurables.asList() }.firstOrNull { (it as? SearchableConfigurable)?.id == page.id }

/**
 * Shows the settings. In the j3 window the settings are j3's own pages and nothing else, whoever asks for them:
 * the key, the menu of the application, or a link of the platform to one of its pages. The same when no project is
 * open: the window that is shown then asks for the settings of no project. Any other project gets the settings of
 * the platform, and so does its window when it asks for the settings of new projects.
 */
internal class J3ShowSettingsUtil : ShowSettingsUtilImpl() {
  private fun groupsOf(project: Project?): List<ConfigurableGroup> =
    listOf(J3SettingsGroup(j3SettingsPages(project ?: com.intellij.openapi.project.ProjectManager.getInstance().defaultProject)))

  private fun isJ3s(project: Project?): Boolean {
    // The window the request comes from: the one that had the focus last. The welcome window has no project.
    val front = com.intellij.openapi.wm.IdeFocusManager.getGlobalInstance().lastFocusedFrame?.project
    val ordinaryInFront = front != null && !front.isDisposed && !front.isDefault && !J3Workspace.isWorkspace(front)
    return showsJ3Settings(project == null, project?.isDefault == true, project != null && J3Workspace.isWorkspace(project), ordinaryInFront)
  }

  override fun doShow(project: Project?, groups: () -> List<ConfigurableGroup>, toSelect: (List<ConfigurableGroup>) -> Configurable?, filter: String?) {
    if (!isJ3s(project)) return super.doShow(project, groups, toSelect, filter)
    // A link of the platform to a page that is not j3's finds none: the window then opens on its first page.
    super.doShow(project, { groupsOf(project) }, { groups -> try { toSelect(groups) } catch (_: IllegalStateException) { null } }, filter)
  }

  override suspend fun showSettingsDialog(project: Project, groups: List<ConfigurableGroup>) {
    super.showSettingsDialog(project, if (isJ3s(project)) groupsOf(project) else groups)
  }
}
