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
 * file, so a save there counts as the approval of that setup. Reads files only: no command is run. Not for the UI thread.
 */
fun readCommandsTarget(folder: String, projectPath: String): CommandsTarget {
  val (id, text, actions) = readFile(folder)
  val same = id != null && id == folderId(projectPath)
  val main = if (same) null else readFile(projectPath).let { (mainId, mainText, mainActions) -> MainCheckout(projectPath, mainText, mainId, mainActions) }
  return CommandsTarget(folder, text, actions, id, if (text == null) suggestScripts(readSuggestionFiles(folder)) else emptyList(), main, projectPath.takeIf { same })
}

/**
 * The rows the dialog opens with: the scripts of the file. With no file: for a thread's worktree the scripts of the
 * main checkout's file ([main]), and else what the repository's own files suggest, each ticked.
 */
fun dialogRows(text: String?, actions: ProjectActions, suggestions: List<ProjectScript>, main: ProjectActions? = null): List<CommandRow> = when {
  text != null -> actions.scripts.map { CommandRow(it.name, it.command, it.runOnWorktreeCreate, was = it.name) }
  // A worktree that has no file yet: the commands of the main checkout, as rows that are new here.
  main != null && main.problem == null && main.scripts.isNotEmpty() -> main.scripts.map { CommandRow(it.name, it.command, it.runOnWorktreeCreate) }
  else -> suggestions.map { CommandRow(it.name, it.command, it.runOnWorktreeCreate) }
}

/**
 * Saves the dialog's [rows] to the file of [target], and with [alsoMain] to the file of the project's own checkout
 * as well. A folder that could not be told when it was read is not written to. Not for the UI thread.
 */
fun saveTarget(target: CommandsTarget, rows: List<CommandRow>, alsoMain: Boolean, created: CreatedCommands = CreatedCommands(), approvals: j3.worktrees.SetupApprovals = j3.worktrees.SetupApprovals()): CommandsSaved {
  val unread = "${ProjectActions.FILE_NAME} could not be read, so it was not written."
  if (target.folderId == null) return CommandsSaved(unread, newFile = false)
  val first = saveCommands(target.folder, target.text, target.folderId, rows, target.approveFor, created, approvals)
  val main = target.main?.takeIf { alsoMain && first.problem == null } ?: return first
  val second = if (main.folderId == null) CommandsSaved(unread, newFile = false)
               else saveCommands(main.folder, main.text, main.folderId, rowsFor(rows, main.actions.scripts.map { it.name }.toSet()), approveFor = main.folder, created, approvals)
  return if (second.problem != null) CommandsSaved("The worktree's ${ProjectActions.FILE_NAME} was saved. The main checkout's was not: ${second.problem}", first.newFile)
         else CommandsSaved(null, first.newFile || second.newFile)
}

/** The dialog "Project commands": the commands of a `j3.json` as rows that can be added, removed, changed and moved. */
internal class ProjectCommandsDialog(private val project: Project?, private val target: CommandsTarget) : DialogWrapper(project, true) {
  private class Row(var include: Boolean, var name: String, var command: String, var run: Boolean, val was: String?)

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
      tick("Run in a new worktree before the agent starts", { it.run }, { row, value -> row.run = value }),
    ).toTypedArray(),
  )
  private val table = TableView(model)
  private val alsoMain = JBCheckBox(target.main?.let { "Also write to the main checkout (${shortPath(it.folder, max = 50)})" }.orEmpty())

  init {
    title = "Project Commands"
    setOKButtonText("Save")
    model.items = dialogRows(target.text, target.actions, target.suggestions, target.main?.actions).map { Row(it.include, it.name, it.command, it.runOnWorktreeCreate, it.was) }.toMutableList()
    init()
    isOKActionEnabled = target.actions.problem == null
  }

  /** The rows as they are now. */
  val rows: List<CommandRow> get() = model.items.map { CommandRow(it.name, it.command, it.run, it.was, it.include) }

  val writeMain: Boolean get() = target.main != null && alsoMain.isSelected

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
    return panel {
      row { comment(heading, 90) }
      row { cell(decorated).align(Align.FILL) }.resizableRow()
      row { comment("A command that is ticked for a new worktree runs there by itself, before the agent starts. Every other command runs when its button is pressed.", 90) }
      if (target.main != null) row { cell(alsoMain) }
    }
  }

  override fun doValidate(): ValidationInfo? = (withScripts(null, rows.filter { it.include }) as? AddScript.Refused)?.let { ValidationInfo(it.reason, table) }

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
      app.executeOnPooledThread {
        val saved = try { saveTarget(target, rows, alsoMain) } catch (e: Exception) { CommandsSaved("${ProjectActions.FILE_NAME} could not be written.", newFile = false) }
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
