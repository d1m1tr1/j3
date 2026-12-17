package j3.diagram

/** The participants appear in the order of their first declaration or use. */
data class Sequence(val title: String?, val participants: List<Participant>, val steps: List<Step>)

data class Participant(val id: String, val name: String, val actor: Boolean)

sealed interface Step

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

  fun read(text: String, stop: Stop): Read<Sequence> {
    val header = blockKind(text)
    if (header !is BlockKind.Drawn || header.kind != DiagramKind.SEQUENCE) return Read.Bad(listOf(Mistake(1, UNKNOWN_KIND)))
    val mistakes = ArrayList<Mistake>()
    for (statement in statements(text, header.line, header.rest, flowchart = false)) {
      stop.check()
      try {
        statement(statement.text)
      }
      catch (bad: InvalidStep) {
        mistakes.add(Mistake(statement.line, bad.words))
        if (mistakes.size == MISTAKES_SHOWN) break
      }
    }
    return if (mistakes.isEmpty()) Read.Ok(Sequence(null, participants, steps)) else Read.Bad(mistakes)
  }

  private fun participant(id: String, name: String = id, actor: Boolean = false): Int {
    if (id.isEmpty() || name.isEmpty()) throw InvalidStep("the participant has no name.")
    return byId.getOrPut(id) {
      participants.add(Participant(id, labelText(name), actor))
      participants.lastIndex
    }
  }

  private fun statement(text: String) {
    val word = text.takeWhile { !it.isWhitespace() }
    when (word) {
      "actor", "participant" -> {
        val rest = text.substring(word.length).trim()
        val id = rest.substringBefore(" as ").trim()
        participant(id, rest.substringAfter(" as ", id).trim(), actor = word == "actor")
      }
      else -> message(text)
    }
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
}
