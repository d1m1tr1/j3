package j3.actions

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.RowsDnDSupport
import com.intellij.ui.ToolbarDecorator
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.table.TableView
import com.intellij.util.ui.ColumnInfo
import com.intellij.util.ui.ListTableModel
import j3.ui.kit.KitColor
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSwing
import j3.ui.kit.KitSwingType
import j3.threads.Scratch
import j3.ui.panel.shortPath
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.JComponent

/** The project's own checkout of a thread that works in a worktree: its `j3.json` as read, for "Also write to the main checkout". */
class MainCheckout(val folder: String, val text: String?, val folderId: FolderId?, val actions: ProjectActions)

/**
 * What the dialog "Project commands" is opened on, as read from the disk: the [folder] whose `j3.json` it edits, the
 * file's [text] (null for no file) and what it declares, which folder that was ([folderId]), and for a repository
 * with no file yet the commands its own files declare ([suggestions]).
 */
class CommandsTarget(
  val folder: String, val text: String?, val actions: ProjectActions, val folderId: FolderId?, val suggestions: List<ProjectScript>,
  /** For a thread in a worktree of its own; null when [folder] is the project's checkout. */
  val main: MainCheckout?,
  /** The repository whose new worktrees run the setup of this file; null when a new worktree reads another file. */
  val approveFor: String?,
  /** What the tab "Files for worktrees" shows. */
  val files: FilesTarget = FilesTarget(),
)

/**
 * What the tab "Files for worktrees" is opened on. The list is the one of the project's own checkout ([folder]),
 * whatever folder the commands are edited in: a new worktree is made from that checkout, and its files are copied
 * from there. [listed] is the list as the file has it, [found] the files that could be added, by name, and
 * [problem] why that file cannot be changed. [elsewhere] says where the list is kept when that is not the folder
 * of the commands.
 */
class FilesTarget(
  val folder: String = "", val listed: List<String> = emptyList(), val found: FoundFiles = FoundFiles(), val problem: String? = null, val elsewhere: String? = null,
)

private fun readFile(folder: String): Triple<FolderId?, String?, ProjectActions> {
  val id = folderId(folder)
  val file = (id?.real ?: Path.of(folder)).resolve(ProjectActions.FILE_NAME)
  // A file larger than any list of commands is not read: what is said of it is that.
  val text = if (Files.isRegularFile(file)) ProjectActions.readBounded(file) else null
  // The folder is asked again after the reading: the text is then that folder's, or no folder is named and nothing is written.
  return Triple(id?.takeIf { it == folderId(folder) }, text, if (text == null) ProjectActions.load(folder) else ProjectActions.parse(text))
}

/**
 * Reads [folder] for the dialog. [projectPath] is the project's own checkout: a new worktree runs the setup of its
 * file, so a save there counts as the approval of that setup. For the tab of the files for worktrees the project's
 * checkout is looked at for names ([findWorktreeFiles]), and [tracked] asks git which of them it tracks. Reads the
 * `j3.json` files only: no other file is opened, and no command of the project is run. Not for the UI thread.
 */
fun readCommandsTarget(folder: String, projectPath: String, tracked: (List<String>) -> Set<String>? = { trackedByGit(projectPath, it) }): CommandsTarget {
  val (id, text, actions) = readFile(folder)
  val same = id != null && id == folderId(projectPath)
  val main = if (same) null else readFile(projectPath).let { (mainId, mainText, mainActions) -> MainCheckout(projectPath, mainText, mainId, mainActions) }
  val project = main?.actions ?: actions
  val files = FilesTarget(
    projectPath, project.copyToWorktree,
    // A file that cannot be changed gets no suggestion to change it with.
    if (project.problem != null) FoundFiles() else findWorktreeFiles(Path.of(projectPath), tracked = tracked),
    project.problem,
    main?.let { "This list is kept in the j3.json of the main checkout, ${shortPath(it.folder, max = 60)}: new worktrees are made from there." },
  )
  return CommandsTarget(folder, text, actions, id, if (text == null) suggestScripts(readSuggestionFiles(folder)) else emptyList(), main, projectPath.takeIf { same }, files)
}

const val RUN_COLUMN = "Run in a new worktree before the agent starts"

