package j3.settings

import com.intellij.ide.actions.RevealFileAction
import com.intellij.ide.actions.ShowSettingsUtilImpl
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurableGroup
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.options.ex.ConfigurableWrapper
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.CollectionComboBoxModel
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import j3.J3Paths
import j3.form
import j3.permissions.label
import j3.agents.AgentDefinitions
import j3.sessions.ThreadSessions
import j3.ui.kit.KitColor
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import j3.ui.kit.KitSwingType
import j3.ui.kit.settingsCard
import j3.workspace.J3Workspace
import java.awt.BorderLayout
import java.awt.CardLayout
import javax.swing.JPanel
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

/** A head over a group of settings as the design system writes a section label: sentence case, secondary, muted. */
internal fun settingsHead(text: String): JBLabel = JBLabel(text).apply {
  foreground = KitSwing.color(KitColor.InkMuted)
  font = KitSwingType().secondary
}

/** One cell of the board's grid: the label in the soft colour at the left, the select at the right, at least 12 apart. */
private fun settingCell(label: String, control: JComponent): JComponent = javax.swing.JPanel(java.awt.BorderLayout(KitSwing.space(KitSpace.s3), 0)).apply {
  isOpaque = false
  add(JBLabel(label).apply {
    foreground = KitSwing.color(KitColor.Ink)
    labelFor = control
  }, java.awt.BorderLayout.WEST)
  add(control, java.awt.BorderLayout.CENTER)
}

/**
 * "Defaults for a new thread", a tab in the section Agents ([J3AgentsSection]) as the board `Settings`
 * draws it: Mode and the switch "Start in Plan" (board `DefaultMode`), a grid of `Agent and model` | `Effort`, `Works in`; then "When a
 * limit is reached" with its two choices. Under them the composer's own setting, which the board does not draw and
 * which stays reachable here.
 */
