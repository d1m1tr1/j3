package j3.review

import kotlinx.serialization.Serializable

/*
 * What j3 found in the folder after a message to a reviewer, beside how it was before it (#93). It never says who changed something, it takes
 * nothing back that it said, and where it could not look it says so: silence means that it saw nothing.
 */

/** Why j3 could not compare the folder. */
enum class LookGap { TIME, NO_SNAPSHOTS, CLOSED, FAILED }

/** Another thread that had a turn in the folder meanwhile. */
@Serializable
data class LookOther(val id: String, val title: String)

/**
 * The looks at the folder after one message, all beside the same first snapshot [from]. [to] is the last snapshot in which something
 * differed. [paths] are the first [LOOK_PATHS_MAX] of the [count] files that differed in any look. [moved]: the commit or the branch did. [gap]
 * is why a look failed, and [looked] whether another one worked. [gone]: the snapshots are not kept any more.
 */
@Serializable
data class FolderLook(
  val from: Int? = null, val to: Int? = null, val paths: List<String> = emptyList(), val count: Int = 0, val moved: Boolean = false,
  val others: List<LookOther> = emptyList(), val gap: LookGap? = null, val looked: Boolean = false, val gone: Boolean = false,
) {
  /** Whether the two sides can be shown. */
  val shows: Boolean get() = count > 0 && from != null && to != null && !gone
}

/** The most paths that are kept with a line. */
const val LOOK_PATHS_MAX = 50

/** The message of the turn [turn] waits for a look at the folder. [again]: there was one, and something of the message still ran. */
@Serializable
data class LookDue(val turn: Int, val again: Boolean = false)

/** What one look found: the files that differ from the first snapshot, whether the commit or the branch is another, and the snapshot [to] that was compared. */
class LookFound(val paths: Collection<String>, val moved: Boolean, val to: Int?)

/** [before] with one more look added: nothing that was said goes. [all] are the files of every look so far, those of [found] among them. */
internal fun lookAdded(before: FolderLook, found: LookFound, all: Set<String>, others: List<LookOther>): FolderLook = before.copy(
  to = if (found.paths.isNotEmpty()) found.to else before.to, paths = all.sorted().take(LOOK_PATHS_MAX), count = all.size, moved = before.moved || found.moved,
  others = (before.others + others).distinctBy { it.id }, looked = true,
)

/** The line in the review for [look]; null when there is nothing to say. */
internal fun lookLine(look: FolderLook): String? {
  val said = ArrayList<String>()
  if (look.count in 1..2) said += reviewerWord("look.names", look.paths.joinToString(", ") { path -> shortName(path, look.paths) })
  else if (look.count > 2) said += reviewerWord("look.count", look.count)
  // Another thread is only of interest where something differs: it is one that can have done it.
  if (look.count > 0 || look.moved) when (look.others.size) {
    0 -> {}
    1 -> said += reviewerWord("look.other", look.others.single().title)
    else -> said += reviewerWord("look.others", look.others.size)
  }
  if (look.moved) said += reviewerWord("look.moved")
  if (look.gap != null) said += when {
    look.looked -> reviewerWord(if (said.isEmpty()) "look.endAlone" else "look.end")
    look.gap == LookGap.TIME -> reviewerWord("look.time")
    look.gap == LookGap.NO_SNAPSHOTS -> reviewerWord("look.none")
    look.gap == LookGap.CLOSED -> reviewerWord("look.closed")
    else -> reviewerWord("look.failed")
  }
  return said.joinToString(" ").ifEmpty { null }
}

/** The name of [path] without its folders, or the whole path when another of [among] has the same name. Never more than one line. */
internal fun shortName(path: String, among: List<String>): String {
  val name = path.substringAfterLast('/')
  return j3.git.lineOf(if (among.count { it.substringAfterLast('/') == name } > 1) path else name, 120)
}