/** What the header row says over the column [column]: its name, and for the long one of the tick a short one. The whole name is its tip. */
fun headerWords(column: String): String = if (column == RUN_COLUMN) "In a new worktree" else column

/** A cell of the header row of the table of commands: its [words], and the whole name of the column as its [tip]. */
data class HeaderCell(val words: String, val tip: String)

/** The header cell over a column whose name is [value]; a column without a name has an empty cell. */
fun headerCell(value: Any?): HeaderCell = (value?.toString().orEmpty()).let { HeaderCell(headerWords(it), it) }

/**
 * The rows the dialog opens with: the scripts of the file. With no file: for a thread's worktree the scripts of the
 * main checkout's file ([main]), and else what the repository's own files suggest, each ticked.
 */
fun dialogRows(text: String?, actions: ProjectActions, suggestions: List<ProjectScript>, main: ProjectActions? = null): List<CommandRow> = when {
  text != null -> actions.scripts.map { CommandRow(it.name, it.command, it.runOnWorktreeCreate, was = it.name, needs = it.needs) }
  // A worktree that has no file yet: the commands of the main checkout, as rows that are new here.
  main != null && main.problem == null && main.scripts.isNotEmpty() -> main.scripts.map { CommandRow(it.name, it.command, it.runOnWorktreeCreate, needs = it.needs) }
  else -> suggestions.map { CommandRow(it.name, it.command, it.runOnWorktreeCreate) }
}

/**
 * Saves the dialog's [rows] to the file of [target], and with [alsoMain] to the file of the project's own checkout
 * as well. A folder that could not be told when it was read is not written to. [copy] is the list of files for
 * worktrees as the tab leaves it, null for a list that was not changed: it is written to the file of the project's
 * own checkout, whichever file the commands go to, in one step with the commands that go there. Not for the UI thread.
 */
fun saveTarget(
  target: CommandsTarget, rows: List<CommandRow>, alsoMain: Boolean, created: CreatedCommands = CreatedCommands(),
  approvals: j3.worktrees.SetupApprovals = j3.worktrees.SetupApprovals(), copy: List<String>? = null,
): CommandsSaved {
  val unread = "${ProjectActions.FILE_NAME} could not be read, so it was not written."
  if (target.folderId == null) return CommandsSaved(unread, newFile = false)
  val first = saveCommands(target.folder, target.text, target.folderId, rows, target.approveFor, created, approvals, copy = copy.takeIf { target.main == null })
  val main = target.main?.takeIf { (alsoMain || copy != null) && first.problem == null } ?: return first
  val second = when {
    main.folderId == null -> CommandsSaved(unread, newFile = false)
    alsoMain -> saveCommands(main.folder, main.text, main.folderId, rowsFor(rows, main.actions.scripts.map { it.name }.toSet()), approveFor = main.folder, created, approvals, copy = copy)
    // The list of files alone: the commands of the main checkout stay as they are.
    else -> CommandsSaved(ProjectActions.write(main.folder, main.text, main.folderId) { withCopyPaths(it, copy.orEmpty(), replace = true) }, newFile = main.text == null)
  }
  return if (second.problem != null) CommandsSaved("The worktree's ${ProjectActions.FILE_NAME} was saved. The main checkout's was not: ${second.problem}", first.newFile)
         else CommandsSaved(null, first.newFile || second.newFile)
}

/** The dialog "Project commands": the commands of a `j3.json` as rows that can be added, removed, changed and moved. */
internal class ProjectCommandsDialog(private val project: Project?, private val target: CommandsTarget) : DialogWrapper(project, true) {
  private class Row(var include: Boolean, var name: String, var command: String, var run: Boolean, val was: String?, var needs: List<String> = emptyList())

