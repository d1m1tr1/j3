package j3.ui.details

import j3.sessions.EndedBy
import j3.sessions.LiveEntry
import j3.sessions.LiveKind
import j3.sessions.LiveState
import j3.sessions.LiveWorkState
import j3.sessions.Owner
import j3.sessions.StopFailure
import j3.threads.plainLine
import j3.ui.chat.StopLook

/** The state mark of an item: the ring of a command that runs, the dashed circle of a subagent that runs, the closed ring, the failed one. */
enum class ItemMark { Ring, Dashed, Closed, Failed }

/** The tone of a part of an item's end: `inkMuted`, `ink` (Stopped), `danger` (Failed). */
enum class EndTone { Muted, Ink, Danger }

/** One part of an item's end at rest, joined to the next with ` · `. */
data class EndPart(val text: String, val tone: EndTone = EndTone.Muted)

/** A line under an item that says what a Stop did: in `inkMuted`, or in `warning`. */
data class Notice(val text: String, val warning: Boolean)

/** The groups of Details › Now (#79 Call 10). */
enum class LiveGroup { Reply, Background, Ended }

/** The words of a group head. */
internal fun groupHead(group: LiveGroup): String = detailsText(
  when (group) {
    LiveGroup.Reply -> "live.group.reply"
    LiveGroup.Background -> "live.group.background"
    LiveGroup.Ended -> "live.group.ended"
  },
)

/** The line of an empty Background group. */
internal val LIVE_EMPTY_LINE: String get() = detailsText("live.empty")

/**
 * One item of live work as Details draws it (board #79 L2 to L4, Call 9): its [mark], [what] on one line (`code`
 * for a command), the [end] at rest, the [said] name, its Stop ([stop] null when it does not live) with its tooltip
 * [stopTip], the [note] of its fold and the [notice] under it.
 */
data class LiveItem(
  val key: String, val kind: LiveKind, val mark: ItemMark, val what: String, val code: Boolean, val ended: Boolean,
  val end: List<EndPart>, val said: String, val stop: StopLook?, val stopTip: String, val note: String?, val notice: Notice?,
  val showSaid: String, val stopSaid: String, val toolKey: String, val parentKey: String?, val entry: LiveEntry,
)

/** What the groups of Details › Now hold now. A null group is not drawn. */
data class LiveGroups(
  val reply: Boolean, val background: List<LiveItem>?, val ended: List<LiveItem>?, val emptyLine: Boolean, val header: String?, val headerLine: String?,
)

/** How long something ran, as an item says it: `41s`, `14m 02s`, `1h 05m`. */
internal fun liveDuration(ms: Long): String {
  val s = (ms / 1000).coerceAtLeast(0)
  return when {
    s < 60 -> "${s}s"
    s < 3600 -> "${s / 60}m ${(s % 60).toString().padStart(2, '0')}s"
    else -> "${s / 3600}h ${(s % 3600 / 60).toString().padStart(2, '0')}m"
  }
}

/** How long something ran, as it is said: `41 seconds`, `14 minutes`, `1 hour 5 minutes`. */
internal fun liveDurationSaid(ms: Long): String {
  val s = (ms / 1000).coerceAtLeast(0)
  fun n(v: Long, one: String) = "$v $one" + if (v == 1L) "" else "s"
  return when {
    s < 60 -> n(s, "second")
    s < 3600 -> n(s / 60, "minute")
    else -> listOf(n(s / 3600, "hour"), (s % 3600 / 60).takeIf { it > 0 }?.let { n(it, "minute") }).filterNotNull().joinToString(" ")
  }
}

/**
 * The item of [entry] of [state] at [now]. [turnRuns] and [queued]: Stop waits for the turn and the queued messages.
 * [agentAlive]: the agent can be asked; with no kept identity j3 cannot end the process (Rulings 13, 16).
 */
