package j3.threads

/** What begins the line that keeps an agent in its folder. */
const val STAY_MARK = "[j3] Stay in "

/** Whether the system named [osName] is macOS. */
fun isMac(osName: String): Boolean = osName.startsWith("Mac", ignoreCase = true)

/**
 * What every agent is told with the first message of a thread: to stay in its folder. A command that walks the disk
 * reaches folders that macOS guards, and macOS then asks the user in j3's name. [inProject] is false for a thread
 * with no project. Only on a [mac] the text names macOS.
 */
fun stayNote(inProject: Boolean, mac: Boolean): String =
  "$STAY_MARK${if (inProject) "the project folder" else "this folder"}. " +
  "Do not search the whole disk, the home folder or other volumes (for example \"find /\" or \"find ~\")" +
  (if (mac) ": macOS then asks the user to let j3 into private folders. " else ". ") +
  "If you need something outside, name the exact path or ask the user."

/**
 * What of [words] goes in front of the message [text], as [notesFor] says it of the notes: when the agent was never
 * [told], and again when it is [due]. A command of the agent's own (`/…`) takes nothing in front of it.
 */
fun stayFor(text: String, told: Boolean, due: Boolean, words: String): String? =
  words.takeIf { !text.trimStart().startsWith("/") && (!told || due) }