  /** The cell `Needs` of a row, as the board `Resources` draws it: a chip with a cross for each name, and `+ resource` in dashes. */
  private class NeedsCell : javax.swing.JComponent() {
    var names: List<String> = emptyList()
    fun layoutNow(): NeedsLayout = getFontMetrics(font).let { metrics -> needsLayout(names) { metrics.stringWidth(it) } }
    override fun paintComponent(g: java.awt.Graphics) {
      val g2 = g.create() as java.awt.Graphics2D
      g2.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
      g2.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
      g2.font = font
      val metrics = g2.fontMetrics
      val layout = layoutNow()
      val chipHeight = minOf(height, metrics.height + KitSwing.space(KitSpace.s1))
      val top = (height - chipHeight) / 2
      val base = top + (chipHeight - metrics.height) / 2 + metrics.ascent
      val arc = KitSwing.space(KitRadius.control) * 2
      for (chip in layout.chips) {
        g2.color = KitSwing.color(KitColor.BorderStrong)
        g2.drawRoundRect(chip.x, top, chip.width - 1, chipHeight - 1, arc, arc)
        g2.color = KitSwing.color(KitColor.Ink)
        g2.drawString(chip.name, chip.x + 8, base)
        g2.color = KitSwing.color(KitColor.InkMuted)
        g2.drawString("×", chip.crossX + (NEEDS_CROSS - metrics.stringWidth("×")) / 2, base)
      }
      g2.color = KitSwing.color(KitColor.BorderStrong)
      g2.stroke = java.awt.BasicStroke(1f, java.awt.BasicStroke.CAP_BUTT, java.awt.BasicStroke.JOIN_MITER, 10f, floatArrayOf(3f, 3f), 0f)
      g2.drawRoundRect(layout.addX, top, layout.addWidth - 1, chipHeight - 1, arc, arc)
      g2.color = KitSwing.color(KitColor.InkMuted)
      g2.drawString(NEEDS_ADD, layout.addX + 8, base)
      g2.dispose()
    }
  }

  private val needsCell = NeedsCell().apply { font = monoFont() }

  private val needsColumn = object : ColumnInfo<Row, String>("Needs") {
    override fun valueOf(item: Row): String = item.needs.joinToString(" ")
    override fun getRenderer(item: Row): javax.swing.table.TableCellRenderer = javax.swing.table.TableCellRenderer { _, _, _, _, _, _ ->
      needsCell.names = item.needs
      needsCell.toolTipText = "The resources this command needs: only one thread holds each at a time"
      needsCell
    }
    override fun getPreferredStringValue(): String = "resource-name ×  + resource"
  }

  /** A click in the cell `Needs` of [row] at [x] from the left of the cell: a cross takes its name away, `+ resource` offers the names to add. */
  private fun needsClicked(row: Row, x: Int, at: java.awt.event.MouseEvent) {
    needsCell.names = row.needs
    when (val hit = needsHit(needsCell.layoutNow(), x)) {
      is NeedsHit.Remove -> {
        row.needs = row.needs - hit.name
        table.repaint()
      }
      NeedsHit.Add -> {
        val known = (target.actions.resources + model.items.flatMap { it.needs }).distinct().filter { it !in row.needs }
        val group = com.intellij.openapi.actionSystem.DefaultActionGroup()
        for (name in known) group.add(object : com.intellij.openapi.project.DumbAwareAction(name) {
          override fun actionPerformed(e: com.intellij.openapi.actionSystem.AnActionEvent) {
            row.needs = row.needs + name
            table.repaint()
          }
        })
        group.add(object : com.intellij.openapi.project.DumbAwareAction("New Resource…") {
          override fun actionPerformed(e: com.intellij.openapi.actionSystem.AnActionEvent) {
            val name = Messages.showInputDialog(table, "A name for something only one thread may hold at a time, such as dev-app or port-5173.", "New Resource", null, "",
                                                object : com.intellij.openapi.ui.InputValidator {
                                                  override fun checkInput(input: String?): Boolean = resourceName(input.orEmpty().trim())
                                                  override fun canClose(input: String?): Boolean = checkInput(input)
                                                })?.trim() ?: return
            if (name !in row.needs) row.needs = row.needs + name
            table.repaint()
          }
        })
        com.intellij.openapi.ui.popup.JBPopupFactory.getInstance()
          .createActionGroupPopup(null, group, com.intellij.ide.DataManager.getInstance().getDataContext(table), com.intellij.openapi.ui.popup.JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, true)
          .show(com.intellij.ui.awt.RelativePoint(at))
      }
      NeedsHit.None -> {}
    }
  }

