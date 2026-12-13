package j3.ui.chat

import j3.projects.Changed
import j3.projects.FileCount
import j3.projects.FirstLook
import j3.projects.Found
import j3.setup.SetupGroup

/** The fixed prompt of "Get a tour": shown whole in the composer, and sent only when the user presses Start. */
const val TOUR_PROMPT =
  "Give me a tour of this project. Read it; do not change anything. Tell me what it is for, how it is laid out, " +
  "how it is built, run and tested, and which files to read first. Keep it short and name the files."

/** The last line of the block. */
const val RAN_NOTHING = "j3 ran nothing from this folder: no hooks, no scripts. The agent starts when you press Start."

/** The amber line of a folder without git. */
const val NO_GIT_LINE = "This folder is not a git repository. An agent's edits cannot be shown as changes or taken back from here."

/** What `Initialise git…` asks before it runs. */
const val INIT_GIT_QUESTION = "Run git init in this folder? No commit is made, and nothing else is changed."

/** A part of a line, in the monospaced face when [mono]. */
data class StepSpan(val text: String, val mono: Boolean = false)

/** The windows a line of "What j3 found" opens. */
enum class FoundLink { DETAILS, CHANGES }

/** A line of "What j3 found": its [label], what was found, a dim [detail] after it, and the window it opens. [dim] for a line that says nothing was found or known. */
data class FoundRow(val label: String, val text: String, val detail: String? = null, val link: FoundLink? = null, val dim: Boolean = false)

/** The three first steps. */
enum class Step { TOUR, COMMANDS, FILES }

/** A first step as drawn: its title, its second line, and its tooltip. */
data class StepRow(val step: Step, val title: String, val line: List<StepSpan>, val tip: String)

private const val LOOKING = "Looking…"
private const val NOT_CHECKED = "not checked"

/** The files step of a folder at or above the home folder, or a whole disk: its files are not counted. */
private const val NOT_COUNTED_BROAD = "Not counted: the folder is too large"

private fun plural(count: Int, one: String, many: String = one + "s") = "$count ${if (count == 1) one else many}"

/** `3 instructions · 12 skills · 2 MCP`: the kinds with something in them, in the order Details lists them. */
fun setupCounts(counts: Map<SetupGroup, Int>): String = listOfNotNull(
  counts[SetupGroup.INSTRUCTIONS]?.let { plural(it, "instruction") }, counts[SetupGroup.SKILLS]?.let { plural(it, "skill") },
  counts[SetupGroup.COMMANDS]?.let { plural(it, "command") }, counts[SetupGroup.SUBAGENTS]?.let { plural(it, "subagent") },
  counts[SetupGroup.HOOKS]?.let { plural(it, "hook") }, counts[SetupGroup.PLUGINS]?.let { plural(it, "plugin") },
  counts[SetupGroup.MCP]?.let { "$it MCP" },
).joinToString(" · ")

/** Whether the folder is known to have git at its top: the place can be chosen, worktrees made. */
fun hasGit(look: FirstLook): Boolean = (look.worktrees as? Found.Value)?.value == true

/** Whether the folder is known to have no git at all: the amber line is drawn. A folder not known either way gets none. */
fun knownWithoutGit(look: FirstLook): Boolean =
  (look.worktrees as? Found.Value)?.value == false && (look.repos as? Found.Value)?.value?.isEmpty() == true

/**
 * The lines of "What j3 found" for [look]. [worktreesAt] is where j3 keeps worktrees, as shown. A part still looked
 * for says so, a part that could not be read says `not checked`, never `none`.
 */
