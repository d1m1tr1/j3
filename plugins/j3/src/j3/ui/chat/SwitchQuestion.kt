package j3.ui.chat

import j3.agents.AgentDefinition
import j3.agents.Recipient
import j3.agents.recipientOf
import j3.sessions.SwitchCommand
import j3.sessions.SwitchSeen
import j3.sessions.SwitchSent
import j3.sessions.switchWord

/** What ran when the question opened, so that its first row stays in its place when all of it has ended. */
internal enum class SwitchRan { NOTHING, REPLY, WORK }

/**
 * What stops when the user presses Switch. [reply], [subagents] and [commands] are what j3 stops, a command only when
 * j3 can. [ended] is the sentence that stands there when all that ran has ended; null while something runs.
 */
internal data class SwitchStops(val reply: Boolean, val subagents: Int, val commands: List<String>, val ended: String?) {
  /** All of it in one sentence, for a narrow window. */
  val sentence: String get() {
    if (ended != null) return ended
    val parts = listOfNotNull(
      if (reply) switchWord("stops.reply") else null, if (subagents > 0) switchWord("stops.subagents", subagents) else null,
      if (commands.isNotEmpty()) switchWord("stops.commands", commands.size) else null,
    )
    return if (parts.size < 2) parts.joinToString() else switchWord("stops.and", parts.dropLast(1).joinToString(", "), parts.last())
  }
}

/**
 * The question before a change of agent, in words (board `SwitchAgent`, S2). [stops] is null when nothing ran since it
 * opened, [keeps] when no command can outlive the change, and [mode] when the thread keeps its mode. [seen] is what the
 * words were made of: a press hands it back.
 */
internal data class SwitchQuestion(
  val agentId: String, val agentName: String, val stops: SwitchStops?, val keeps: String?, val sent: String, val notTold: String, val mode: String?,
  val seen: SwitchSeen,
  /** The command that [keeps] quotes, when it is about one. */
  val keepsCommand: String? = null,
) {
  val title: String get() = switchWord("ask.title", agentName)
}

/** What of [now] ran, on top of what ran [before]. */
internal fun ranBy(now: SwitchSeen, before: SwitchRan): SwitchRan = when {
  before == SwitchRan.REPLY || now.reply != null -> SwitchRan.REPLY
  before == SwitchRan.WORK || now.subagents > 0 || now.commands.any(SwitchCommand::knows) -> SwitchRan.WORK
  else -> SwitchRan.NOTHING
}

/** The question about a change to [to], from what is so now ([seen]). [ran] is what ran since the question opened ([ranBy]). */
internal fun switchQuestion(to: AgentDefinition, seen: SwitchSeen, ran: SwitchRan): SwitchQuestion {
  val (stopped, kept) = seen.commands.partition { it.knows }
  val runs = seen.reply != null || seen.subagents > 0 || stopped.isNotEmpty()
  val stops = if (!runs && ran == SwitchRan.NOTHING) null
              else SwitchStops(seen.reply != null, seen.subagents, stopped.map { it.text }, if (runs) null else switchWord(if (ran == SwitchRan.REPLY) "stops.replyEnded" else "stops.workEnded"))
  val keeps = when (kept.size) {
    0 -> null
    1 -> switchWord("keeps.one", kept.single().text)
    else -> switchWord("keeps.more", kept.size)
  }
  return SwitchQuestion(to.id, to.name, stops, keeps, sentWords(to, seen.sent), switchWord("notTold", to.name), seen.modeNote, seen, kept.singleOrNull()?.text)
}

/** What goes to the agent [to] with the next message, who gets it, and what the agent can look up. */
private fun sentWords(to: AgentDefinition, sent: SwitchSent): String {
  val recipient = recipientOf(to)
  val who = when (recipient) {
    is Recipient.Company -> recipient.name
    is Recipient.Service -> switchWord("to.service", recipient.agentName)
    is Recipient.Unknown -> recipient.agentName
  }
  val other = sent.continues?.let { sent.continuesTitle }
  val goes = when {
    !sent.any && sent.continues != null -> switchWord("sent.other", who, other.orEmpty())
    !sent.any -> switchWord("sent.none")
    !sent.omitted -> switchWord("sent.all", who)
    sent.first && sent.plan -> switchWord("sent.firstPlan", who)
    sent.first -> switchWord("sent.first", who)
    sent.plan -> switchWord("sent.plan", who)
    else -> switchWord("sent.latest", who)
  }
  return listOfNotNull(
    goes,
    if (sent.any && sent.continues != null) switchWord("sent.otherToo", other.orEmpty()) else null,
    if (sent.terminal) switchWord("sent.terminal") else null,
    if (recipient is Recipient.Unknown && (sent.any || sent.continues != null)) switchWord("sent.unknown", to.name) else null,
    switchWord(if (sent.notes) "sent.looksUpNotes" else "sent.looksUp", to.name),
  ).joinToString(" ")
}

/** Who got the conversation, for the line over it: `Sent to …`. */
internal fun sentTo(to: AgentDefinition): String = when (val recipient = recipientOf(to)) {
  is Recipient.Company -> recipient.name
  is Recipient.Service -> switchWord("to.serviceName", recipient.agentName)
  is Recipient.Unknown -> recipient.agentName
}