  /** No file yet, and commands were found: each row has a tick. */
  private val fromMain = target.text == null && target.main?.actions?.let { it.problem == null && it.scripts.isNotEmpty() } == true
  private val suggested = target.text == null && !fromMain && target.suggestions.isNotEmpty()

  private fun text(title: String, get: (Row) -> String, set: (Row, String) -> Unit) = object : ColumnInfo<Row, String>(title) {
    override fun valueOf(item: Row): String = get(item)
    override fun isCellEditable(item: Row): Boolean = true
    override fun setValue(item: Row, value: String?) = set(item, value.orEmpty())
  }

  private fun tick(title: String, get: (Row) -> Boolean, set: (Row, Boolean) -> Unit) = object : ColumnInfo<Row, Boolean>(title) {
    override fun valueOf(item: Row): Boolean = get(item)
    override fun isCellEditable(item: Row): Boolean = true
    override fun setValue(item: Row, value: Boolean?) = set(item, value == true)
    override fun getColumnClass(): Class<*> = java.lang.Boolean::class.java
  }

  private val model = ListTableModel<Row>(
    *listOfNotNull(
      tick("Use", { it.include }, { row, value -> row.include = value }).takeIf { suggested },
      text("Name", { it.name }, { row, value -> row.name = value }),
      text("Command", { it.command }, { row, value -> row.command = value }),
      needsColumn,
      tick(RUN_COLUMN, { it.run }, { row, value -> row.run = value }),
    ).toTypedArray(),
  )
  private val table = TableView(model)
  private val alsoMain = JBCheckBox(target.main?.let { "Also write to the main checkout (${shortPath(it.folder, max = 50)})" }.orEmpty())

  /** The tab of the files for worktrees; null for a file that cannot be read, which has no tabs. */
  private var files: WorktreeFilesPanel? = null
  private val cards = java.awt.CardLayout()
  private val shown = javax.swing.JPanel(cards)
  private val south = com.intellij.ui.components.JBLabel(FILES_SOUTH)
  private var onFiles = false
  private val tabs = javax.swing.JPanel(java.awt.FlowLayout(java.awt.FlowLayout.LEFT, KitSwing.space(KitSpace.s0_5), 0))

  init {
    title = "Project commands · ${java.nio.file.Path.of(target.files.folder.ifEmpty { target.folder }).fileName ?: target.folder}"
    setOKButtonText("Save")
    model.items = dialogRows(target.text, target.actions, target.suggestions, target.main?.actions).map { Row(it.include, it.name, it.command, it.runOnWorktreeCreate, it.was, it.needs) }.toMutableList()
    init()
    isOKActionEnabled = target.actions.problem == null
  }

  /** For a dev run: the header row of the table of commands, to draw it and to say its words. */
  internal val headerForDev: javax.swing.table.JTableHeader get() = table.tableHeader

  /** The rows as they are now. */
  val rows: List<CommandRow> get() = model.items.map { CommandRow(it.name, it.command, it.run, it.was, it.include, it.needs) }

  /** What is said under the rows of the commands that need a name the file does not declare: each such command does not run. */
  val needsProblems: List<String> get() = target.actions.scripts.mapNotNull { needsProblem(it, target.actions.resources) }

  val writeMain: Boolean get() = target.main != null && alsoMain.isSelected

  /** The list of files for worktrees as the tab leaves it; null when it is the list the file has, and nothing of it is written. */
  val copyList: List<String>? get() = files?.takeIf { target.files.problem == null }?.let { copyListToSave(it.tab, target.files.listed) }

  /** The rows of the tab of the files as they are now; null for a file that cannot be read. */
  val filesTab: FilesTab? get() = files?.tab

  /** For a dev run: a click on the row of [path] in the tab of the files. On the UI thread. */
  fun turnFile(path: String) {
    files?.turn(path)
  }

  /** For a dev run: `Add path` with [typed]; what the tab says when it does not take it. On the UI thread. */
  fun addFile(typed: String): String? = files?.add(typed)

  /** For a dev run: what the tab of the files says of the last `Add path`, once the disk has answered; null when the path was taken. On the UI thread. */
  val filesRefusal: String? get() = files?.refused

