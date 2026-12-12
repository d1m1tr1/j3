package j3.ui.right

/**
 * The question before Roll Back: it names the file, says that its changes since the last commit are lost and do
 * not go to the Trash, and that an agent works in the folder when one does (call 17).
 */
fun rollBackQuestion(name: String, busy: Boolean): Question = Question(
  "Roll back $name?",
  "Its changes since the last commit are lost. They do not go to the Trash." + if (busy) " An agent is working in this folder." else "",
  "Roll Back",
)
