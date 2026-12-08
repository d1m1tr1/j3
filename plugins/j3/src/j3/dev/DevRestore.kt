package j3.dev

/** A setting that a dev command changed: its [key] and the [value] it had before, null when it had none. */
data class Prior(val key: String, val value: String?)

private const val UNSET = "unset"
private const val SET = "set:"

/** The record [lines] with the earlier [value] of [key] added. The first value of a key is kept: a second change must not hide what the user had. */
fun withPrior(lines: List<String>, key: String, value: String?): List<String> =
  if (lines.any { it.substringBefore('=') == key }) lines else lines + "$key=${if (value == null) UNSET else SET + value}"

/** The earlier values that the record [lines] holds. A line that is not of the form `key=unset` or `key=set:value` is left out. */
fun priorsOf(lines: List<String>): List<Prior> = lines.mapNotNull { line ->
  val key = line.substringBefore('=', "").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
  val rest = line.substringAfter('=')
  when {
    rest == UNSET -> Prior(key, null)
    rest.startsWith(SET) -> Prior(key, rest.removePrefix(SET))
    else -> null
  }
}