  /** Shows the tab of the files for worktrees ([files] true) or the one of the commands. On the UI thread. */
  fun showTab(files: Boolean) {
    onFiles = files
    cards.show(shown, if (files) "files" else "commands")
    south.isVisible = files
    tabs.repaint()
  }

  /** Under the tabs, at the left of the buttons: what a save of the files does not do. Only with that tab. */
  override fun createSouthAdditionalPanel(): javax.swing.JPanel = javax.swing.JPanel(java.awt.BorderLayout()).apply {
    isOpaque = false
    south.font = KitSwingType().secondary
    south.foreground = KitSwing.color(KitColor.InkMuted)
    south.isVisible = onFiles
    add(south, java.awt.BorderLayout.CENTER)
  }

  /** What the dialog says over its rows: which file this is. */
  val heading: String
    get() = when {
      fromMain -> "This thread's worktree, ${shortPath(target.folder, max = 60)}, has no j3.json. These are the commands of the main checkout: Save writes them into the worktree."
      target.main != null -> "The j3.json of this thread's worktree, ${shortPath(target.folder, max = 60)}. A change to it is part of the thread's changes."
      suggested -> "${shortPath(target.folder, max = 60)} has no j3.json yet. These commands were found in its files: untick the ones you do not want."
      else -> "The commands of ${shortPath(target.folder, max = 60)}. Each is a button in a thread's tab and runs in a terminal of the thread."
    }

  override fun createCenterPanel(): JComponent {
    val problem = target.actions.problem
    if (problem != null) return panel {
      row { label(problem) }
      row { comment("j3 does not write over a file it cannot read. Correct the file, then open this dialog again.") }
      row {
        link("Open j3.json") {
          close(CANCEL_EXIT_CODE)
          // Found off the UI thread: the file system may be slow. Opened on it.
          val app = ApplicationManager.getApplication()
          app.executeOnPooledThread {
            val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(Path.of(target.folder, ProjectActions.FILE_NAME)) ?: return@executeOnPooledThread
            app.invokeLater { if (project != null && !project.isDisposed) FileEditorManager.getInstance(project).openFile(file, true) }
          }
        }
      }
    }
    table.setShowGrid(false)
    table.rowHeight = table.rowHeight + 4
    // The header row, as the board draws it: the name of each column, dim, over its cells.
    table.tableHeader.reorderingAllowed = false
    table.tableHeader.defaultRenderer = javax.swing.table.TableCellRenderer { _, value, _, _, _, _ ->
      val cell = headerCell(value)
      com.intellij.ui.components.JBLabel(cell.words).apply {
        font = KitSwingType().secondary
        foreground = KitSwing.color(KitColor.InkMuted)
        border = com.intellij.util.ui.JBUI.Borders.empty(KitSpace.s1, KitSpace.s1)
        toolTipText = cell.tip.ifEmpty { null }
      }
    }
    table.addMouseListener(object : java.awt.event.MouseAdapter() {
      override fun mouseClicked(e: java.awt.event.MouseEvent) {
        val at = table.rowAtPoint(e.point)
        val column = table.columnAtPoint(e.point)
        if (at < 0 || column < 0 || table.getColumnName(column) != needsColumn.name) return
        com.intellij.ui.TableUtil.stopEditing(table)
        needsClicked(model.getItem(table.convertRowIndexToModel(at)), e.x - table.getCellRect(at, column, false).x, e)
      }
    })
    // Rows are moved by dragging, and with the arrows of the toolbar.
    RowsDnDSupport.install(table, model)
    val decorated = ToolbarDecorator.createDecorator(table).setAddAction {
      com.intellij.ui.TableUtil.stopEditing(table)
      model.addRow(Row(true, "", "", false, null))
      val added = model.rowCount - 1
      table.selectionModel.setSelectionInterval(added, added)
      table.editCellAt(added, if (suggested) 1 else 0)
    }.createPanel()
    decorated.preferredSize = java.awt.Dimension(720, 260)
    val commands = panel {
      row { comment(heading, 90) }
      row { cell(decorated).align(Align.FILL) }.resizableRow()
      for (problem in needsProblems) row { label(problem).applyToComponent { foreground = KitSwing.color(KitColor.Danger) } }
      row { comment("A command that is ticked for a new worktree runs there by itself, before the agent starts. Every other command runs when its button is pressed.", 90) }
      if (target.main != null) row { cell(alsoMain) }
    }
    commands.border = com.intellij.util.ui.JBUI.Borders.empty(KitSpace.s3, KitSpace.s2, 0, KitSpace.s2)
    val dialogSize = com.intellij.util.ui.JBUI.size(760, 480)
    val width = dialogSize.width
    val filesPanel = WorktreeFilesPanel(target.files, width) { tabs.repaint() }
    files = filesPanel
    shown.add(commands, "commands")
    shown.add(filesPanel, "files")
    shown.preferredSize = dialogSize
    // The row of tabs, as the board draws it: the one that is shown has the accent line, and a line runs under the row.
    tabs.isOpaque = false
    tabs.border = javax.swing.BorderFactory.createCompoundBorder(
      com.intellij.util.ui.JBUI.Borders.customLineBottom(KitSwing.color(KitColor.Border)), com.intellij.util.ui.JBUI.Borders.empty(KitSpace.s2, KitSpace.s4, 0, KitSpace.s4))
    tabs.add(TabButton("Commands", { null }, { !onFiles }) { showTab(files = false) })
    tabs.add(TabButton(filesTabTitle(filesPanel.tab).first, { filesTabTitle(filesPanel.tab).second }, { onFiles }) { showTab(files = true) })
    return javax.swing.JPanel(java.awt.BorderLayout()).apply {
      add(tabs, java.awt.BorderLayout.NORTH)
      add(shown, java.awt.BorderLayout.CENTER)
    }
  }

