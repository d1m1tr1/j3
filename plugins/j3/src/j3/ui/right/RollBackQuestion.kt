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
