package j3.artifacts

import j3.actions.EvidenceState
import j3.actions.ProjectScript
import j3.git.lineOf
import j3.threads.CallEnd
import j3.threads.NotesSummary
import j3.threads.SUBAGENT_TOOLS
import j3.threads.SubagentInfo
import j3.threads.TranscriptItem
import j3.threads.callEnd
import j3.threads.checkOf
import j3.threads.documentsOf
import j3.threads.findingsCount

/*
 * The Artifacts window, between the conversation and its rows: what a thread's transcript, its notes and its
 * project's commands give [artifactsOf]; where the window looks; and what a row hands to another thread. Nothing
 * here reads a file or draws.
 */

/**
 * The facts of the thread [threadId], called [title], from its transcript as it is shown ([items]): its notes
 * ([notes] as they were counted, null for none or unread; [notesTurn] the turn the agent last wrote them in), the
 * plans that were approved and saved, the Markdown files its turns wrote, the last result of each command the
 * project declares with a kind ([scripts]), and the checks of other agents that ended. [removed] says whether a
 * file of the thread's folder is gone. A Markdown file outside [workDir] is not listed. A saved plan the agent wrote into later stays a plan, and is no document
 * too. Counting a result can take a moment: not for the UI thread.
 */
fun artifactFacts(
  threadId: String, title: String, items: List<TranscriptItem>, scripts: List<ProjectScript>, notes: NotesSummary?, notesTurn: Int?,
  removed: (String) -> Boolean, nowMs: Long, workDir: String? = null,
  turnArtifacts: List<j3.threads.TurnArtifactRecord> = emptyList(),
): ArtifactFacts {
  // The turn each item stands in.
  val turnAt = HashMap<String, Int>()
  var turn = 0
  for (item in items) {
    if (j3.ui.chat.startsTurn(item)) turn++
    turnAt[item.key] = turn
  }
  val plans = j3.ui.chat.planDrafts(items).mapNotNull { draft ->
    val path = draft.savedAs ?: return@mapNotNull null
    FileFacts(path, j3.ui.chat.planTitle(draft.text).first ?: path.substringAfterLast('/'), turnAt[draft.key] ?: 0, approved = true, removed = removed(path))
  }
  val planPaths = plans.mapTo(HashSet()) { it.path }
  val docsByPath = LinkedHashMap<String, FileFacts>()
  for (doc in documentsOf(items, workDir)) {
    if (doc.path !in planPaths) docsByPath[doc.path] = FileFacts(doc.path, doc.title, doc.turn, removed = removed(doc.path))
  }
  val picsByPath = LinkedHashMap<String, FileFacts>()
  if (workDir != null) {
    for (doc in namedDocumentsOf(items, workDir, exists = { !removed(it) })) {
      if (doc.path in planPaths) continue
      val prev = docsByPath[doc.path]
      if (prev == null) docsByPath[doc.path] = doc.copy(removed = removed(doc.path))
      else docsByPath[doc.path] = prev.copy(turn = maxOf(prev.turn, doc.turn), subagent = prev.subagent || doc.subagent)
    }
    for (pic in subagentPicturesOf(items, workDir, exists = { !removed(it) })) {
      picsByPath[pic.path] = pic.copy(removed = removed(pic.path))
    }
  }
  // Offers from show_file stay listed in Artifacts.
  for (item in items) {
    if (item !is TranscriptItem.Notice) continue
    val path = item.shownPath ?: continue
    val kind = item.shownKind ?: continue
    val itemTurn = turnAt[item.key] ?: 0
    val fact = FileFacts(path, item.text, itemTurn, removed = removed(path))
    if (kind == "picture") picsByPath.putIfAbsent(path, fact)
    else if (path !in planPaths) docsByPath.putIfAbsent(path, fact)
  }
  // Files written by shell commands, subagents or committed during a turn (#100).
  val overflowTurns = mutableListOf<Pair<Int, Int>>()
  val visibleTurn = turn
  fun mergeSnapshotFact(map: MutableMap<String, FileFacts>, incoming: FileFacts) {
    val prev = map[incoming.path]
    if (prev == null) {
      map[incoming.path] = incoming
    }
    else if (incoming.turn > prev.turn) {
      map[incoming.path] = incoming.copy(
        title = incoming.title.ifBlank { prev.title },
      )
    }
    else if (incoming.turn == prev.turn) {
      // A file already known from an own edit or a finished subagent keeps its attribution instead of becoming "changed during this turn".
      map[incoming.path] = prev.copy(
        title = prev.title.ifBlank { incoming.title },
        removed = prev.removed && incoming.removed,
      )
    }
  }
  for (record in turnArtifacts) {
    // Derive the displayed turn number from the turn's key in the visible conversation so rewinds stay exact.
    val recordTurn = if (record.turnKey != null) {
      turnAt[record.turnKey] ?: continue
    }
    else {
      if (visibleTurn == 0 || record.turn > visibleTurn) continue
      record.turn
    }
    val overflow = record.overflowCount
    if (overflow != null) {
      overflowTurns += recordTurn to overflow
      continue
    }
    for (file in record.files) {
      val fact = FileFacts(file.path, "", recordTurn, removed = removed(file.path), changedDuringTurn = file.changedDuringTurn, subagent = file.subagent)
      if (file.kind == "picture") mergeSnapshotFact(picsByPath, fact)
      else if (file.path !in planPaths) mergeSnapshotFact(docsByPath, fact)
    }
  }
  val documents = docsByPath.values.toList()
  val tests = j3.ui.chat.evidenceRows(items, scripts, nowMs, live = false).mapNotNull { row ->
    val evidence = row.evidence?.takeIf { it.state == EvidenceState.ENDED || it.state == EvidenceState.FAILED } ?: return@mapNotNull null
    TestFacts(
      evidence.passing ?: 0, evidence.failing ?: 0, evidence.command, row.turn, evidence.tookMs.takeIf { it >= 0 }?.div(1000),
      words = evidence.result.takeIf { !evidence.counted }, mark = evidence.kind.label,
    )
  }
  val answered = HashMap<String, TranscriptItem.Permission>()
  for (item in items) if (item is TranscriptItem.Permission && item.resolved) answered[item.toolCallKey] = item
  val checks = items.mapNotNull { item ->
    if (item !is TranscriptItem.ToolCall || item.toolName !in SUBAGENT_TOOLS) return@mapNotNull null
    val check = item.subject?.takeIf { it.isNotBlank() }?.let { checkOf(SubagentInfo(item.key, "", it.trim())) } ?: return@mapNotNull null
    // Only a check that ended and gave its answer back: one that failed, was refused or was cut off checked nothing.
    // The receipt of a subagent that runs in the background is a note for the agent: the check gave no answer yet.
    val result = item.output?.takeIf { callEnd(item, answered[item.key]) == CallEnd.DONE && item.answered == true && it.isNotBlank() && !j3.threads.isLaunchReceipt(it) }
                 ?: return@mapNotNull null
    CheckFacts(check.agent, findingsCount(result), turnAt[item.key] ?: 0)
  }
  return ArtifactFacts(
    threadId, title, notes = notes?.takeIf { !it.empty }?.let { NotesFacts(it.decisions, it.open, notesTurn ?: 0) },
    documents = documents, plans = plans, tests = tests, checks = checks,
    pictures = picsByPath.values.toList(),
    overflowTurns = overflowTurns,
  )
}

