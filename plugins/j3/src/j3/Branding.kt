package j3

/**
 * The names of other products that j3 does not carry, each with the way it is looked for. `IDEA` is looked for as a
 * word in capitals: "idea" is also an English word. `Rebased` is looked for with its capital: "rebased" is what git
 * does to a branch.
 */
private val FOREIGN_NAMES: List<Pair<String, Regex>> = listOf(
  "IntelliJ" to Regex("intellij", RegexOption.IGNORE_CASE),
  "JetBrains" to Regex("jetbrains", RegexOption.IGNORE_CASE),
  "IDEA" to Regex("\\bIDEA\\b"),
  // Also by the address of its repository, which does not say the name.
  "Rebased" to Regex("\\bRebased\\b|detachhead"),
)

/** The names of other products that [text] carries: IntelliJ, JetBrains, IDEA, Rebased. Empty when it carries none. */
fun foreignNames(text: String): List<String> = FOREIGN_NAMES.filter { (_, pattern) -> pattern.containsMatchIn(text) }.map { it.first }
