package j3.ui.right

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.impl.ActionButton
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.util.ui.UIUtil
import j3.palette.PalettePopup
import j3.ui.windows.J3Icons
import j3.ui.windows.J3Window
import j3.workspace.J3Workspace
import javax.swing.Icon
import javax.swing.SwingUtilities

/** Whether the files of Changes are listed in groups, one for each folder. Kept for the application; on at first. */
internal const val CHANGES_GROUPED_KEY = "j3.changes.grouped"

internal fun changesGrouped(): Boolean = com.intellij.ide.util.PropertiesComponent.getInstance().getBoolean(CHANGES_GROUPED_KEY, true)

/** The diff tab that an action is about: the one the focus is in, or the one in front in the editor area. */
internal fun diffTabOf(e: AnActionEvent): j3.ui.diff.DiffTab? {
  val focused = e.getData(PlatformCoreDataKeys.CONTEXT_COMPONENT)
  generateSequence(focused) { it.parent }.firstNotNullOfOrNull { it as? j3.ui.diff.DiffTab }?.let { return it }
  val project = e.project?.takeIf { J3Workspace.isWorkspace(it) } ?: return null
  return project.getService(j3.ui.diff.DiffTabs::class.java)?.front()
}

/** The place of the icon buttons of the toolbar of a diff tab. */
internal const val CHANGES_TOOLBAR = "j3.Changes"

/** The picture of the icon name [name] of an [ActionView]. */
internal fun changesIcon(name: String): Icon = when (name) {
  "previous" -> AllIcons.Actions.PreviousOccurence
  "next" -> AllIcons.Actions.NextOccurence
  "comment" -> J3Icons.Comment
  "openInEditor" -> AllIcons.Actions.EditSource
  "collapse" -> AllIcons.Actions.Collapseall
  "expand" -> AllIcons.Actions.Expandall
  "options" -> AllIcons.General.GearPlain
  "refresh" -> J3Icons.Refresh
  "group" -> AllIcons.Actions.GroupByPackage
  "expandAll" -> AllIcons.Actions.Expandall
  "collapseAll" -> AllIcons.Actions.Collapseall
  else -> AllIcons.General.Warning
}

/** The key of each action in [ids] as the keymap in use has it, as text. An action with no key is left out. */
internal fun changesShortcuts(ids: List<String>): Map<String, String> = ids.mapNotNull { id ->
  val action = ActionManager.getInstance().getAction(id) ?: return@mapNotNull null
  KeymapUtil.getFirstKeyboardShortcutText(action).takeIf { it.isNotBlank() }?.let { id to it }
}.toMap()

/**
 * One icon button of the toolbar. It runs the action that `plugin.xml` registers under [id], and it shows what
 * the [ActionView] of that action says. The tooltip is the text of the view, with nothing added.
 */
internal class ChangesIconButton(val id: String, action: AnAction) :
  ActionButton(action, action.templatePresentation.clone(), CHANGES_TOOLBAR, ActionToolbar.DEFAULT_MINIMUM_BUTTON_SIZE) {
  /** The view says the key itself. */
  override fun getShortcutText(): String? = null

  fun show(view: ActionView) {
    presentation.icon = changesIcon(view.icon)
    presentation.setText(view.hover, false)
    presentation.isEnabled = view.enabled
  }
}

/** The Changes window that an action is about: the one the focus is in, or the one of the project when it is shown. */
private fun changesTabOf(e: AnActionEvent): ChangesTab? {
  val focused = e.getData(PlatformCoreDataKeys.CONTEXT_COMPONENT)
  generateSequence(focused) { it.parent }.firstNotNullOfOrNull { it as? ChangesTab }?.let { return it }
  val project = e.project?.takeIf { J3Workspace.isWorkspace(it) } ?: return null
  val window = ToolWindowManager.getInstance(project).getToolWindow(J3Window.CHANGES.id)?.takeIf { it.isVisible } ?: return null
  return UIUtil.findComponentOfType(window.component, ChangesTab::class.java)
}

/**
 * An action of the header of Changes. Its button says what [changesHeaderActions] says for it. The platform adds
 * the key of the action to the tooltip itself.
 */