/** The key of the message that began the turn [turn] of [items], counted from 1: where `Show in Thread` goes. Null for a turn that is not there. */
fun turnKey(items: List<TranscriptItem>, turn: Int): String? {
  if (turn <= 0) return null
  var at = 0
  for (item in items) if (j3.ui.chat.startsTurn(item) && ++at == turn) return item.key
  return null
}

/**
 * What goes to another thread of the [row] (`Send to thread…`, `Ask another thread…`): for a file where it is,
 * never what is in it — that thread reads the file itself; for a result, a check and the notes the row's own words.
 */
fun artifactPiece(row: ArtifactRow): String {
  val path = row.path
  if (path != null) return j3.sessions.documentPiece(row.title, path)
  val thread = lineOf(row.threadTitle.take(480), 120).ifEmpty { "thread" }
  val turn = if (row.turn > 0) ", turn ${row.turn}" else ""
  return when (row.kind) {
    ArtifactKind.NOTES -> "Notes of “$thread”: ${row.fact}"
    else -> "${row.mark} of “$thread”$turn: ${row.title}" + (if (row.check && row.fact.isNotEmpty()) " · ${row.fact}" else "") + if (row.detail.isEmpty()) "" else " (${row.detail})"
  }
}

/** Where the window looks: at the thread in front, at a project, or at every project. */
sealed interface ArtifactPlace {
  /** The thread [threadId]; [project] is its project's folder, null for a thread with no project. */
  data class Thread(val threadId: String, val project: String?) : ArtifactPlace
  data class Project(val project: String) : ArtifactPlace
  data object All : ArtifactPlace
}

