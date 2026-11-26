package j3.worktrees

private const val MAX_LENGTH = 40

/**
 * A short name made from what the user typed, safe to use as a folder and a branch name: lower-case letters, digits
 * and single dashes. Only the first line counts, and a long one is cut between words.
 */
fun slug(text: String): String {
  val words = text.lineSequence().firstOrNull().orEmpty().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
  if (words.isEmpty()) return "thread"
  if (words.length <= MAX_LENGTH) return words
  val cut = words.substring(0, MAX_LENGTH)
  val endsOnWord = words[MAX_LENGTH] == '-'
  val lastDash = cut.lastIndexOf('-')
  return (if (endsOnWord || lastDash <= 0) cut else cut.substring(0, lastDash)).trim('-')
}
