package j3.ui.chat

import j3.agents.ToolStatus
import j3.threads.TranscriptItem.ToolCall
import j3.threads.TurnOutcome

/** What a suggestion for the next message is made from: the state of the thread when its turn has ended. */
data class SuggestionInput(
  /** A turn of the thread has ended and none runs. */
  val turnEnded: Boolean,
  /** Something waits for an answer of the user: an approval, a question, a review of a plan. */
  val waits: Boolean,
  /** A plan waits and was not approved. */
  val planWaits: Boolean = false,
  /** The last run of a test command in the turn failed. */
  val testsFailed: Boolean = false,
  /** The user stopped the turn. */
  val stopped: Boolean = false,
  /** The turn ended with an error. */
  val failed: Boolean = false,
  /** Changes exist in the thread's place that nothing committed. */
  val uncommitted: Boolean = false,
  /** The agent's last message of the turn; null for none. */
  val lastMessage: String? = null,
  /** The last edit of a source file in this turn succeeded. */
  val edited: Boolean = false,
  /** The last command ran tests successfully after any source edit. */
  val tested: Boolean = false,
  /** The agent reached its usage limit. */
  val limited: Boolean = false,
)

const val SUGGEST_PLAN = "Go ahead with the plan"
const val SUGGEST_FIX_TESTS = "Fix the failing tests"
const val SUGGEST_CONTINUE = "Continue"
const val SUGGEST_AGAIN = "Try again"
const val SUGGEST_COMMIT = "Commit these changes"

/** The most suggestions that are kept for one turn. */
const val SUGGESTIONS_MOST = j3.sessions.SUGGESTIONS_KEPT

/** The most characters of a suggestion that the box draws. */
const val SUGGESTION_DRAWN = 120

/** Marks that may stand after the last sign of a sentence: of emphasis, of a quote, a bracket. */
private const val CLOSING = "*_~`\"'”’)]»"

/** Whether [message] ends with a question: its last sign that is no blank and no closing mark is a question mark. */
private fun endsWithQuestion(message: String?): Boolean = message?.trimEnd { it.isWhitespace() || it in CLOSING }?.lastOrNull().let { it == '?' || it == '？' }

/**
 * What the box offers after the reply of [offers], in order: what the agent or a request of j3's proposes, then the fixed
 * sentences that [state] and the rules of the reply allow. While something can still come, the fixed ones are not there yet:
 * what stands in the box does not change by itself. None while a turn runs or something waits for an answer.
 */
fun suggestionsAfter(offers: j3.sessions.ReplyOffers, state: SuggestionInput): List<String> {
  if (offers.over || !state.turnEnded || state.waits) return emptyList()
  val fixed = if (offers.waits) emptyList() else when (offers.rules.fixed) {
    j3.sessions.FixedSentences.NONE -> emptyList()
    j3.sessions.FixedSentences.PLAN -> suggestionsFor(state).filter { it == SUGGEST_PLAN }
    j3.sessions.FixedSentences.ALL -> suggestionsFor(state)
  }
  return (offers.texts + fixed).distinctBy { it.lowercase() }.take(SUGGESTIONS_MOST)
}

/**
 * The fixed sentences for the next message, in order: every rule that matches in the order of the rules, without doubles,
 * [SUGGESTIONS_MOST] at most. None while a turn runs or something waits for an answer.
 *
 * What the agent wrote stops a sentence only as far as the sentence hangs on it. A Stop and an error are certain whatever
 * the cut-off reply says. Failed tests, changes and a plan are certain too, but a reply that ends with a question wants its
 * answer first. What is only read from the words of the reply needs a reply that asks for nothing at all.
 */
fun suggestionsFor(state: SuggestionInput): List<String> {
  if (!state.turnEnded || state.waits) return emptyList()
  val asks = endsWithQuestion(state.lastMessage)
  val wants = asks || state.lastMessage?.let(::needsAnswer) == true
  return buildList {
    if (state.planWaits && !asks) add(SUGGEST_PLAN)
    if (state.testsFailed && !asks) add(SUGGEST_FIX_TESTS)
    if (state.stopped) add(SUGGEST_CONTINUE)
    if (state.failed) add(SUGGEST_AGAIN)
    if (!wants) addAll(nextMessages(state))
    if (state.uncommitted && !asks) add(SUGGEST_COMMIT)
  }.distinctBy { it.lowercase() }.take(SUGGESTIONS_MOST)
}

/**
 * What a suggestion is made from, read from the thread: its [thread], its conversation [items] as they are shown,
 * whether a turn [running] and how many [requests] wait, and [uncommitted], what git said of the thread's folder
 * after the turn (null when it was not asked or did not say: then nothing is suggested for it). Reads no disk.
 */