/** A place the user picked in the header's choice, and where they were when they picked it ([at]). */
data class PlacePick(val at: ArtifactPlace, val picked: ArtifactPlace)

/** The [threads] the window shows at [place], in their order; [id] and [project] read a thread. */
fun <T> threadsOf(place: ArtifactPlace, threads: List<T>, id: (T) -> String, project: (T) -> String): List<T> = when (place) {
  is ArtifactPlace.Thread -> threads.filter { id(it) == place.threadId }
  is ArtifactPlace.Project -> threads.filter { project(it) == place.project }
  ArtifactPlace.All -> threads
}

private fun projectName(path: String): String = lineOf(path.trimEnd('/').substringAfterLast('/').ifEmpty { path }.take(480), 120)

const val ALL_PROJECTS: String = "All projects"

/**
 * The header's choice at [place], where the user is: that place first, then each wider one — the thread
 * ([threadTitle] names it; `This thread` when it has no title), its project, all projects.
 */
fun placeChoices(place: ArtifactPlace, threadTitle: (String) -> String?): List<Pair<ArtifactPlace, String>> = when (place) {
  is ArtifactPlace.Thread -> listOfNotNull(
    place to (threadTitle(place.threadId)?.let { lineOf(it.take(480), 120) }?.takeIf { it.isNotEmpty() } ?: "This thread"),
    place.project?.let { ArtifactPlace.Project(it) to projectName(it) },
    ArtifactPlace.All to ALL_PROJECTS,
  )
  is ArtifactPlace.Project -> listOf(place to projectName(place.project), ArtifactPlace.All to ALL_PROJECTS)
  ArtifactPlace.All -> listOf(ArtifactPlace.All to ALL_PROJECTS)
}

/** The place that is shown: what was picked while the user is still where they picked it; else where they are. */
fun placeShown(place: ArtifactPlace, pick: PlacePick?): ArtifactPlace = if (pick != null && pick.at == place) pick.picked else place

/** Whether each row names its thread: only where the window shows more than one. */
fun namesThreads(place: ArtifactPlace): Boolean = place !is ArtifactPlace.Thread

/** What an empty window says, for where it looks. */
fun artifactsEmpty(place: ArtifactPlace): String = when (place) {
  is ArtifactPlace.Thread -> ARTIFACTS_EMPTY
  is ArtifactPlace.Project -> ARTIFACTS_EMPTY.replace("of this thread", "of the threads of ${projectName(place.project)}")
  ArtifactPlace.All -> ARTIFACTS_EMPTY.replace("of this thread", "of every thread")
}

/** Rows, and the place they were made for. */
data class RowsMade(val place: ArtifactPlace, val rows: List<ArtifactRow>)

/** The rows to show at [place]: those that were [made] for it. Null while the rows of this place are not made yet: rows of another place are not shown under its name. */
fun rowsAt(made: RowsMade?, place: ArtifactPlace): List<ArtifactRow>? = made?.takeIf { it.place == place }?.rows
