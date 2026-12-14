package j3.ui.right

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.ListPopup
import com.intellij.openapi.vfs.VirtualFile
import j3.git.LeftSide
import j3.git.PickerRow
import j3.git.RefKind
import j3.ui.MenuIcons
import j3.ui.RowIcon
import j3.ui.RowNote

/** What the line under the tree says when the refs were not read in time, or there are none. */
const val REFS_NOT_READ = "j3 could not list the branches of this repository."
const val NO_REFS = "This repository has no branch or tag yet."

/** The title of the picker of [name] (board frame 4). */
fun pickerTitle(name: String): String = "Compare ${j3.git.lineOf(name, 120)} with"

/** The words of the diff tab of [name] against [ref] at [commit] (Calls made 5, ruling 1): its title, the left side's and the right side's. */
fun compareTitles(name: String, ref: String, commit: String): Triple<String, String, String> =
  Triple("${j3.git.lineOf(name, 120)}: ${j3.git.lineOf(ref, 120)} ↔ your copy", "${j3.git.lineOf(ref, 120)} · ${commit.take(7)}", "Your copy")

/**
 * The picker of Compare with Branch… (board frame 4): the title, the field `Branch or tag` always shown, the groups
 * `Branches` and `Tags`; the first row is picked, Enter or a click takes a row, Esc closes. [rows] were read before:
 * nothing reads git here. On the UI thread.
 */
internal fun comparePicker(name: String, rows: List<PickerRow>, context: DataContext, pick: (PickerRow) -> Unit): ListPopup {
  val group = DefaultActionGroup()
  for (row in rows) {
    row.group?.let { group.add(Separator.create(it)) }
    group.add(object : AnAction(), RowIcon, RowNote {
      // A ref's name as it is: an `_` or `&` in it is no mnemonic.
      init { templatePresentation.setText(row.ref.name, false) }

      override val rowIcon: javax.swing.Icon? = MenuIcons.of(if (row.ref.kind == RefKind.TAG) "tag" else "branch")
      override val note: String = row.note.orEmpty()
      override fun getActionUpdateThread() = ActionUpdateThread.EDT
      override fun actionPerformed(e: AnActionEvent) = pick(row)
    })
  }
  val popup = j3.ui.selectPopup(pickerTitle(name), group, context, icons = true)
  (popup as? com.intellij.ui.popup.AbstractPopup)?.apply {
    setSpeedSearchAlwaysShown()
    setSpeedSearchEmptyText("Branch or tag")
  }
  return popup
}

/**
 * Shows [left] of [name] on [ref] against [file], the live file whose [document] was loaded off the UI thread, in a
 * diff tab of its own. On the UI thread.
 */
internal fun showCompare(project: Project, name: String, ref: String, left: LeftSide.Text, file: VirtualFile, document: com.intellij.openapi.editor.Document) {
  val (title, leftTitle, rightTitle) = compareTitles(name, ref, left.commit)
  val contents = DiffContentFactory.getInstance()
  val request = SimpleDiffRequest(title, contents.create(project, left.text, file.fileType), contents.create(project, document, file), leftTitle, rightTitle)
  DiffManager.getInstance().showDiff(project, request)
}
