package j3.ui

private val statusWords by lazy { java.util.ResourceBundle.getBundle("messages.J3Status") }

internal fun statusWord(key: String): String = statusWords.getString(key)

/** What is in front in the editor area, as the bottom bar says it. */
sealed interface Front {
  /** A thread's conversation. [turns] is how many messages started a turn; [planning] says the thread is in plan mode. */
  data class Thread(val project: String, val title: String, val turns: Int, val planning: Boolean) : Front

  /**
   * A file or a diff of one. [path] is absolute. [folder] is the folder of the thread the windows are about and
   * [project] its project's name; both null when there is no such thread.
   */
  data class File(val project: String?, val folder: String?, val path: String, /** What kind of file it is, as the platform names it: `Markdown`. Null for a page that is no file. */ val type: String? = null) : Front
}

/**
 * Where the user is, part by part: `j3 › Fix paste into composer › turn 2` for a thread, `j3 › src › j3 › Composer.kt`
 * for a file of the thread's folder. A thread in plan mode says `planning` in place of the turn, and a thread before
 * its first turn says neither. A file of another place is said by its own path. Nothing in front gives no parts.
 */
fun breadcrumb(front: Front?, home: String = System.getProperty("user.home")): List<String> = when (front) {
  null -> emptyList()
  is Front.Thread -> listOfNotNull(
    front.project, front.title,
    when {
      front.planning -> "planning"
      front.turns > 0 -> "turn ${front.turns}"
      else -> null
    },
  )
  is Front.File -> {
    val folder = front.folder?.trimEnd('/')
    val names = { path: String -> path.split('/').filter { it.isNotEmpty() } }
    when {
      folder != null && front.project != null && front.path.startsWith("$folder/") -> listOf(front.project) + names(front.path.removePrefix("$folder/"))
      front.path.startsWith("$home/") -> listOf("~") + names(front.path.removePrefix("$home/"))
      else -> names(front.path)
    }
  }
}

/**
 * What the thread in front does or waits for, after where the user is: `Running bazel test · 7m`, the words of its
 * row in the list ([ThreadsPanelState.doing]). Empty for a file or nothing in front, and for a thread that does nothing.
 */
fun doingShown(frontThreadId: String?, doing: Map<String, String>): String = frontThreadId?.let { doing[it] }.orEmpty()

/** The first word of what a thread does ([doingShown]), and nothing after it: all that is kept for a dev command to say, since the rest can be a command. */
fun doingWord(does: String): String = does.substringBefore(' ')

/** The parts of [breadcrumb] as one line. */
fun breadcrumbText(parts: List<String>): String = parts.joinToString(" › ")

/** The kind of the file in front, as board 3 says it: `Markdown`. Empty for a thread, for a page that is no file, and for nothing. */
fun fileTypeText(front: Front?): String = (front as? Front.File)?.type.orEmpty()

/** The word for a file's type named [name]; none for a type the platform does not know ([known] is false). */
fun typeWord(name: String, known: Boolean): String? = name.trim().takeIf { known && it.isNotEmpty() }

/** `1 needs you`, `2 need you`; empty for none, and then it is not shown. */
fun needsYouText(count: Int): String = when {
  count <= 0 -> ""
  count == 1 -> "1 needs you"
  else -> "$count need you"
}

/** `2 working`; empty for none, and then it is not shown. */
fun workingText(count: Int): String = if (count <= 0) "" else "$count working"

/** `Context 16%` for the thread in front; empty while its agent has not said how full the context is. */
fun contextText(percent: Int?): String = if (percent == null) "" else "Context $percent%"

/**
 * How full the context is, for the bar: of the thread [frontThreadId], whose conversation is in front, when [state]
 * is about that thread. Null for a file or nothing in front, and while the windows are still about the thread before.
 */
fun contextShown(frontThreadId: String?, state: j3.ui.panel.ThreadPanelState?): Int? =
  state?.takeIf { frontThreadId != null && it.threadId == frontThreadId }?.context?.percent

/** The platform's widgets the boards draw, on a file tab: the caret's place, the line ends, the encoding, the lock. And the mark of an internal error. */
private val PLATFORM_WIDGETS = setOf("Position", "LineSeparator", "Encoding", "ReadOnlyAttribute", "FatalError")

/** Whether the bottom bar of the j3 window has the widget [id]: j3's own, and the few of the platform that the boards draw. */
fun keptWidget(id: String): Boolean = id.startsWith("j3.") || id in PLATFORM_WIDGETS

/**
 * A file on disk in front, at [path], of the kind [type]. It says the project and the folder of whom its tab
 * belongs to ([owner]), not of whatever thread the windows are about ([thread], with its [project] name and
 * [folder]; [aboutThread] is false when they are about none).
 */
fun fileFront(path: String, type: String?, thread: String?, project: String?, folder: String?, aboutThread: Boolean, owner: j3.ui.files.Owner?): Front.File =
  // With the windows about no thread, a file opened for a project alone is of no thread either: the two are not the same nobody.
  if (owner != null && (!aboutThread || owner.threadId != thread)) Front.File(owner.project.trimEnd('/').substringAfterLast('/').ifEmpty { owner.project }, owner.folder, path, type = type)
  else Front.File(project, folder, path, type = type)
