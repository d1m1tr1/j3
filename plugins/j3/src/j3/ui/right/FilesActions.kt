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

    /** Whether more than one row is picked. The keys then do nothing: an act is about one row. */
    fun several(): Boolean = false

    /** What is known for the menu of [target], from memory alone. */
    fun facts(target: FileTarget): MenuFacts

    /** Does [act] on [target]. */
    fun run(act: FileAct, target: FileTarget)

    /** The top row of the one folder shown; null for several. */
    fun top(): FileTarget?

    /** Says [text] in the line under the tree. */
    fun say(text: String)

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

  /** What [act] does for [e]: the open menu's entry, or with a key what [keyAct] says while the tree itself has the focus. */
  private fun resolve(act: FileAct, e: AnActionEvent): KeyAct {
    val menu = open
    if (menu != null && ActionPlaces.isPopupPlace(e.place)) {
      val entry = menu.second[act] ?: return KeyAct.Pass
      return if (entry.why == null) KeyAct.Run(menu.first, act) else KeyAct.Say(entry.why)
    }
    if (!tree.isFocusOwner) return KeyAct.Pass
    if (host.several()) return KeyAct.Say(j3.ui.dropWord("several"))
    return keyAct(act, host.picked(), host.top(), host::facts)
  }

  /** One act: an entry of the menu and a key of the tree. */
  private inner class Act(private val act: FileAct) : WindowKeyAction(), RowIcon, RowTip {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override val rowIcon: javax.swing.Icon?
      get() = open?.second?.get(act)?.icon?.let { MenuIcons.of(it) } ?: MenuIcons.room

    override val tip: String? get() = open?.second?.get(act)?.why

    override fun update(e: AnActionEvent) {
      val popup = ActionPlaces.isPopupPlace(e.place)
      val entry = open?.second?.get(act)
      if (popup) entry?.text?.let { e.presentation.text = it }
      e.presentation.isVisible = !popup || entry != null
      // In the menu a dim entry is off; with a key a dim one still takes the key, and says why.
      e.presentation.isEnabled = when (val does = resolve(act, e)) {
        is KeyAct.Run -> true
        is KeyAct.Say -> !popup
        KeyAct.Pass -> false
      }
    }

    override fun actionPerformed(e: AnActionEvent) {
      when (val does = resolve(act, e)) {
        is KeyAct.Run -> host.run(act, does.target)
        is KeyAct.Say -> host.say(does.text)
        KeyAct.Pass -> {}
      }
    }
  }

  /** A submenu: `New`, `Copy Path`, `Open In`. */
  private class Sub(entry: FileEntry) : DefaultActionGroup(entry.text, true), RowIcon {
    override val rowIcon: javax.swing.Icon = entry.icon?.let { MenuIcons.of(it) } ?: MenuIcons.room
  }

  /** For a dev run: the action of [act]. */
  internal fun actionOf(act: FileAct): AnAction = actions.getValue(act)
}