fun suggestionInput(thread: j3.threads.J3Thread, items: List<j3.threads.TranscriptItem>, running: Boolean, requests: Int, uncommitted: Boolean?): SuggestionInput {
  val last = items.indexOfLast { startsTurn(it) }
  val turn = if (last < 0) items else items.subList(last, items.size)
  val draft = planDrafts(items).lastOrNull()
  val planning = thread.permissionMode == j3.permissions.PermissionMode.PLAN && threadPlan(items)?.let { it.draft == null } == true
  val lastRun = turn.indexOfLast { it is ToolCall && it.kind == "execute" }
  val test = (turn.getOrNull(lastRun) as? ToolCall)?.takeIf { isTestCommand(it.command ?: it.title) }
  val lastEdit = turn.indexOfLast { it is ToolCall && it.kind == "edit" && it.parent == null && it.changesSource() }
  val edited = lastEdit >= 0 && (turn[lastEdit] as ToolCall).succeeded()
  val tested = test != null && test.parent == null && test.succeeded() && lastRun > lastEdit
  return SuggestionInput(
    turnEnded = !running && thread.outcome != null && thread.state == j3.threads.ThreadState.IDLE,
    waits = requests > 0,
    planWaits = planning || (draft != null && draft.state != DraftState.APPROVED),
    edited = edited,
    tested = tested,
    limited = thread.outcome == TurnOutcome.LIMITED,
    testsFailed = test != null && (test.status == ToolStatus.FAILED || (test.exitCode ?: 0) != 0),
    stopped = thread.outcome == TurnOutcome.STOPPED,
    failed = thread.outcome == TurnOutcome.FAILED,
    uncommitted = uncommitted == true,
    lastMessage = (turn.lastOrNull { it is j3.threads.TranscriptItem.AgentMessage } as? j3.threads.TranscriptItem.AgentMessage)?.text,
  )
}

private fun ToolCall.changesSource(): Boolean =
  paths.any { j3.code.langOf(it) != null } || diff?.path?.let { j3.code.langOf(it) } != null

private fun ToolCall.succeeded(): Boolean = status == ToolStatus.DONE && !interrupted && (exitCode ?: 0) == 0

/** [text] as the box draws it: one line of [SUGGESTION_DRAWN] characters at most, cut with `…`. The tooltip says it whole. */
fun suggestionDrawn(text: String): String = if (text.length <= SUGGESTION_DRAWN) text else text.take(SUGGESTION_DRAWN - 1) + "…"

/** What a screen reader hears for a suggestion. */
fun suggestionSpoken(text: String): String = "Suggestion: $text. Tab to take it."

/** A program that is run to run tests, and nothing else. */
private val TEST_PROGRAMS = setOf("pytest", "jest", "vitest", "phpunit", "rspec", "ctest", "mocha", "tox", "nox")

/** A program that runs tests when its first word says so: `npm test`, `go test`, `bazel test`. */
private val RUNNERS = setOf("npm", "pnpm", "yarn", "npx", "bun", "bunx", "deno", "go", "cargo", "python", "python3", "gradle", "gradlew", "mvn", "mvnw", "make", "bazel", "bazelisk", "php",
                            "composer", "bundle", "rake", "dotnet", "swift", "xcodebuild", "mix", "sbt", "ant")

/** Words between such a program and what it is told to do: `npm run test`, `bundle exec rspec`, `python -m pytest`, `php artisan test`. */
private val PASSED_BY = setOf("run", "run-script", "exec", "-m", "artisan")
private val VARIABLE = Regex("^[A-Za-z_][A-Za-z0-9_]*=.*")

/**
 * Whether [command] is a command line that runs tests, by its words: `npm test`, `go test ./...`, `pytest -q`,
 * `vendor/bin/phpunit`, `./gradlew :app:test`, also behind `cd app &&` or a variable set before it. The program is
 * one that runs tests, or what it is told to do first is `test`: `npm install test` installs, and words about tests
 * (`Read test configuration`) are no command. A guess from what the agent calls its tool call, used only to pick a suggestion.
 */
fun isTestCommand(command: String): Boolean {
  val line = command.trim().trim('`').trim()
  // The last command of a line of several, without the variables set before it.
  val words = line.split("&&", ";").last().trim().split(Regex("\\s+")).dropWhile { VARIABLE.matches(it) }
  fun program(word: String) = word.substringAfterLast('/').removeSuffix(".cmd")
  val first = words.firstOrNull()?.let(::program) ?: return false
  if (first in TEST_PROGRAMS) return true
  if (first !in RUNNERS) return false
  val told = words.drop(1).dropWhile { it in PASSED_BY }.firstOrNull() ?: return false
  return told == "test" || told.startsWith("test:") || told.endsWith(":test") || program(told) in TEST_PROGRAMS
}

/** What Esc did in the box: whether it was [taken] for a suggestion, and whether it [clears] the prompt. */
data class EscapeDid(val taken: Boolean, val clears: Boolean)

/**
 * The suggestions of one ended turn in the box: [all] of them, which one was [taken] into the prompt, and whether
 * they are [over] for this turn. Nothing of it is stored: it lives with the view and goes when the next turn ends.
 * Every step is given the text of the prompt as it is, and nothing here sends anything.
 */
