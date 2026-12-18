package j3.ui.chat

import j3.sessions.HANDOFF_START
import j3.threads.FIRST_PROMPT_MAX_CHARS
import j3.threads.J3Thread
import j3.threads.Scratch
import java.text.MessageFormat
import java.util.ResourceBundle

private val continuationWords by lazy { ResourceBundle.getBundle("messages.J3Continuation") }

/**
 * The thread whose conversation a new thread offers to continue: the one of the same project that was updated
 * last, not [self], with at least one message ([hasMessages], by thread id). None for a thread without a project
 * ([scratch]; its default asks the file system: a caller on the UI thread passes what it worked out before).
 */
fun continueCandidate(threads: List<J3Thread>, self: J3Thread, hasMessages: (String) -> Boolean, scratch: Boolean = Scratch.isScratch(self.projectPath)): J3Thread? {
  if (scratch) return null
  val project = self.projectPath.trimEnd('/')
  return threads.filter { it.id != self.id && it.projectPath.trimEnd('/') == project && hasMessages(it.id) }.maxByOrNull { it.updatedAt }
}

/** A way to start from something, as a card under the box: its [title], the [line] under it, and whether it is [chosen]. */
data class StartCard(val title: String, val line: String, val chosen: Boolean)

/** The card that hands over the conversation of [source]. [branchThere]: the repository still has the branch of [source]. */
fun continueCard(source: J3Thread, branchThere: Boolean, chosen: Boolean): StartCard = StartCard(
  "Continue “${source.title}”",
  if (source.branch != null && branchThere) MessageFormat.format(continuationWords.getString("card.branch"), source.branch)
  else continuationWords.getString("card"),
  chosen,
)

/** The first message of a thread, as it was typed, and when ([at], in milliseconds). */
data class FirstPrompt(val text: String, val at: Long)

/** A prompt that was used before: its [text], how often it was used in the last seven days, and when last. */
data class RecentPrompt(val text: String, val uses: Int, val lastAt: Long)

/** The longest prompt that is offered again. */
const val RECENT_MAX_CHARS = 4_000

/**
 * The prompts to offer again, of [firsts]: at most [limit], ordered by the uses in the seven days before [now],
 * then by the latest use. Prompts that are equal after trimming and folding white space are one. Left out: a blank
 * one, one that begins with `/`, one longer than [RECENT_MAX_CHARS], one that holds the first line of a conversation
 * that was handed over, and the one that is in the [box].
 */
fun recentPrompts(firsts: List<FirstPrompt>, box: String, now: Long, limit: Int = 2): List<RecentPrompt> {
  val inBox = folded(box)
  return firsts.asSequence()
    .filter { first -> first.text.trim().let { it.isNotEmpty() && !it.startsWith("/") && it.length <= RECENT_MAX_CHARS && HANDOFF_START !in it } && folded(first.text) != inBox }
    .groupBy { folded(it.text) }.values
    .map { same ->
      val newest = same.maxBy { it.at }
      RecentPrompt(newest.text.trim(), same.count { now - it.at in 0 until WEEK_MS }, newest.at)
    }
    .sortedWith(compareByDescending<RecentPrompt> { it.uses }.thenByDescending { it.lastAt })
    .take(limit)
}

private const val DAY_MS = 24L * 60 * 60 * 1000
private const val WEEK_MS = 7 * DAY_MS
private const val RECENT_LABEL_CHARS = 28
private val WHITE_SPACE = Regex("\\s+")

/** [text] with its ends trimmed and every run of white space as one space. */
private fun folded(text: String): String = text.trim().replace(WHITE_SPACE, " ")

/** [text] in one line of at most [RECENT_LABEL_CHARS] characters, the `…` of a cut among them: cut at a word. */
private fun recentLabel(text: String): String {
  val line = folded(text)
  if (line.length <= RECENT_LABEL_CHARS) return line
  val room = RECENT_LABEL_CHARS - 1
  // A character of two code units is not cut in half.
  val taken = line.take(room).let { if (it.last().isHighSurrogate()) it.dropLast(1) else it }
  // A word that does not fit whole is left out; one word longer than the line is cut.
  val whole = if (line[room].isWhitespace() || taken.last().isWhitespace() || ' ' !in taken) taken else taken.substring(0, taken.lastIndexOf(' '))
  return whole.trimEnd() + "…"
}

/** The card of [prompt]: `Recent: “Write the follow-ups doc for…”`, and how often or when it was used. */
fun recentCard(prompt: RecentPrompt, now: Long): StartCard = StartCard(
  "Recent: “${recentLabel(prompt.text)}”",
  when {
    prompt.uses > 1 -> "Used ${prompt.uses} times this week"
    prompt.uses == 1 -> "Used once this week"
    else -> ((now - prompt.lastAt).coerceAtLeast(0) / DAY_MS).let { days -> if (days == 1L) "Last used 1 day ago" else "Last used $days days ago" }
  },
  chosen = false,
)

/** How many threads of a project are read for their first prompt: the newest. */
const val RECENT_THREADS = 50

/** The first [message] of a thread as it is kept with the thread: what was typed, [FIRST_PROMPT_MAX_CHARS] characters at most; empty for what is not kept. */
fun keptFirstPrompt(message: String): String {
  val typed = typedPart(message).trim()
  // What holds the first line of a handed-over conversation is not offered again: looked for in all of it, before the cut.
  if (HANDOFF_START in typed) return ""
  if (typed.length <= FIRST_PROMPT_MAX_CHARS) return typed
  // No half of a character of two code units.
  val end = if (typed[FIRST_PROMPT_MAX_CHARS - 1].isHighSurrogate()) FIRST_PROMPT_MAX_CHARS - 1 else FIRST_PROMPT_MAX_CHARS
  return typed.substring(0, end).trimEnd()
}

/**
 * Of the prompts that were [read], each with the id of its thread: those whose thread is in [project] now.
 * [projectOf] says the project of a thread by its id, and null for a thread that is gone.
 */
fun stillOffered(read: List<Pair<String, FirstPrompt>>, project: String, projectOf: (String) -> String?): List<FirstPrompt> {
  val here = project.trimEnd('/')
  return read.filter { projectOf(it.first)?.trimEnd('/') == here }.map { it.second }
}
