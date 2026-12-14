package j3.ui.right

/**
 * The question before Roll Back: it names the file, says that its changes since the last commit go, that j3 keeps a
 * copy of them first and that Undo in the line under the files puts them back, and that an agent works in the folder
 * when one does (call 17).
 */
fun rollBackQuestion(name: String, busy: Boolean): Question = Question(
  "Roll back $name?",
  "Its changes since the last commit go. j3 keeps a copy of them first: Undo, under the files, puts them back." + if (busy) " An agent is working in this folder." else "",
  "Roll Back",
)

/** At most three names of [paths], each its last name, then how many more: `a.md, b.md and 4 more`. */
private fun someNames(paths: List<String>): String {
  val names = paths.map { j3.git.lineOf(it.substringAfterLast('/'), 120) }
  return when {
    names.size <= 1 -> names.joinToString()
    names.size <= 3 -> names.dropLast(1).joinToString(", ") + " and " + names.last()
    else -> names.take(3).joinToString(", ") + " and ${names.size - 3} more"
  }
}

/**
 * The question before a folder's Roll Back… (issue #46): the folder, the count, at most three names and how many
 * more, that their changes are lost, that j3 keeps a copy and Undo puts them back, that new files stay, the files
 * staged as new that stay ([newStay], ruling 4), and that an agent works in the folder when one does.
 */
fun folderRollBackQuestion(folder: String, files: List<String>, newStay: List<String>, busy: Boolean): Question {
  val name = j3.git.lineOf(folder.trimEnd('/').substringAfterLast('/'), 120)
  return Question(
    "Roll back ${files.size} ${if (files.size == 1) "file" else "files"} of $name?",
    (if (files.size == 1) "${someNames(files)} goes back to the last commit, and its changes are lost. j3 keeps a copy of it first: Undo, under the files, puts it back. "
     else "${someNames(files)} go back to the last commit, and their changes are lost. j3 keeps a copy of them first: Undo, under the files, puts them back. ") +
    "New files stay as they are." + (if (newStay.isEmpty()) "" else " Stay as they are: ${someNames(newStay)}.") + if (busy) " An agent is working in this folder." else "",
    "Roll Back",
  )
}

/** The Files line after a folder's roll back: `Rolled back 5 files of docs.`, and the files that changed meanwhile and were [left]. */
fun folderRolledLine(folder: String, done: Int, left: List<String>, stopped: String? = null, total: Int = done + left.size): String {
  val name = j3.git.lineOf(folder.trimEnd('/').substringAfterLast('/'), 120)
  val leftWords = if (left.isEmpty()) "" else " ${someNames(left)} changed while the question was open, so j3 left ${if (left.size == 1) "it" else "them"}."
  if (stopped != null) return "Rolled back $done of $total ${if (total == 1) "file" else "files"} of $name.$leftWords Then it stopped: $stopped"
  return "Rolled back $done ${if (done == 1) "file" else "files"} of $name.$leftWords"
}

/** The Files line after Undo of a folder's roll back of [count] files: the files it could not put back are [left]. */
fun undoneLine(folder: String, count: Int, left: List<String>): String {
  val name = j3.git.lineOf(folder.trimEnd('/').substringAfterLast('/'), 120)
  return if (left.isEmpty()) "Put back the changes of $count ${if (count == 1) "file" else "files"} of $name."
  else "Put back ${count - left.size} of $count files of $name. j3 could not put back ${someNames(left)}: they changed since."
}