internal abstract class ChangesHeaderAction(private val id: String) : DumbAwareAction() {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  final override fun update(e: AnActionEvent) {
    val tab = changesTabOf(e)
    val view = tab?.headerView(id)
    // A header with no room for the icons has them in its menu ([ChangesMenuAction]): a key still runs the action.
    e.presentation.isVisible = view != null && (tab.headerShown() == HeaderShown.ICONS || e.place != com.intellij.openapi.actionSystem.ActionPlaces.TOOLWINDOW_TITLE)
    e.presentation.isEnabled = view?.enabled == true
    if (view != null) {
      e.presentation.icon = changesIcon(view.icon)
      e.presentation.text = view.hover
      com.intellij.openapi.actionSystem.Toggleable.setSelected(e.presentation, id == CHANGES_GROUP && tab.grouped)
    }
  }

  final override fun actionPerformed(e: AnActionEvent) {
    val tab = changesTabOf(e) ?: return
    if (tab.headerView(id)?.enabled == true) tab.performHeader(id)
  }
}

/**
 * An action of the header of Changes as an entry of the menu of the window. It is there only while the header has
 * no room for the icons ([headerFits]), and it does what the icon does.
 */
internal class ChangesMenuAction(private val id: String) : DumbAwareAction(), com.intellij.openapi.actionSystem.Toggleable {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  override fun update(e: AnActionEvent) {
    // The tab that is there now: the menu of the window outlives the content it was made with.
    val tab = changesTabOf(e)
    val view = tab?.headerView(id)
    e.presentation.isVisible = view != null && tab.headerShown() == HeaderShown.MENU
    e.presentation.isEnabled = view?.enabled == true
    if (view != null) {
      e.presentation.text = view.tooltip
      e.presentation.description = view.hover
      com.intellij.openapi.actionSystem.Toggleable.setSelected(e.presentation, id == CHANGES_GROUP && tab.grouped)
    }
  }

  override fun actionPerformed(e: AnActionEvent) {
    val tab = changesTabOf(e) ?: return
    if (tab.headerView(id)?.enabled == true) tab.performHeader(id)
  }
}

internal class RefreshChangesAction : ChangesHeaderAction(CHANGES_REFRESH)
internal class GroupChangesAction : ChangesHeaderAction(CHANGES_GROUP), com.intellij.openapi.actionSystem.Toggleable
internal class ExpandAllChangesAction : ChangesHeaderAction(CHANGES_EXPAND_ALL)
internal class CollapseAllChangesAction : ChangesHeaderAction(CHANGES_COLLAPSE_ALL)

/**
 * An action of the toolbar of a diff tab. The tab decides whether it runs: see [changesActions] and
 * [changesActionRuns]. The palette and a button reach the tab that is in front. A key reaches it with the focus
 * inside it. The ids say Changes: the diff was a part of that window before it was a tab, and the keys stay.
 */
internal abstract class ChangesAction(private val id: String) : DumbAwareAction() {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  private fun tab(e: AnActionEvent): j3.ui.diff.DiffTab? = diffTabOf(e)

  private fun runs(tab: j3.ui.diff.DiffTab, e: AnActionEvent): Boolean {
    val focused = e.getData(PlatformCoreDataKeys.CONTEXT_COMPONENT)
    return changesActionRuns(
      tab.actionView(id), byName = e.place == CHANGES_TOOLBAR || e.place == PalettePopup.PLACE,
      focusInChanges = focused != null && SwingUtilities.isDescendingFrom(focused, tab), typing = tab.isTyping(focused),
    )
  }

  final override fun update(e: AnActionEvent) {
    val tab = tab(e)
    e.presentation.isVisible = tab?.actionView(id) != null
    e.presentation.isEnabled = tab != null && runs(tab, e)
  }

  final override fun actionPerformed(e: AnActionEvent) {
    val tab = tab(e) ?: return
    // The key can come between an update and now.
    if (runs(tab, e)) tab.perform(id)
  }
}

internal class PreviousChangeAction : ChangesAction(CHANGES_PREVIOUS)
internal class NextChangeAction : ChangesAction(CHANGES_NEXT)
internal class CommentOnLinesAction : ChangesAction(CHANGES_COMMENT)
internal class OpenChangeInEditorAction : ChangesAction(CHANGES_OPEN)
internal class CollapseUnchangedAction : ChangesAction(CHANGES_COLLAPSE)
internal class DiffOptionsAction : ChangesAction(CHANGES_OPTIONS)
