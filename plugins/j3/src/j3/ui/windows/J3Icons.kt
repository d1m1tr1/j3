package j3.ui.windows

import com.intellij.openapi.util.IconLoader
import javax.swing.Icon

/** The icons j3 draws itself, after the boards. A stripe icon also has a 20 px file, which the platform picks itself. */
internal object J3Icons {
  private fun icon(name: String): Icon = IconLoader.getIcon("/icons/j3/$name.svg", J3Icons::class.java)

  val Threads: Icon = icon("threads")
  val Files: Icon = icon("files")
  val Terminal: Icon = icon("terminal")
  val GitLog: Icon = icon("gitLog")
  val Changes: Icon = icon("changes")
  val Details: Icon = icon("details")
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

  /** The icon of the stripe button of [window]. */
  fun of(window: J3Window): Icon = when (window) {
    J3Window.THREADS -> Threads
    J3Window.FILES -> Files
    J3Window.TERMINAL -> Terminal
    J3Window.GIT_LOG -> GitLog
    J3Window.CHANGES -> Changes
    J3Window.DETAILS -> Details
    J3Window.NOTIFICATIONS -> Notifications
  }
}
