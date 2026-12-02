package j3.ui.windows

import com.intellij.openapi.util.IconLoader
import javax.swing.Icon

/** The icons j3 draws itself, after the boards. A stripe icon also has a 20 px file, which the platform picks itself. */
internal object J3Icons {
  private fun icon(name: String): Icon = IconLoader.getIcon("/icons/j3/$name.svg", J3Icons::class.java)

  val Threads: Icon = icon("threads")
  val Files: Icon = icon("files")
  val Artifacts: Icon = icon("artifacts")
  val Pulls: Icon = icon("pulls")
  val Terminal: Icon = icon("terminal")
  val GitLog: Icon = icon("gitLog")
  val Changes: Icon = icon("changes")
  val Details: Icon = icon("details")
  val Plan: Icon = icon("plan")
  val Notifications: Icon = icon("notifications")
  val AddToMessage: Icon = icon("addToMessage")
  val Locate: Icon = icon("locate")
  val Filter: Icon = icon("filter")
  val Refresh: Icon = icon("refresh")
  val Search: Icon = icon("search")
  val Settings: Icon = icon("settings")
  val Branch: Icon = icon("branch")
  val Stop: Icon = icon("stop")
  val NewThread: Icon = icon("newThread")
  val Comment: Icon = icon("comment")

  /** The header of the Plan window: the plan in a tab, and the drafts of the thread. */
  val OpenPlan: Icon = icon("openPlan")
  val PlanHistory: Icon = icon("planHistory")

  /** An arrow to the right: the next changed file, where a button has no room for its words. */
  val NextFile: Icon = icon("nextFile")

  /** A file of a type the platform does not know. Never the platform's question mark. */
  val Document: Icon = icon("document")

  /** The tab of a diff: `±`. */
  val Diff: Icon = icon("diff")
  val FolderSource: Icon = icon("folderSource")
  val FolderTest: Icon = icon("folderTest")
  val FolderOther: Icon = icon("folderOther")

  /** The filled folder of a row, in the colour of what the folder holds. */
  fun of(tone: j3.ui.right.FolderTone): Icon = when (tone) {
    j3.ui.right.FolderTone.SOURCE -> FolderSource
    j3.ui.right.FolderTone.TEST -> FolderTest
    j3.ui.right.FolderTone.OTHER -> FolderOther
  }

  /** The icon of the file called [name]: the icon of its type, and j3's plain document for a type the platform does not know. */
  fun ofFile(name: String): Icon {
    val type = com.intellij.openapi.fileTypes.FileTypeManager.getInstance().getFileTypeByFileName(name)
    return if (type is com.intellij.openapi.fileTypes.UnknownFileType) Document else type.icon ?: Document
  }

  /** The icon of the stripe button of [window]. */
  fun of(window: J3Window): Icon = when (window) {
    J3Window.THREADS -> Threads
    J3Window.FILES -> Files
    J3Window.ARTIFACTS -> Artifacts
    J3Window.PULLS -> Pulls
    J3Window.TERMINAL -> Terminal
    J3Window.GIT_LOG -> GitLog
    J3Window.USAGES -> Search
    J3Window.CHANGES -> Changes
    J3Window.PLAN -> Plan
    J3Window.DETAILS -> Details
    J3Window.NOTIFICATIONS -> Notifications
  }
}