fun foundRows(look: FirstLook, worktreesAt: String): List<FoundRow> {
  val rows = ArrayList<FoundRow>()
  fun unknown(label: String, found: Found<*>): Boolean {
    when (found) {
      Found.Looking -> rows += FoundRow(label, LOOKING, dim = true)
      Found.NotChecked -> rows += FoundRow(label, NOT_CHECKED, dim = true)
      is Found.Value<*> -> return false
    }
    return true
  }
  if (!unknown("Repositories", look.repos)) {
    val names = (look.repos as Found.Value).value
    rows += if (names.isEmpty()) FoundRow("Repositories", "none", dim = true) else FoundRow("Repositories", "${names.size} · ${names.joinToString(", ")}", link = FoundLink.DETAILS)
  }
  (look.notReady as? Found.Value)?.value?.takeIf { it.isNotEmpty() }?.let { names ->
    rows += FoundRow("Not ready", names.joinToString(", "), detail = if (names.size == 1) "· submodule not initialised" else "· submodules not initialised")
  }
  // Changes only where there is a repository to have them.
  val repositories = (look.repos as? Found.Value)?.value.orEmpty()
  if (repositories.isNotEmpty() || look.changed is Found.NotChecked && look.repos !is Found.NotChecked) {
    if (!unknown("Changes", look.changed)) {
      val changed: Changed = (look.changed as Found.Value).value
      rows += when {
        changed.files == 0 -> FoundRow("Changes", "no changes", dim = true)
        repositories.size > 1 && changed.repos.size == 1 -> FoundRow("Changes", "${plural(changed.files, "file")} changed in ${changed.repos.single()}", link = FoundLink.CHANGES)
        repositories.size > 1 -> FoundRow("Changes", "${plural(changed.files, "file")} changed in ${changed.repos.size} repositories", link = FoundLink.CHANGES)
        else -> FoundRow("Changes", "${plural(changed.files, "file")} changed", link = FoundLink.CHANGES)
      }
    }
  }
  if (!unknown("Agent setup", look.setup)) {
    val counts = (look.setup as Found.Value).value
    rows += if (counts.isEmpty()) FoundRow("Agent setup", "nothing for this folder · yours still applies", dim = true)
            else FoundRow("Agent setup", setupCounts(counts), link = FoundLink.DETAILS)
  }
  if (!unknown("Commands", look.commands)) {
    rows += if ((look.commands as Found.Value).value.j3Json) FoundRow("Commands", "in j3.json") else FoundRow("Commands", "none yet", dim = true)
  }
  if (!unknown("Worktrees", look.worktrees)) {
    rows += if ((look.worktrees as Found.Value).value) FoundRow("Worktrees", "ready", detail = "· kept in $worktreesAt") else FoundRow("Worktrees", "need git", dim = true)
  }
  return rows
}

/** `10 000+ files · mostly Markdown`, `41 files`. */
fun filesLine(count: FileCount): String {
  val number = if (count.capped) "${"%,d".format(java.util.Locale.ROOT, count.count).replace(',', ' ')}+ files" else plural(count.count, "file")
  return listOfNotNull(number, count.mostly?.let { "mostly $it" }).joinToString(" · ")
}

/** `the Makefile`, `package.json`, `the Makefile and package.json`. */
private fun sourcesSaid(sources: List<String>): String = sources.map { if (it == "Makefile") "the Makefile" else it }.let {
  if (it.size <= 1) it.joinToString("") else it.dropLast(1).joinToString(", ") + " and " + it.last()
}

/**
 * The first steps for [look]. "Set up project commands…" only for a folder with git and no `j3.json`: the commands
 * are a repository's. None of them starts anything.
 */
fun firstStepRows(look: FirstLook): List<StepRow> {
  val git = hasGit(look)
  val where = if (git) "project" else "folder"
  val rows = ArrayList<StepRow>()
  rows += StepRow(Step.TOUR, "Get a tour of this $where", listOf(StepSpan("Fills the prompt in Plan mode: the agent reads, changes nothing")),
                  "Fills the prompt, in Plan mode. Nothing starts until you press Start.")
  val commands = look.commands
  if (git && !(commands is Found.Value && commands.value.j3Json)) {
    val line = when (commands) {
      Found.Looking -> listOf(StepSpan(LOOKING))
      Found.NotChecked -> listOf(StepSpan("The usual files could not be read; write your own"))
      is Found.Value -> {
        val shown = commands.value.found.take(2)
        if (shown.isEmpty()) listOf(StepSpan("No commands found; write your own"))
        else listOf(StepSpan("Found ")) + shown.flatMapIndexed { at, command -> listOfNotNull(StepSpan(", ").takeIf { at > 0 }, StepSpan(command, mono = true)) } +
             StepSpan(" in ${sourcesSaid(commands.value.sources)}")
      }
    }
    rows += StepRow(Step.COMMANDS, "Set up project commands…", line, "Writes j3.json in the project folder and opens it")
  }
  val files = when {
    git -> "Read-only until a thread works here"
    else -> when (val count = look.files) {
      Found.Looking -> LOOKING
      Found.NotChecked -> NOT_CHECKED
      is Found.Value -> if (count.value.broad) NOT_COUNTED_BROAD else filesLine(count.value)
    }
  }
  rows += StepRow(Step.FILES, "Look around in Files", listOf(StepSpan(files)), "Opens the Files window on this $where")
  return rows
}

