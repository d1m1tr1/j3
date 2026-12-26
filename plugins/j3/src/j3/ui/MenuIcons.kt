package j3.ui

import com.intellij.openapi.util.IconLoader
import javax.swing.Icon

/**
 * The line icon (16 px, after board `ProjectMenuIcons`) of a menu row that says [words]; null for a row that has none.
 * The name is a file of `icons/j3/menu`.
 */
fun menuIcon(words: String): String? = MENU_ICONS[words]

private val MENU_ICONS: Map<String, String> = mapOf(
  // The project menu and the workspace menu (board `ProjectMenuIcons`).
  "All projects" to "grid", "Add Project…" to "plus", "Remove from Workspace" to "minus",
  "Remove from j3" to "removeProject", "Remove from j3…" to "removeProject", "Project Commands…" to "cmd", "About j3" to "info",
  "Open in New Window" to "window", "All Workspaces…" to "grid", "New Workspace…" to "plus", "Open a Folder…" to "folder",
  "Clone Repository…" to "clone", "Rename…" to "rename", "Delete Workspace…" to "delete",
  // The thread row menu.
  "Rename" to "rename", "Pin" to "pin", "Unpin" to "pin", "Mark Unread" to "unread", "Mark Read" to "read", "Colour label" to "label", "Copy" to "copy",
  "Thread link" to "link", "Folder path" to "folder", "Branch" to "clone", "Agent session id" to "hash", "Settle" to "settle",
  "Reopen" to "reopen", "Archive" to "archive", "New Thread on This Branch" to "clone", "Continue in New Thread" to "continue", "Continue in Terminal" to "terminal", "Delete…" to "delete",
  // The Artifacts row menu.
  "Open" to "open", "Open Source" to "cmd", "Show in Thread" to "continue", "Send to thread…" to "send", "Ask another thread…" to "send",
  "Copy Path" to "copy", "Open the thread" to "continue", "Copy link" to "link",
)

/** j3's line icons of menus, by the names [menuIcon] gives. The current workspace's is `stackCurrent`, in the text colour. */
internal object MenuIcons {
  private val loaded = java.util.concurrent.ConcurrentHashMap<String, Icon>()

  fun of(name: String): Icon = loaded.computeIfAbsent(name) { IconLoader.getIcon("/icons/j3/menu/$it.svg", MenuIcons::class.java) }

  /** The room of an icon, for a row of a menu with icons that has none of its own. */
  val room: Icon = com.intellij.util.ui.EmptyIcon.create(16)
}