internal class J3GeneralConfigurable : J3Page<NewThreadDefaults>(
  SettingsPage.AGENTS, { J3SettingsService.getInstance().values.value.defaults },
  { defaults -> J3SettingsService.getInstance().change { it.copy(defaults = defaults) } },
) {
  private val agentModel = j3.ui.J3ComboBox<Choice<Pair<String?, String?>>>()
  private val effort = j3.ui.J3ComboBox<Choice<String?>>()
  /** Mode as underlined tabs (board `DefaultMode`): Supervised | Auto-accept edits | Auto | Full access. */
  private val mode = j3.ui.J3Tabs { index -> if (!showing) DEFAULT_MODE_TABS.getOrNull(index)?.let { picked -> change { it.copy(permissionMode = picked, permissionModeChosen = true) } } }
  private val worktree = j3.ui.J3ComboBox<Choice<Boolean?>>()
  /** "Start in Plan" as the board's switch, with its line under the label (board `DefaultMode`, section 2). */
  private val start = j3.ui.J3Switch(START_IN_PLAN_SETTING) { on -> if (!showing) change { it.copy(startInPlan = on) } }

  /** "Selection in a file goes with the next message": a setting of its own beside the defaults of a new thread. */
  private val selection = com.intellij.ui.components.JBCheckBox(SELECTION_SETTING)
  private val selectionModel = PageModel(
    { J3SettingsService.getInstance().values.value.selectionWithMessage }, { J3SettingsService.getInstance().isLoaded },
  ) { on -> J3SettingsService.getInstance().change { it.copy(selectionWithMessage = on) } }

  /** "When a limit is reached": Pause and ask, or Resume at reset. Its own setting, stored with the page. */
  private val limitButtons = OnLimit.entries.associateWith { com.intellij.ui.components.JBRadioButton(it.label) }
  private val limitModel = PageModel(
    { J3SettingsService.getInstance().values.value.onLimit }, { J3SettingsService.getInstance().isLoaded },
  ) { choice -> J3SettingsService.getInstance().change { it.copy(onLimit = choice) } }

  /** The names the model picker gives the models, as each agent listed them last. Read off the UI thread when the page opens. */
  @Volatile private var modelNames: Map<String, Map<String, String>> = emptyMap()

  override fun isModified(): Boolean = super.isModified() || selectionModel.isModified || limitModel.isModified

  override fun apply() {
    super.apply()
    selectionModel.apply()
    limitModel.apply()
  }

  override fun reset() {
    selectionModel.reset()
    limitModel.reset()
    super.reset()
  }

  private fun modesOf(agentId: String?) = agentId?.let { AgentDefinitions.byId(it)?.modes }

  private var wired = false

  override fun build(): JComponent {
    // Once: the page can be built again, and its lists are the same ones.
    if (!wired) wire()
    val gap = KitSwing.space(KitSpace.s3)
    val columns = java.awt.GridLayout(0, 2, KitSwing.space(KitSpace.s6), gap)
    val grid = object : javax.swing.JPanel(columns) {
      override fun setBounds(x: Int, y: Int, width: Int, height: Int) {
        super.setBounds(x, y, width, height)
        val count = if (width < KitSwing.space(KitSwingType().sizes.controlH * 20)) 1 else 2
        if (columns.columns != count) {
          columns.columns = count
          revalidate()
        }
      }
    }.apply {
      isOpaque = false
      add(settingCell(AGENT_AND_MODEL, agentModel))
      add(settingCell("Effort", effort))
      add(settingCell(WORKS_IN, worktree))
    }
    // The board's row: the label and its line under it at the left, the switch at the right.
    val startRow = javax.swing.JPanel(java.awt.BorderLayout(KitSwing.space(KitSpace.s3), 0)).apply {
      isOpaque = false
      add(javax.swing.JPanel(com.intellij.ui.components.panels.VerticalLayout(0)).apply {
        isOpaque = false
        add(com.intellij.ui.components.JBLabel(START_IN_PLAN_SETTING).apply { labelFor = start })
        add(settingsHead(START_IN_PLAN_NOTE))
      }, java.awt.BorderLayout.CENTER)
      add(javax.swing.JPanel(java.awt.GridBagLayout()).apply { isOpaque = false; add(start) }, java.awt.BorderLayout.EAST)
    }
    // Mode over the whole width: its four tabs, and the line under them.
    val modeRow = javax.swing.JPanel(com.intellij.ui.components.panels.VerticalLayout(KitSwing.space(KitSpace.s1))).apply {
      isOpaque = false
      add(com.intellij.ui.components.JBLabel(DEFAULT_MODE_SETTING))
      add(javax.swing.JPanel(java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 0, 0)).apply { isOpaque = false; add(mode) })
      add(settingsHead(DEFAULT_MODE_NOTE))
    }
    return javax.swing.JPanel(com.intellij.ui.components.panels.VerticalLayout(gap)).apply {
      isOpaque = false
      add(settingsHead(NEW_THREADS_HEAD))
      add(modeRow)
      add(startRow)
      add(grid)
      add(settingsHead(LIMIT_SETTING).apply {
        border = com.intellij.util.ui.JBUI.Borders.emptyTop(KitSpace.s2)
        // The palette's entry puts the keyboard on the choice.
        labelFor = limitButtons.values.first()
      })
      val group = javax.swing.ButtonGroup()
      for (button in limitButtons.values) {
        group.add(button)
        add(button)
      }
      add(selection)
    }
  }

  private fun wire() {
    wired = true
    agentModel.addActionListener {
      if (!showing) change { held ->
        val (agentId, modelId) = agentModel.chosen()
        withAgent(held, agentId, modesOf(agentId)).copy(modelId = modelId)
      }
    }
    effort.addActionListener { if (!showing) change { it.copy(effortId = effort.chosen()) } }
    worktree.addActionListener { if (!showing) change { it.copy(worktree = worktree.chosen()) } }
    selection.addActionListener { if (!showing) selectionModel.edited = selection.isSelected }
    for ((choice, button) in limitButtons) button.addActionListener { if (!showing && button.isSelected) limitModel.edited = choice }
    // What each agent listed last, for the names of the models: a small file, read once off the UI thread.
    com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread {
      val names = runCatching {
        val known = j3.agents.KnownModels()
        AgentDefinitions.all().associate { agent -> agent.id to known.of(agent.id, agent.custom?.command)?.models.orEmpty().associate { it.id to it.label } }
      }.getOrDefault(emptyMap())
      modelNames = names
      javax.swing.SwingUtilities.invokeLater { refill() }
    }
  }

  private fun change(how: (NewThreadDefaults) -> NewThreadDefaults) {
    model.edited = how(model.edited)
    // Another agent has other efforts and modes. After this event: the list that sent it is not changed under it.
    javax.swing.SwingUtilities.invokeLater { refill() }
  }

  override fun show() {
    val defaults = model.edited
    // What is stored, unless the user changed it on the page.
    selectionModel.follow()
    selection.isSelected = selectionModel.edited
    limitModel.follow()
    limitButtons[limitModel.edited]?.isSelected = true
    // The threads j3 has in memory. Not made here: making the store reads the disk, and this is the UI thread.
    val threads = com.intellij.openapi.application.ApplicationManager.getApplication().getServiceIfCreated(ThreadSessions::class.java)?.store?.list().orEmpty()
    val names = modelNames
    val pair = defaults.agentId to defaults.modelId.takeIf { defaults.agentId != null }
    agentModel.offer(agentModelChoices(AgentDefinitions.all().map { it.id to it.name }, threads, pair) { agent, model -> names[agent]?.get(model) }, pair)
    effort.offer(usedChoices(threads, defaults.agentId, defaults.effortId) { it.effortId }, defaults.effortId)
    // A mode never chosen is shown as it acts: Auto.
    mode.show(DEFAULT_MODE_TABS.map { j3.ui.TabWord(it.label) }, DEFAULT_MODE_TABS.indexOf(migrated(defaults).permissionMode))
    worktree.offer(WORKTREE_CHOICES, defaults.worktree)
    start.on = startInPlanShown(defaults.startInPlan, modesOf(defaults.agentId))
    start.isEnabled = startInPlanOffered(modesOf(defaults.agentId))
    effort.isEnabled = defaults.agentId != null
  }
}