  override fun doValidate(): ValidationInfo? = (withScripts(null, rows.filter { it.include }) as? AddScript.Refused)?.let {
    // What is wrong is among the commands: that tab comes to the front with the words.
    if (onFiles) showTab(files = false)
    ValidationInfo(it.reason, table)
  }

  override fun doOKAction() {
    com.intellij.ui.TableUtil.stopEditing(table)
    super.doOKAction()
  }
}

/**
 * Opens the dialog on the `j3.json` of [folder] and saves what the user leaves in it. The file is read before the
 * dialog opens and written only if it is still that file. [done] runs after a save, off the UI thread. On the UI
 * thread only the dialog and the messages are.
 */
internal fun openProjectCommands(project: Project, folder: () -> Pair<String, String>?, done: () -> Unit = {}) {
  val app = ApplicationManager.getApplication()
  app.executeOnPooledThread {
    val target = try {
      val (commandsFolder, projectPath) = folder() ?: return@executeOnPooledThread
      readCommandsTarget(commandsFolder, projectPath)
    }
    catch (_: Exception) {
      return@executeOnPooledThread
    }
    app.invokeLater {
      if (project.isDisposed) return@invokeLater
      val dialog = ProjectCommandsDialog(project, target)
      if (!dialog.showAndGet()) return@invokeLater
      val rows = dialog.rows
      val alsoMain = dialog.writeMain
      val copy = dialog.copyList
      app.executeOnPooledThread {
        val saved = try { saveTarget(target, rows, alsoMain, copy = copy) } catch (e: Exception) { CommandsSaved("${ProjectActions.FILE_NAME} could not be written.", newFile = false) }
        for (folder in listOfNotNull(target.folder, target.main?.folder)) j3.changes.FolderAsks.getInstance().ask(folder, j3.changes.AskWhy.J3_WROTE)
        try { done() } catch (_: Exception) {}
        app.invokeLater {
          if (project.isDisposed) return@invokeLater
          when {
            saved.problem != null -> Messages.showErrorDialog(project, saved.problem, "Project Commands")
            saved.newFile -> Messages.showInfoMessage(project, "j3.json is a new file in this repository: commit it to share the commands.", "Project Commands")
          }
        }
      }
    }
  }
}

/**
 * The folder whose `j3.json` the dialog edits for the thread [thread], with its project's own checkout: see
 * [editFolders]. Null for a thread with no project. Asks the file system: not for the UI thread.
 */
internal fun commandsFolders(thread: j3.threads.J3Thread): Pair<String, String>? {
  if (Scratch.isScratch(thread.projectPath)) return null
  return editFolders(thread.projectPath, thread.worktreePath)
}
