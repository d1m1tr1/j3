package j3.diagram

/** The participants appear in the order of their first declaration or use. */
data class Sequence(val title: String?, val participants: List<Participant>, val steps: List<Step>, val numbered: Boolean = false)

data class Participant(val id: String, val name: String, val actor: Boolean)

sealed interface Step

data class Activate(val who: Int, val on: Boolean) : Step

enum class NotePlace { LEFT, RIGHT, OVER }

/** [a] and [b] are the same for a note about one participant. */
data class Note(val place: NotePlace, val a: Int, val b: Int, val text: String) : Step

data class Open(val word: String, val text: String) : Step
data class Divide(val word: String, val text: String) : Step
data object Close : Step

/** [on] activates the receiver. [off] deactivates the sender. */
data class Message(
  val from: Int, val to: Int, val text: String, val dashed: Boolean, val head: Head, val on: Boolean, val off: Boolean,
) : Step

private class Arrow(val token: String, val head: Head)

private val arrows = listOf(
  Arrow("-->>", Head.ARROW), Arrow("--x", Head.CROSS), Arrow("--)", Head.OPEN), Arrow("-->", Head.NONE),
  Arrow("->>", Head.ARROW), Arrow("-x", Head.CROSS), Arrow("-)", Head.OPEN), Arrow("->", Head.NONE),
)

/** Read a sequence diagram from its header to the last statement. */
fun readSequence(text: String, stop: Stop = Stop { false }): Read<Sequence> = SequenceReader().read(text, stop)

private class InvalidStep(val words: String) : RuntimeException(null, null, false, false)

private class SequenceReader {
  private val participants = ArrayList<Participant>()
  private val byId = HashMap<String, Int>()
  private val steps = ArrayList<Step>()
  private val blocks = ArrayDeque<Pair<String, Int>>()
  private var title: String? = null
  private var numbered = false

  fun read(text: String, stop: Stop): Read<Sequence> {
    val header = blockKind(text)
    if (header !is BlockKind.Drawn || header.kind != DiagramKind.SEQUENCE) return Read.Bad(listOf(Mistake(1, UNKNOWN_KIND)))
    val mistakes = ArrayList<Mistake>()
    for (statement in statements(text, header.line, header.rest, flowchart = false)) {
      stop.check()
      try {
        statement(statement.text, statement.line)
      }
      catch (bad: InvalidStep) {
        mistakes.add(Mistake(statement.line, bad.words))
        if (mistakes.size == MISTAKES_SHOWN) break
      }
    }
    if (blocks.isNotEmpty() && mistakes.size < MISTAKES_SHOWN) {
      val (word, line) = blocks.first()
      mistakes.add(Mistake(line, "the \"$word\" block that begins here has no end."))
    }
    return if (mistakes.isEmpty()) Read.Ok(Sequence(title, participants, steps, numbered)) else Read.Bad(mistakes)
  }

  private fun participant(id: String, name: String = id, actor: Boolean = false): Int {
    if (id.isEmpty() || name.isEmpty()) throw InvalidStep("the participant has no name.")
    return byId.getOrPut(id) {
      participants.add(Participant(id, labelText(name), actor))
      participants.lastIndex
    }
  }

  private fun statement(text: String, line: Int) {
    val word = text.takeWhile { !it.isWhitespace() }
    when {
      word == "actor" || word == "participant" -> {
        val rest = text.substring(word.length).trim()
        val id = rest.substringBefore(" as ").trim()
        participant(id, rest.substringAfter(" as ", id).trim(), actor = word == "actor")
      }
      word == "activate" || word == "deactivate" -> steps.add(Activate(participant(text.substring(word.length).trim()), word == "activate"))
      word.equals("note", ignoreCase = true) -> note(text.substring(word.length).trim())
      word == "autonumber" -> numbered = true
      word == "title" || text.startsWith("title:") -> title = labelText(text.removePrefix("title").removePrefix(":"))
      word in ignored -> return
      word in openers -> {
        blocks.addLast(word to line)
        if (word != "box") steps.add(Open(word, if (word == "rect") "" else labelText(text.substring(word.length))))
      }
      word in dividers -> {
        val parent = dividers.getValue(word)
        if (blocks.lastOrNull()?.first != parent) throw InvalidStep("\"$word\" stands outside an \"$parent\" block.")
        steps.add(Divide(word, labelText(text.substring(word.length))))
      }
      text == "end" -> {
        val block = blocks.removeLastOrNull() ?: throw InvalidStep("\"end\" has no block to close.")
        if (block.first != "box") steps.add(Close)
      }
      else -> message(text)
    }
  }

  private fun note(rest: String) {
    val colon = rest.indexOf(':')
    if (colon < 0) throw InvalidStep("the note has no \":\" before its text.")
    val where = rest.substring(0, colon).trim()
    val (place, names) = when {
      where.startsWith("left of ", ignoreCase = true) -> NotePlace.LEFT to where.substring(8)
      where.startsWith("right of ", ignoreCase = true) -> NotePlace.RIGHT to where.substring(9)
      where.startsWith("over ", ignoreCase = true) -> NotePlace.OVER to where.substring(5)
      else -> throw InvalidStep(BAD_NOTE_PLACE)
    }
    val first = names.substringBefore(',').trim()
    val last = names.substringAfter(',', first).trim()
    if (first.isEmpty() || last.isEmpty() || ',' in last || (place != NotePlace.OVER && ',' in names)) throw InvalidStep(BAD_NOTE_PLACE)
    steps.add(Note(place, participant(first), participant(last), labelText(rest.substring(colon + 1))))
  }

  private fun message(text: String) {
    for (i in text.indices) {
      if (text[i] != '-') continue
      val arrow = arrows.firstOrNull { text.startsWith(it.token, i) } ?: continue
      val sender = text.substring(0, i).trim()
      if (sender.isEmpty()) throw InvalidStep("the message has no sender.")
      var start = i + arrow.token.length
      val on = text.getOrNull(start) == '+'
      val off = text.getOrNull(start) == '-'
      if (on || off) start++
      val colon = text.indexOf(':', start)
      if (colon < 0) throw InvalidStep("the message has no \":\" before its text.")
      val receiver = text.substring(start, colon).trim()
      if (receiver.isEmpty()) throw InvalidStep("the message has no receiver.")
      val label = labelText(text.substring(colon + 1))
      steps.add(Message(participant(sender), participant(receiver), label, arrow.token.startsWith("--"), arrow.head, on, off))
      return
    }
    val piece = if (text.length > 40) takeWhole(text, 40) + "…" else text
    throw InvalidStep("j3 cannot read \"$piece\".")
  }

  private companion object {
    val ignored = setOf("links", "link", "properties", "create", "destroy")
    val openers = setOf("loop", "opt", "alt", "par", "critical", "break", "rect", "box")
    val dividers = mapOf("else" to "alt", "and" to "par", "option" to "critical")
    const val BAD_NOTE_PLACE = "j3 cannot read the place of the note."
  }
}