data class Suggesting(
  val all: List<String>, val taken: Int? = null, val over: Boolean = false,
  /** [j3.sessions.ThreadSession.offers] when they were offered: once it has moved, they are over. */
  val at: Long = 0,
  /** The user wrote in the prompt since: what stands there is theirs. Not so for a file that they attached, which only ends the round. */
  val theirs: Boolean = false,
) {
  /** Whether the prompt, which reads [text], holds a take that nobody changed: j3's words, and not yet the user's. */
  fun stands(text: String): Boolean = !theirs && standing(text)

  /** The user wrote in the prompt: what stands there is theirs from here on, also when it reads as the suggestion does. */
  fun written(): Suggesting = if (theirs) this else copy(over = true, theirs = true)

  /** The text of the take while it stands untouched in the prompt. */
  private fun standing(text: String): Boolean = taken != null && all.getOrNull(taken) == text

  /** The suggestion drawn in the empty prompt, in place of the placeholder; null for none. */
  fun offered(text: String): String? = if (over || taken != null || text.isNotEmpty()) null else all.firstOrNull()

  /** The mark at the right: `Tab`, `Tab · 1 of 3`, and after a take `Tab · next, 2 of 3` while Tab swaps; null when Tab is the ordinary Tab. */
  fun mark(text: String): String? = when {
    over -> null
    taken == null -> offered(text)?.let { if (all.size > 1) "Tab · 1 of ${all.size}" else "Tab" }
    standing(text) && all.size > 1 -> "Tab · next, ${(taken + 1) % all.size + 1} of ${all.size}"
    else -> null
  }

  /**
   * Tab: at an empty prompt it takes the first suggestion, and while the take stands untouched it swaps it for the
   * next, after the last for the first again. The text to put in the prompt, caret at its end; null when Tab is
   * not taken: with a [menu] open, with something else in the prompt, or with nothing to suggest.
   */
  fun tab(text: String, menu: Boolean = false): Pair<Suggesting, String?> {
    if (over || menu || all.isEmpty()) return this to null
    val next = when {
      taken == null && text.isEmpty() -> 0
      standing(text) && all.size > 1 -> (taken!! + 1) % all.size
      else -> return this to null
    }
    return copy(taken = next) to all[next]
  }

  /** The right arrow: at an empty prompt it takes as Tab does. After a take it is the arrow. */
  fun right(text: String, menu: Boolean = false): Pair<Suggesting, String?> = if (taken == null) tab(text, menu) else this to null

  /**
   * The prompt now reads [text]. A take that arrives, and a prompt that is empty as it was, change nothing.
   * Anything else is the user's: a typed character or a paste removes the suggestion for this turn, and the first
   * edit of a take ends the swapping.
   */
  fun edited(text: String): Suggesting = if (theirs || standing(text) || (taken == null && text.isEmpty())) this else written()

  /**
   * The suggestions of the same ended turn are now [list]: something came or was read a moment later. What is offered
   * already keeps its place, and the new ones go behind it: the user may be about to press Tab. After a take, and once the suggestions are over, nothing changes: nothing
   * that went comes back before the next turn ends. With an empty [list] they were withdrawn: after a take Tab goes
   * round them no more, and the take itself stays.
   */
  fun withAll(list: List<String>): Suggesting = when {
    over || list == all -> this
    taken == null -> all.filter { it in list }.let { kept -> copy(all = (kept + (list - kept.toSet())).take(SUGGESTIONS_MOST)) }
    list.isEmpty() -> all.getOrNull(taken)?.let { copy(all = listOf(it), taken = 0) } ?: this
    else -> this
  }

  /** A file was attached: the suggestion goes for this turn. */
  fun attached(): Suggesting = if (over) this else copy(over = true)

  /**
   * Esc: with a suggestion drawn it removes it for this turn; after a take that stands untouched it also empties
   * the prompt. Not taken where nothing of a suggestion shows.
   */
  fun escape(text: String): Pair<Suggesting, EscapeDid> = when {
    over -> this to EscapeDid(taken = false, clears = false)
    offered(text) != null -> copy(over = true) to EscapeDid(taken = true, clears = false)
    standing(text) -> written() to EscapeDid(taken = true, clears = true)
    else -> this to EscapeDid(taken = false, clears = false)
  }
}

const val SUGGESTION_TIP = "Tab takes the suggestion. Esc removes it."
const val SUGGESTION_NEXT_TIP = "Tab again swaps this text for the next suggestion, until you edit it"

/** What the mark says under the pointer: before a take, and while Tab swaps. */
fun suggestionMarkTip(taken: Boolean): String = if (taken) SUGGESTION_NEXT_TIP else SUGGESTION_TIP

/** The colours of words of a suggestion on the ground of the box, in the theme [dark]: for the states sheet and its test. */
fun suggestionInks(dark: Boolean): List<j3.ui.Ink> {
  val frame = j3.ui.kit.KitColor.SurfaceFrame.of(dark)
  val muted = j3.ui.kit.KitColor.InkMuted.of(dark)
  return listOf(
    j3.ui.Ink("suggested message", muted, frame), j3.ui.Ink("Tab mark", muted, frame),
    j3.ui.Ink("taken suggestion", j3.ui.kit.KitColor.Ink.of(dark), frame),
  )
}
