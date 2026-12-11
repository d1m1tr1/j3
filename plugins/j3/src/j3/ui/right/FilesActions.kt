package j3.ui.right

import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.util.SystemInfo
import com.intellij.ui.awt.RelativePoint
import j3.ui.MenuIcons
import j3.ui.RowIcon
import j3.ui.RowTip
import javax.swing.JComponent

/**
 * The acts of the menu of Files, and their keys in the tree. Each act is one action: the menu shows the same
 * objects that the keys of the tree run, so a key and an entry cannot differ. A key acts only while the tree itself
 * has the focus: a field that stands in the tree keeps its keys. What a menu acts on is taken when it opens.
 * Made and used on the UI thread.
 */
internal class FilesActions(private val tree: JComponent, private val host: Host) {
  /** What the window gives the acts. */
  interface Host {
    /** The row that is picked now, as a target; null for none. */
    fun picked(): FileTarget?

    /** What is known for the menu of [target], from memory alone. */
    fun facts(target: FileTarget): MenuFacts

    /** Does [act] on [target]. */
    fun run(act: FileAct, target: FileTarget)

    /** The name of the system's file manager. */
    val fileManager: String get() = if (SystemInfo.isMac) "Finder" else com.intellij.ide.actions.RevealFileAction.getFileManagerName()
  }

  /** The target of the last menu and its entries by act: only an event of a menu reads it. */
  private var open: Pair<FileTarget, Map<FileAct, FileEntry>>? = null

  private val actions: Map<FileAct, Act> = FileAct.entries.associateWith { Act(it) }

  /** Gives the tree the keys of the acts in [built]. */
  fun registerKeys(built: Set<FileAct>) {
    for (act in built) keyStrokeOf(act, SystemInfo.isMac)?.let { actions.getValue(act).registerCustomShortcutSet(CustomShortcutSet(it), tree) }
  }

  /** Opens the menu of [target] at [x], [y] of the tree. */
  fun showMenu(target: FileTarget, x: Int, y: Int): com.intellij.openapi.ui.popup.ListPopup {
    val entries = filesMenu(target, host.facts(target), host.fileManager)
    open = target to entries.flatMap { listOf(it) + it.sub }.associateBy { it.act }
    val group = DefaultActionGroup()
    fun add(into: DefaultActionGroup, entry: FileEntry) {
      if (entry.lineAbove) into.add(Separator.getInstance())
      if (entry.sub.isEmpty()) into.add(actions.getValue(entry.act))
      else into.add(Sub(entry).also { sub -> for (inner in entry.sub) add(sub, inner) })
    }
    for (entry in entries) add(group, entry)
    val context = com.intellij.ide.DataManager.getInstance().getDataContext(tree)
    val popup = j3.ui.selectPopup(null, group, context, showDisabled = true, icons = true)
    popup.show(RelativePoint(tree, java.awt.Point(x, y)))
    return popup
  }

  /** The target and the entry of [act] for [e]: the open menu's, or with a key the picked row's while the tree has the focus. */
  private fun resolve(act: FileAct, e: AnActionEvent): Pair<FileTarget, FileEntry>? {
    val menu = open
    if (menu != null && ActionPlaces.isPopupPlace(e.place)) return menu.second[act]?.let { menu.first to it }
    if (!tree.isFocusOwner) return null
    val target = host.picked() ?: return null
    val entry = filesMenu(target, host.facts(target), host.fileManager).flatMap { listOf(it) + it.sub }.firstOrNull { it.act == act } ?: return null
    return target to entry
  }

  /** One act: an entry of the menu and a key of the tree. */
  private inner class Act(private val act: FileAct) : WindowKeyAction(), RowIcon, RowTip {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override val rowIcon: javax.swing.Icon?
      get() = open?.second?.get(act)?.icon?.let { MenuIcons.of(it) } ?: MenuIcons.room

    override val tip: String? get() = open?.second?.get(act)?.why

    override fun update(e: AnActionEvent) {
      val found = resolve(act, e)
      found?.second?.text?.let { e.presentation.text = it }
      e.presentation.isVisible = found != null || !ActionPlaces.isPopupPlace(e.place)
      e.presentation.isEnabled = found != null && found.second.why == null
    }

    override fun actionPerformed(e: AnActionEvent) {
      val (target, entry) = resolve(act, e) ?: return
      if (entry.why != null) return
      host.run(act, target)
    }
  }

  /** A submenu: `New`, `Copy Path`, `Open In`. */
  private class Sub(entry: FileEntry) : DefaultActionGroup(entry.text, true), RowIcon {
    override val rowIcon: javax.swing.Icon = entry.icon?.let { MenuIcons.of(it) } ?: MenuIcons.room
  }

  /** For a dev run: the action of [act]. */
  internal fun actionOf(act: FileAct): AnAction = actions.getValue(act)
}
