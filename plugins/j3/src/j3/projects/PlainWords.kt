package j3.projects

/*
 * Whether a long run of letters, digits, `-` and `_` in a path is a name of plain words (#128). A key is as long as such a
 * name, so that its length alone does not tell them apart: what its parts are made of does.
 */

private val PART = Regex("[-_]+")
private val SIZE = Regex("[0-9]{1,4}x[0-9]{0,4}")
/** A word in small letters, with a capital before it or not; one in capitals; a number. */
private val PIECE = Regex("[A-Z]?[a-z]+|[A-Z]+(?![a-z])|[0-9]+")

/** For each letter from `a` on, the letters that follow it in ordinary English words. A random key soon has a pair that is not here. */
private val FOLLOWERS = listOf(
  "abcdefghiklmnprstuvwxyz", "abcefijlmnoprstuy", "acdefhiklmoprstuy", "abcdefgijklmnoprstuvwxy", "abcdefghijklmnopqrstuvwxy",
  "abcdefilmnoprstuy", "abdefghiklmnoprstuvwy", "abcdefhilmopqrstuy", "abcdefgiklmnoprstuvxz", "abceiosu",
  "abdefghilmnoprstu", "abcdefghiklmoprstuvwy", "abcdefiklmnopstuvy", "abcdefghijklmnopqrstuvwy", "abcdefgijklmnoprstuvwxyz",
  "abcdeghiklmnoprstuvwy", "lu", "abcdefghiklmnoprstuvwy", "abcdefhiklmnopqrstuvwxy", "abcdefghiklmnoprstuvwy",
  "abcdefgilmnoprst", "acegiotuy", "abcdefhiklmnoprstuw", "abcefhilpst", "abcdefhilmnoprstuw",
  "aeio",
)

private const val LONGEST_WORD = 20
/** `2026-12-25` has three, and a size or a version may follow. */
private const val MOST_NUMBERS = 6
/** Parts such as `j3` or `v10`: a key in groups has many of them. */
private const val MOST_MIXED = 2

/** Whether [run] is made of words and a few numbers, such as `2026-12-25-every-agent-design` or `ThreadArtifactsServiceTest`. */
internal fun isPlainWords(run: String): Boolean {
  var words = 0
  var letters = 0
  var numbers = 0
  var mixed = 0
  for (part in run.split(PART).filter { it.isNotEmpty() }) {
    val pieces = PIECE.findAll(part).map { it.value }.toList()
    val (digits, texts) = pieces.partition { it[0] in '0'..'9' }
    // A year, a day, a number of an issue, or a whole date.
    if (digits.any { it.length > 4 && it.length != 8 }) return false
    if (texts.isEmpty() || SIZE.matches(part)) {
      numbers++
      continue
    }
    if (digits.isNotEmpty()) mixed++
    // Words joined by capitals: most of the part is in words of some length.
    if (pieces.size > 1 && part.length > 8 && texts.filter { it.length >= 3 }.sumOf { it.length } * 10 < part.length * 7) return false
    for (text in texts) {
      if (text.length > LONGEST_WORD || !readsAsAWord(text.lowercase())) return false
      if (text.length >= 3) {
        words++
        letters += text.length
      }
    }
  }
  return words >= 2 && letters >= 10 && numbers <= MOST_NUMBERS && mixed <= MOST_MIXED
}

private fun readsAsAWord(text: String): Boolean = text.zipWithNext().all { (one, next) -> next in FOLLOWERS[one - 'a'] }
