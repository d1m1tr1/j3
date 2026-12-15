package j3.agents

/** The first words of the header lines that `agy models` may print. They are no model ids. */
private val HEADER_IDS = setOf("id", "model")

/**
 * The rows of `agy models`: one `id<TAB>label` per line. Any other line is no row. A row has an id with no space and no
 * control character, and a label, and the id is not a header word. Of a repeated id, the first row is kept.
 */
fun parseAgyModels(output: String): List<ModelChoice> {
  val rows = LinkedHashMap<String, ModelChoice>()
  for (line in output.lines()) {
    val text = line.trim()
    val tab = text.indexOf('\t')
    if (tab < 0) continue
    val id = text.substring(0, tab).trim()
    val label = text.substring(tab + 1).trim()
    if (id.isEmpty() || id.any { it.isWhitespace() || it.isISOControl() } || label.isEmpty() || id.lowercase() in HEADER_IDS) continue
    rows.putIfAbsent(id, ModelChoice(id, label))
  }
  return rows.values.toList()
}