/**
 * The head and the block of a new-thread tab of a project that has had no thread yet. [name] is the project's,
 * [folder] its folder with the home as `~`, [added] when it was added (`Added just now`; null when not known),
 * [look] what j3 found (null while a clone runs), [clone] the clone of the folder while there is one to say, and
 * [initProblem] why `Initialise git…` failed.
 */
data class FirstStepsState(
  val name: String, val folder: String, val added: String?, val look: FirstLook?, val clone: j3.projects.CloneTabState? = null, val initProblem: String? = null,
)

/** Every colour of words of the first steps on its ground, in the theme [dark]: for the states sheet and its test. */
fun firstStepsInks(dark: Boolean): List<j3.ui.Ink> {
  fun of(shade: j3.ui.Shade) = if (dark) shade.dark else shade.light
  val panel = of(j3.ui.J3Palette.panel)
  return listOf(
    j3.ui.Ink("heading", of(j3.ui.J3Palette.text), panel), j3.ui.Ink("added line", of(j3.ui.J3Palette.dim), panel),
    j3.ui.Ink("folder", of(j3.ui.J3Palette.soft), panel), j3.ui.Ink("link of What j3 found", of(j3.ui.J3Palette.link), panel),
    j3.ui.Ink("second line of a step", of(j3.ui.J3Palette.dim), panel), j3.ui.Ink("step under the pointer", of(j3.ui.J3Palette.text), of(j3.ui.J3Palette.hover)),
    j3.ui.Ink("last line", of(j3.ui.J3Palette.disabledText), panel), j3.ui.Ink("line of a folder without git", of(j3.ui.J3Palette.text), of(j3.ui.J3Palette.warnGround)),
    j3.ui.Ink("Start after clone pressed", of(j3.ui.J3Palette.text), of(j3.ui.J3Palette.selection)),
    j3.ui.Ink("box words", of(j3.ui.J3Palette.boxDim), of(j3.ui.J3Palette.hover)),
  )
}

/**
 * What stands before the folder in the line under the head: that it is being cloned, that its clone failed or was
 * cancelled ([clone]), or when it was [added]. Empty for a project j3 did not see being added.
 */
fun headLead(clone: j3.projects.CloneTabState?, added: String?): String = when {
  clone?.problem == j3.projects.CLONE_CANCELLED -> "Clone cancelled · "
  clone?.problem != null -> "Clone failed · "
  clone != null -> "Cloning into "
  added != null -> "$added · "
  else -> ""
}

/**
 * The outline of the box of the prompt: the accent while the caret is in it ([focused]), else the stronger line.
 * The new-thread form has the same box as a conversation.
 */
fun boxOutline(focused: Boolean): j3.ui.Shade = if (focused) j3.ui.J3Palette.accent else j3.ui.J3Palette.strongLine

/** The box of the prompt in numbers: the [radius] of its corners, its padding on four sides, and the [gap] between its rows. */
data class BoxLook(val radius: Int, val start: Int, val end: Int, val top: Int, val bottom: Int, val gap: Int)

/** The box of a thread that has not started ([newThread]), and of a conversation: the same corners and padding, the rows of a conversation closer. */
fun composerBox(newThread: Boolean): BoxLook = BoxLook(radius = 18, start = 18, end = 14, top = 14, bottom = 10, gap = if (newThread) 10 else 8)

/** What the tab says when the thread did not start by itself because its prompt could not be read. */
const val NOT_STARTED_UNREAD = "Not started: the prompt could not be read. Write it again and press Start."

/**
 * What the box holds after a message that left by itself, when it held [box] and [sent] was sent: empty when it
 * still holds what was sent, and null, nothing to change, when the user typed on since.
 */
fun boxAfterSent(box: String, sent: String): String? = if (box == sent) "" else null