internal fun liveItem(entry: LiveEntry, state: LiveWorkState, turnRuns: Boolean, queued: Boolean, agentAlive: Boolean, now: Long): LiveItem {
  val what = plainLine(entry.label)
  val code = entry.kind == LiveKind.COMMAND
  val live = entry.state.live
  val ran = (if (live) now else entry.endedAt ?: now) - entry.startedAt
  val time = liveDuration(ran)
  val killed = entry.state == LiveState.STOPPED && (entry.endedBy == EndedBy.TOOL || entry.endedBy == EndedBy.RECORD)
  val byUser = entry.state == LiveState.STOPPED && !killed
  val result = when {
    killed -> detailsText("live.killed")
    entry.state == LiveState.ENDED || entry.state == LiveState.FAILED -> entry.exit?.let { detailsText("live.exit").format(it) }
    else -> null
  }
  val end = when (entry.state) {
    LiveState.RUNNING -> listOf(EndPart(time))
    LiveState.STOPPING -> listOf(EndPart(detailsText("live.state.stopping")))
    LiveState.GONE -> listOf(EndPart(detailsText("live.state.gone")))
    LiveState.STOPPED -> if (byUser) listOf(EndPart(detailsText("live.state.stopped"), EndTone.Ink), EndPart(time)) else listOfNotNull(result?.let(::EndPart), EndPart(time))
    LiveState.FAILED -> listOfNotNull(EndPart(detailsText("live.state.failed"), EndTone.Danger), result?.let(::EndPart), EndPart(time))
    LiveState.ENDED -> listOf(EndPart(result ?: detailsText("live.state.ended")), EndPart(time))
  }
  val mark = when {
    live && entry.kind == LiveKind.SUBAGENT -> ItemMark.Dashed
    live -> ItemMark.Ring
    entry.state == LiveState.FAILED -> ItemMark.Failed
    else -> ItemMark.Closed
  }
  // Said: the kind, the words, the state, the result, the time (board `item()`). A kill by the agent's tool is an end.
  val stateWord = detailsText(
    when {
      entry.state == LiveState.RUNNING -> "live.state.running"
      entry.state == LiveState.STOPPING -> "live.state.stopping"
      byUser -> "live.state.stopped"
      entry.state == LiveState.FAILED -> "live.state.failed"
      entry.state == LiveState.GONE -> "live.state.gone"
      else -> "live.state.ended"
    },
  )
  // A stopping item says no time: the board draws none (L3, L4).
  val saidTime = when (entry.state) {
    LiveState.RUNNING -> liveDurationSaid(ran)
    LiveState.STOPPING, LiveState.GONE -> null
    else -> time
  }
  // The row's name says the whole command, every line (L3: the popup's words are said as the row's name).
  val whole = if (code) plainLine(entry.command.lines().joinToString(" ")) else what
  val said = listOfNotNull(detailsText(if (code) "live.kind.command" else "live.kind.subagent"), whole, stateWord, result, saidTime).joinToString(", ")
  val reply = state.reply
  val note = when {
    entry.state == LiveState.STOPPED && entry.endedBy == EndedBy.STOP_TERM -> detailsText("live.note.stopTerm")
    entry.state == LiveState.STOPPED && entry.endedBy == EndedBy.STOP_KILL -> detailsText("live.note.stopKill")
    entry.state == LiveState.STOPPED && entry.endedBy == EndedBy.STOP_AGENT -> detailsText("live.note.stopAgent")
    killed -> entry.exit?.let { detailsText("live.note.killedExit").format(it) } ?: detailsText("live.note.killed")
    entry.state == LiveState.ENDED && entry.exit != null && reply?.endedAt != null && (entry.endedAt ?: 0) > reply.endedAt -> detailsText("live.note.afterReply")
    else -> null
  }
  val authority = entry.canSignal
  val stopTip = when {
    entry.state == LiveState.STOPPING -> detailsText("live.state.stopping")
    turnRuns -> detailsText("live.stop.turn")
    queued -> detailsText("live.stop.queued")
    !authority && !agentAlive -> detailsText("live.stop.cannot")
    !authority -> detailsText("live.stop.askOnly")
    !agentAlive -> detailsText("live.stop.direct")
    else -> detailsText("live.stop.ask")
  }
  val stop = if (!live) null else StopLook(
    if (entry.state == LiveState.STOPPING) detailsText("live.state.stopping") else detailsText("live.stop"),
    entry.state == LiveState.RUNNING && !turnRuns && !queued && (authority || agentAlive), stopTip,
  )
  val failure = entry.stop?.failure.takeIf { entry.state == LiveState.RUNNING }
  val notice = when {
    entry.state == LiveState.STOPPING && entry.stop?.sent != null && entry.stop.asked -> Notice(detailsText("live.notice.term"), warning = false)
    failure == StopFailure.OUTLIVED -> Notice(detailsText("live.notice.outlived").format(entry.stop?.outlived ?: entry.identity?.pid ?: 0L), warning = true)
    failure != null -> Notice(detailsText("live.notice.notStopped"), warning = true)
    else -> null
  }
  return LiveItem(
    entry.key, entry.kind, mark, what, code, !live, end, said, stop, stopTip, note, notice,
    detailsText("live.showSaid").format(what), detailsText("live.stopSaid").format(what), entry.toolKey, entry.parentKey, entry,
  )
}

/**
 * The groups of Details › Now for [state] (#79 Call 10). While a turn runs: the Background group when something
 * lives; ended items stay out. After the reply: the reply's steps fold to `Reply · done`, then Background (open),
 * then Ended (this reply's ends, newest first). With no entry there is no group; `Background · 0` with its empty line
 * shows only when Details was [openedOnto] the group and the last item ended meanwhile.
 */
internal fun liveGroups(
  state: LiveWorkState, turnRuns: Boolean, queued: Boolean, agentAlive: Boolean, openedOnto: Boolean, now: Long,
  /** The owner whose agent Stop asks; null: every entry's agent is the one that lives. Another owner's entry is stopped directly. */
  askedOwner: Owner? = null,
): LiveGroups {
  fun items(entries: List<LiveEntry>) = entries.map { liveItem(it, state, turnRuns, queued, agentAlive && (askedOwner == null || it.owner == askedOwner), now) }
  val live = items(state.live)
  // Opened onto the group, and what was there ended meanwhile (also after a restart, with no reply).
  val emptyLine = live.isEmpty() && openedOnto && state.entries.isNotEmpty()
  if (turnRuns) return LiveGroups(false, if (live.isNotEmpty()) live else if (emptyLine) emptyList() else null, null, emptyLine, null, null)
  val ended = items(state.endedOfReply())
  // After every reply (Ruling 14), also one restored after a restart, which has entries and no reply.
  val reply = state.reply != null || state.entries.isNotEmpty()
  val background = if (live.isNotEmpty()) live else if (emptyLine) emptyList() else null
  val headerLine = state.reply?.endedAt?.takeIf { live.isNotEmpty() }?.let { detailsText("live.replyEnded").format(j3.ui.shortElapsed((now - it) / 1000)) }
  return LiveGroups(reply, background, ended.ifEmpty { null }, emptyLine, if (live.isNotEmpty()) detailsText("live.header") else null, headerLine)
}