/**
 * The page "Worktrees" as the board `SignIn` (state 4) draws its top: `Worktree folder` with `Choose…`, `Branch
 * prefix` with what a new thread branch is then called, and the line that both apply to worktrees made from now
 * on; under them which worktrees are removed without a question.
 */
internal class J3WorktreesConfigurable(private val project: Project? = null) : J3Page<WorktreeSettings>(
  SettingsPage.WORKTREES, { J3SettingsService.getInstance().values.value.worktrees },
  { worktrees -> J3SettingsService.getInstance().change { it.copy(worktrees = worktrees) } },
) {
  private val root = com.intellij.ui.components.JBTextField().apply { emptyText.text = worktreeFolderShown(null, j3.userHome(), J3Paths.worktrees().toString()) }
  private val prefix = com.intellij.ui.components.JBTextField(10)
  private val sample = settingsHead("")
  private val note = settingsHead("")
  private val settled = JBCheckBox(CLEAN_SETTLED_SETTING)
  private val deleted = JBCheckBox(CLEAN_DELETED_SETTING)

  private var wired = false

  /** The projects' repositories, read when the page is filled: a worktree folder is never inside one. */
  private var repositories: List<String> = emptyList()

  private fun listen(field: javax.swing.JTextField, typed: () -> Unit) {
    field.document.addDocumentListener(object : DocumentListener {
      override fun insertUpdate(e: DocumentEvent) = typed()
      override fun removeUpdate(e: DocumentEvent) = typed()
      override fun changedUpdate(e: DocumentEvent) = typed()
    })
  }

  private fun wire() {
    wired = true
    root.font = java.awt.Font(java.awt.Font.MONOSPACED, java.awt.Font.PLAIN, KitSwingType().secondary.size)
    prefix.font = root.font
    listen(root, ::typed)
    listen(prefix, ::typedPrefix)
    settled.addActionListener { if (!showing) model.edited = model.edited.copy(cleanSettled = settled.isSelected) }
    deleted.addActionListener { if (!showing) model.edited = model.edited.copy(cleanDeleted = deleted.isSelected) }
  }

  private fun choose() {
    val descriptor = FileChooserDescriptorFactory.createSingleFolderDescriptor().withTitle("Folder for Worktrees")
    val chosen = com.intellij.openapi.fileChooser.FileChooser.chooseFile(descriptor, root, project, null) ?: return
    root.text = j3.shownFullPath(chosen.path)
  }

  override fun build(): JComponent {
    if (!wired) wire()
    return panel {
      row("Worktree folder") {
        cell(root).align(AlignX.FILL).resizableColumn()
        button("Choose…") { choose() }
      }.layout(com.intellij.ui.dsl.builder.RowLayout.LABEL_ALIGNED)
      row("") { cell(note) }
      row("Branch prefix") {
        cell(prefix)
        cell(sample)
      }.layout(com.intellij.ui.dsl.builder.RowLayout.LABEL_ALIGNED)
      row { comment(WORKTREES_NOTE, 80) }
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

  private fun feedback(field: javax.swing.JTextField, label: JBLabel, problem: String?, hint: String) {
    label.text = problem ?: hint
    label.foreground = KitSwing.color(if (problem != null) KitColor.Danger else KitColor.InkMuted)
    field.putClientProperty("JComponent.outline", if (problem != null) "error" else null)
    field.accessibleContext.accessibleDescription = label.text
  }

  private fun typed() {
    feedback(root, note, folderProblem(), rootNote(root.text))
    // A text that is no path is not kept: the page then cannot be applied.
    if (!showing && rootProblem(root.text) == null) model.edited = model.edited.copy(root = rootSetting(root.text))
  }

  private fun typedPrefix() {
    val problem = branchPrefixProblem(prefix.text.ifBlank { DEFAULT_BRANCH_PREFIX })
    feedback(prefix, sample, problem, "new thread branches: " + branchSample(prefix.text.ifBlank { DEFAULT_BRANCH_PREFIX }))
    if (!showing && problem == null) model.edited = model.edited.copy(branchPrefix = branchPrefixSetting(prefix.text))
  }

  /** Why the folder cannot be the one worktrees are made in: no path, inside a project's repository, or not writable. */
  private fun folderProblem(): String? {
    rootProblem(root.text)?.let { return it }
    val home = j3.userHome()
    val written = j3.pathForm(root.text.trim()).let { if (it.startsWith("~/")) home.trimEnd('/') + it.substring(1) else it }
    // Compared where they really are: a link in the path must not lead into a repository.
    return worktreeFolderProblem(resolvedFolder(written, realOf = ::realOrNull), home, repositories.map { resolvedFolder(it, realOf = ::realOrNull) }) { folder ->
      folderWritable(java.nio.file.Path.of(folder))
    }
  }

  override fun problem(): String? = folderProblem() ?: branchPrefixProblem(prefix.text.ifBlank { DEFAULT_BRANCH_PREFIX })

  override fun isModified(): Boolean = super.isModified() || rootProblem(root.text) != null || (prefix.text.isNotBlank() && branchPrefixProblem(prefix.text) != null)

  override fun show() {
    repositories = runCatching { j3.projects.J3Projects().list() }.getOrDefault(emptyList())
    root.text = model.edited.root.orEmpty()
    prefix.text = model.edited.branchPrefix ?: DEFAULT_BRANCH_PREFIX
    typed()
    typedPrefix()
    settled.isSelected = model.edited.cleanSettled
    deleted.isSelected = model.edited.cleanDeleted
  }
}

/** The real path of [path] when it is there, through its links; null when it is not, or cannot be read. */
private fun realOrNull(path: String): String? = runCatching { java.nio.file.Path.of(path).toRealPath().form() }.getOrNull()

/** Whether j3 can make and write folders at [folder]: the folder itself, or the nearest one above it that is there. */
private fun folderWritable(folder: java.nio.file.Path): Boolean {
  var at: java.nio.file.Path? = folder
  while (at != null && !java.nio.file.Files.exists(at)) at = at.parent
  return at != null && java.nio.file.Files.isDirectory(at) && java.nio.file.Files.isWritable(at)
}

/** The tabs share one set of edits. Each visible page owns its scroll position. */
internal class J3AgentsSection(
  project: Project? = null,
  private val agents: J3AgentsConfigurable = J3AgentsConfigurable(
    project = project,
    dropped = { J3SettingsService.getInstance().values.value.droppedAgentCount },
    // Closed for good, and at once: a warning is no setting that waits for Apply.
    dismissed = { J3SettingsService.getInstance().change { it.copy(droppedAgentCount = 0) } },
  ),
  private val defaults: J3GeneralConfigurable = J3GeneralConfigurable(),
) : SearchableConfigurable, Configurable.NoScroll {
  override fun getId(): String = SettingsPage.AGENTS.id

  override fun getDisplayName(): String = SettingsPage.AGENTS.title

  private var choose: ((AgentTab) -> Unit)? = null

  fun select(tab: AgentTab) {
    choose?.invoke(tab)
  }

  /** Shows the agents that are not installed. */
  fun showOthers() { agents.toOthers = true }

  override fun createComponent(): JComponent {
    val form = JPanel(BorderLayout()).apply {
      isOpaque = false
      add(settingsCard(defaults.createComponent()), BorderLayout.NORTH)
    }
    val scroll = com.intellij.ui.components.JBScrollPane(form).apply {
      border = com.intellij.util.ui.JBUI.Borders.empty()
      isOpaque = false
      viewport.isOpaque = false
      verticalScrollBar.unitIncrement = KitSwing.space(KitSpace.s4)
    }
    val layout = CardLayout()
    val pages = JPanel(layout).apply {
      isOpaque = false
      add(agents.createComponent(), AgentTab.SETUP.name)
      add(scroll, AgentTab.DEFAULTS.name)
    }
    val navigation = AgentNavigation(::select)
    choose = { tab ->
      navigation.select(tab)
      if (tab != AgentTab.DEFAULTS) agents.tab = tab
      layout.show(pages, if (tab == AgentTab.DEFAULTS) AgentTab.DEFAULTS.name else AgentTab.SETUP.name)
    }
    select(AgentTab.SETUP)
    return JPanel(BorderLayout(0, KitSwing.space(KitSpace.s3))).apply {
      isOpaque = false
      add(navigation, BorderLayout.NORTH)
      add(pages, BorderLayout.CENTER)
    }
  }

  override fun isModified(): Boolean = agents.isModified || defaults.isModified

  override fun apply() {
    // The one that can refuse first: nothing of the section is stored when it does.
    defaults.apply()
    agents.apply()
  }

  override fun reset() {
    agents.reset()
    defaults.reset()
  }

  override fun disposeUIResources() {
    choose = null
    agents.disposeUIResources()
    defaults.disposeUIResources()
  }
}

/** What the page of the quick actions shows: the lines, and the file to open when there is one. */
internal data class QuickActionsShown(
  val lines: List<String>, val file: java.nio.file.Path?,
  /** The folder the file is in, and the thread it was read for: its tab is opened for that thread. */
  val folder: String? = null, val thread: j3.threads.J3Thread? = null,
)

/**
 * What the page says for the thread in front, [front], or for no thread (null): read from the `j3.json` its tab
 * reads. Reads the disk: not for the UI thread.
 */
internal fun quickActionsOf(front: j3.threads.J3Thread?): QuickActionsShown {
  if (front == null || j3.threads.Scratch.isScratch(front.projectPath)) return QuickActionsShown(quickActionLines(j3.actions.ProjectActions(emptyList(), null), null), null)
  fun has(folder: String?) = folder != null && java.nio.file.Files.isRegularFile(java.nio.file.Path.of(folder, j3.actions.ProjectActions.FILE_NAME), java.nio.file.LinkOption.NOFOLLOW_LINKS)
  val folder = j3.ui.chat.commandsFolder(front.projectPath, front.worktreePath, has(front.worktreePath), has(front.projectPath))
  val name = front.projectPath.trimEnd('/').substringAfterLast('/').ifEmpty { front.projectPath }
  val file = java.nio.file.Path.of(folder, j3.actions.ProjectActions.FILE_NAME)
  // A link in the file's place is not followed: what it leads to is not this project's file.
  if (java.nio.file.Files.isSymbolicLink(file)) return QuickActionsShown(listOf("j3.json of ${j3.git.lineOf(name.take(400), 120)} is a link. j3 reads the file itself only."), null, folder, front)
  val actions = try {
    // Only a plain file is read: with none, the page says so.
    if (has(folder)) j3.actions.ProjectActions.load(folder) else j3.actions.ProjectActions(emptyList(), null)
  }
  catch (_: Exception) {
    j3.actions.ProjectActions(emptyList(), "j3.json could not be read.")
  }
  return QuickActionsShown(quickActionLines(actions, name), java.nio.file.Path.of(folder, j3.actions.ProjectActions.FILE_NAME).takeIf { has(folder) }, folder, front)
}

/**
 * The section "Quick actions (j3.json)": a page that shows and opens, not one that edits. The file is the
 * project's and checked in; a form here would make a second owner of it. [open] opens the file as a tab, after
 * the window that holds the page has closed; null where there is no such window: then there is no button.
 */
internal class J3QuickActionsConfigurable(private val project: Project? = null, private val open: ((QuickActionsShown) -> Unit)? = null) : SearchableConfigurable {
  override fun getId(): String = SettingsPage.QUICK_ACTIONS.id

  override fun getDisplayName(): String = SettingsPage.QUICK_ACTIONS.title

  override fun createComponent(): JComponent {
    val lines = javax.swing.JPanel().apply {
      layout = javax.swing.BoxLayout(this, javax.swing.BoxLayout.Y_AXIS)
      isOpaque = false
    }
    val button = javax.swing.JButton("Open j3.json").apply { isVisible = false }
    var read: QuickActionsShown? = null
    button.addActionListener { read?.let { shown -> open?.invoke(shown) } }
    // A long list scrolls; the button stays in sight under it.
    val scroll = com.intellij.ui.components.JBScrollPane(javax.swing.JPanel(java.awt.BorderLayout()).apply { isOpaque = false; add(lines, java.awt.BorderLayout.NORTH) }).apply {
      border = com.intellij.util.ui.JBUI.Borders.empty()
      isOpaque = false
      viewport.isOpaque = false
    }
    val page = javax.swing.JPanel(java.awt.BorderLayout(0, KitSwing.space(KitSpace.s3))).apply {
      isOpaque = false
      add(scroll, java.awt.BorderLayout.CENTER)
      add(javax.swing.JPanel(java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 0, 0)).apply { isOpaque = false; add(button) }, java.awt.BorderLayout.SOUTH)
    }
    // The thread in front as the window knows it now; its file is read off the UI thread.
    val front = project?.takeIf { !it.isDisposed && J3Workspace.isWorkspace(it) }?.let { known ->
      known.getServiceIfCreated(j3.ui.ThreadsController::class.java)?.visibleId()?.let { ThreadSessions.getInstance().store.get(it) }
    }
    val application = com.intellij.openapi.application.ApplicationManager.getApplication()
    application.executeOnPooledThread {
      val shown = quickActionsOf(front)
      application.invokeLater({
        lines.removeAll()
        for (line in shown.lines) lines.add(JBLabel().apply {
          putClientProperty("html.disable", true)
          text = line
          foreground = KitSwing.color(KitColor.Ink)
          font = KitSwingType().body
          border = com.intellij.util.ui.JBUI.Borders.emptyBottom(KitSpace.s2)
        })
        read = shown
        button.isVisible = shown.file != null && open != null
        page.revalidate()
        page.repaint()
      }, com.intellij.openapi.application.ModalityState.any())
    }
    return settingsCard(page)
  }

  override fun isModified(): Boolean = false

  override fun apply() {}
}

/** "About j3": the version, what j3 is built on, and where its data is; Show Data Folder and Licences…. */
internal class J3AboutDialog(private val project: Project?) : com.intellij.openapi.ui.DialogWrapper(project, false) {
  init {
    title = "About j3"
    init()
  }

  override fun createCenterPanel(): JComponent {
    val info = ApplicationInfo.getInstance()
    val home = J3Paths.home()
    return panel {
      for ((name, text) in aboutLines(j3.J3Version.shown, buildShown(info.build.asString()), home.toString())) {
        row("$name:") { text(text, 70) }
      }
      row {
        button("Show Data Folder") { RevealFileAction.openDirectory(home) }
        button("Licences…") { com.intellij.ide.actions.AboutAction.perform(project) }
      }
    }
  }

  override fun createActions(): Array<javax.swing.Action> = arrayOf(okAction.apply { putValue(javax.swing.Action.NAME, "Close") })
}

/** `About j3`: found in Search Everywhere, and under the app's mark in the top bar. */
internal class AboutJ3Action : com.intellij.openapi.project.DumbAwareAction() {
  override fun getActionUpdateThread() = com.intellij.openapi.actionSystem.ActionUpdateThread.BGT
  override fun actionPerformed(e: com.intellij.openapi.actionSystem.AnActionEvent) {
    J3AboutDialog(e.project).show()
  }
}

/** `Show Welcome Page`: the page shows in the middle of the window when no thread is open, until it is left. */
internal class ShowWelcomeAction : com.intellij.openapi.project.DumbAwareAction() {
  override fun getActionUpdateThread() = com.intellij.openapi.actionSystem.ActionUpdateThread.BGT
  override fun update(e: com.intellij.openapi.actionSystem.AnActionEvent) {
    e.presentation.isEnabledAndVisible = e.project?.let { J3Workspace.isWorkspace(it) } == true
  }
  override fun actionPerformed(e: com.intellij.openapi.actionSystem.AnActionEvent) {
    j3.welcome.WelcomeService.getInstance().forced.value = true
  }
}

/**
 * The pages of j3's settings, in the order of [SettingsPage]. A platform page that is not there is left out.
 * [openFile] is how the page of the quick actions opens `j3.json`; null where the window cannot do that.
 */
internal fun j3SettingsPages(project: Project, openFile: ((QuickActionsShown) -> Unit)? = null, openRules: ((String) -> Unit)? = null): List<Configurable> {
  // The platform's own page, as the platform declares it: under another name its key list stays empty. Taken from
  // its declaration: the tree of all the platform's pages is not built for two of them.
  fun platformPage(page: SettingsPage): Configurable? =
    Configurable.APPLICATION_CONFIGURABLE.extensionList.firstOrNull { it.id == page.id }?.let { ConfigurableWrapper.wrapConfigurable(it) }
  return SettingsPage.entries.mapNotNull { page ->
    when (page) {
      SettingsPage.AGENTS -> J3AgentsSection(project.takeIf { !it.isDefault && J3Workspace.isWorkspace(it) })
      SettingsPage.WORKTREES -> J3WorktreesConfigurable(project)
      SettingsPage.QUICK_ACTIONS -> J3QuickActionsConfigurable(project, openFile)
      SettingsPage.PERMISSIONS -> J3PermissionsConfigurable(project, openRules)
      SettingsPage.GIT -> J3GitConfigurable(project.takeIf { !it.isDefault })
      SettingsPage.ARTIFACTS -> J3ArtifactsConfigurable()
      SettingsPage.BROWSER -> J3BrowserConfigurable(project.takeIf { !it.isDefault }).takeIf { j3.ui.web.browserEngineThere() }
      SettingsPage.NOTIFICATIONS -> J3SettingsConfigurable()
      SettingsPage.KEYS -> platformPage(page)
      // The platform's page, with the hosts whose pictures load without asking under it.
      SettingsPage.APPEARANCE -> platformPage(page)?.let { J3AppearanceConfigurable(it) }
      SettingsPage.PLUGINS -> J3PluginsConfigurable(project.takeIf { !it.isDefault })
    }
  }
}

/** Opens j3's settings on the section [page]; with [settingId], an id of [SETTING_ENTRIES], the keyboard is put on that setting's control. On the UI thread. */
internal fun showJ3Settings(project: Project?, page: SettingsPage, settingId: String? = null) {
  J3SettingsDialog(project?.takeIf { !it.isDisposed }, page, settingId).show()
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

  /** The section a request of the platform names by one of its pages; Agents when it names none of j3's. */
  private fun wanted(project: Project?, toSelect: (List<ConfigurableGroup>) -> Configurable?): SettingsPage {
    // A link of the platform to a page that is not j3's finds none: the window then opens on its first section.
    val picked = try { toSelect(groupsOf(project)) } catch (_: IllegalStateException) { null }
    return (picked as? SearchableConfigurable)?.id?.let { SettingsPage.ofId(it) } ?: SettingsPage.AGENTS
  }

  override fun doShow(project: Project?, groups: () -> List<ConfigurableGroup>, toSelect: (List<ConfigurableGroup>) -> Configurable?, filter: String?) {
    if (!isJ3s(project)) return super.doShow(project, groups, toSelect, filter)
    showJ3Settings(project?.takeIf { !it.isDefault }, wanted(project, toSelect))
  }

  /** The platform's plugin browser, asked for by any of its own links: j3's Plugins page instead while the marketplace switch is off. */
  private fun refusedBrowser(configurable: Configurable): Boolean {
    // Also as the page the platform declared: then it is a wrapper that names the class, and nothing is made to tell.
    val browser = configurable is com.intellij.ide.plugins.PluginManagerConfigurable ||
                  (configurable as? com.intellij.openapi.options.ex.ConfigurableWrapper)?.extensionPoint?.instanceClass == com.intellij.ide.plugins.PluginManagerConfigurable::class.java.name
    return !pluginBrowserAllowed(browser, J3SettingsService.getInstance().values.value.pluginMarketplace)
  }

  private fun refusedBrowser(configurableClass: Class<*>): Boolean =
    !pluginBrowserAllowed(com.intellij.ide.plugins.PluginManagerConfigurable::class.java.isAssignableFrom(configurableClass), J3SettingsService.getInstance().values.value.pluginMarketplace)

  override fun <T : Configurable?> showSettingsDialog(project: Project?, configurableClass: Class<T>) {
    if (!refusedBrowser(configurableClass)) return super.showSettingsDialog(project, configurableClass)
    showJ3Settings(project?.takeIf { !it.isDefault }, SettingsPage.PLUGINS)
  }

  override fun <T : Configurable?> showSettingsDialog(project: Project?, configurableClass: Class<T>, additionalConfiguration: java.util.function.Consumer<in T>?) {
    if (!refusedBrowser(configurableClass)) return super.showSettingsDialog(project, configurableClass, additionalConfiguration)
    showJ3Settings(project?.takeIf { !it.isDefault }, SettingsPage.PLUGINS)
  }

  override fun showSettingsDialog(project: Project, toSelect: Configurable?) {
    if (toSelect == null || !refusedBrowser(toSelect)) return super.showSettingsDialog(project, toSelect)
    showJ3Settings(project.takeIf { !it.isDefault }, SettingsPage.PLUGINS)
  }

  override fun editConfigurable(project: Project?, configurable: Configurable, advancedInitialization: Runnable?): Boolean {
    if (!refusedBrowser(configurable)) return super.editConfigurable(project, configurable, advancedInitialization)
    showJ3Settings(project?.takeIf { !it.isDefault }, SettingsPage.PLUGINS)
    return false
  }

  override fun editConfigurable(parent: java.awt.Component?, configurable: Configurable, advancedInitialization: Runnable?): Boolean {
    if (!refusedBrowser(configurable)) return super.editConfigurable(parent, configurable, advancedInitialization)
    showJ3Settings(null, SettingsPage.PLUGINS)
    return false
  }

  override fun editConfigurable(project: Project?, configurable: Configurable): Boolean = editConfigurable(project, configurable, null)

  override fun <T : Configurable> editConfigurable(project: Project?, configurable: T, advancedInitialization: java.util.function.Consumer<in T>): Boolean {
    if (!refusedBrowser(configurable)) return super.editConfigurable(project, configurable, advancedInitialization)
    showJ3Settings(project?.takeIf { !it.isDefault }, SettingsPage.PLUGINS)
    return false
  }

  override fun editConfigurable(project: Project?, dimensionServiceKey: String, configurable: Configurable): Boolean {
    if (!refusedBrowser(configurable)) return super.editConfigurable(project, dimensionServiceKey, configurable)
    showJ3Settings(project?.takeIf { !it.isDefault }, SettingsPage.PLUGINS)
    return false
  }

  override fun editConfigurable(project: Project?, dimensionServiceKey: String, configurable: Configurable, showApplyButton: Boolean): Boolean {
    if (!refusedBrowser(configurable)) return super.editConfigurable(project, dimensionServiceKey, configurable, showApplyButton)
    showJ3Settings(project?.takeIf { !it.isDefault }, SettingsPage.PLUGINS)
    return false
  }

  override fun editConfigurable(parent: java.awt.Component, dimensionServiceKey: String, configurable: Configurable): Boolean {
    if (!refusedBrowser(configurable)) return super.editConfigurable(parent, dimensionServiceKey, configurable)
    showJ3Settings(null, SettingsPage.PLUGINS)
    return false
  }

  override fun editConfigurable(parent: java.awt.Component?, configurable: Configurable): Boolean = editConfigurable(parent, configurable, null)

  override suspend fun showSettingsDialog(project: Project, groups: List<ConfigurableGroup>) {
    if (!isJ3s(project)) return super.showSettingsDialog(project, groups)
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.EDT) {
      showJ3Settings(project.takeIf { !it.isDefault }, SettingsPage.AGENTS)
    }
  }
}
