package j3.sessions

import j3.agents.PlanEntry
import j3.ui.right.Inside
import j3.ui.right.lookInside
import j3.worktrees.slug
import java.io.IOException
import java.nio.channels.Channels
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.LocalDate

/** Where the plans of a thread are kept, from the top of the folder the thread works in. */
const val PLANS_FOLDER = "docs/plans"

const val PLAN_NAME_TAKEN = "a file of that name is there already"
const val PLAN_LEAVES_FOLDER = "docs/plans leads out of the thread's folder"
const val PLAN_BAD_NAME = "the plan has no name a file can have"
const val PLAN_NO_FOLDER = "the thread's folder is not there"
const val PLAN_NOT_WRITABLE = "docs/plans could not be written"
const val PLAN_EMPTY = "the plan has no text"

/** What became of a plan that was to be saved: [Saved] with its path from the top of the folder, or [NotSaved] with why. */
sealed interface PlanSaved {
  data class Saved(val relative: String) : PlanSaved
  data class NotSaved(val reason: String) : PlanSaved
}

/**
 * The name of the file an approved plan is written to: its [day] and the [title] in the words a folder may be
 * called by ([slug]), `2026-11-28-drop-files-onto-the-composer.md`. A title with no such word is `plan`. A name
 * that is among [taken], in whatever case, gets `-2`, `-3`, and so on.
 */
fun planFileName(day: LocalDate, title: String, taken: Set<String>): String {
  val first = title.lineSequence().firstOrNull().orEmpty()
  val words = if (first.any { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }) slug(first) else "plan"
  val have = taken.mapTo(HashSet()) { it.lowercase() }
  var number = 1
  while (true) {
    val name = "$day-$words${if (number == 1) "" else "-$number"}.md"
    if (name.lowercase() !in have) return name
    number++
  }
}

/**
 * What is written to the file: the agent's plan [text] as it wrote it, nothing added. A plan that is steps only is
 * a numbered list of the first line of each of its [steps], under the first line of [threadTitle]. Empty when
 * there is neither.
 */
fun planFileText(text: String, steps: List<PlanEntry>, threadTitle: String): String {
  if (text.isNotBlank()) return text
  if (steps.isEmpty()) return ""
  val title = threadTitle.lineSequence().firstOrNull().orEmpty().trim().ifEmpty { "Plan" }
  return "# $title\n\n" + steps.mapIndexed { index, step -> "${index + 1}. ${step.text.lineSequence().firstOrNull().orEmpty().trim()}\n" }.joinToString("")
}

/** A name of a Markdown file and nothing more: no folder in it, no way up, not hidden. */
private fun plainName(name: String): Boolean =
  name.length > 3 && name.endsWith(".md") && !name.startsWith(".") && name.none { it == '/' || it == '\\' || it == '\u0000' || it.isISOControl() } && name != "." && name != ".."

/**
 * Writes [text] to the new file [name] in `docs/plans` of [folder], which is made when it is missing. Nothing is
 * written outside [folder]: `docs` or `docs/plans` that is a link out of it is refused, links followed. A link that
 * stays inside is a folder like any other. The file is made as a new one only: a name that is there, also as a
 * link that leads nowhere, is refused and nothing is written over or through it. Reads and writes the disk: not
 * for the UI thread.
 */
fun savePlan(folder: Path, name: String, text: String): PlanSaved {
  if (!plainName(name)) return PlanSaved.NotSaved(PLAN_BAD_NAME)
  val root = try { folder.toRealPath() } catch (_: IOException) { return PlanSaved.NotSaved(PLAN_NO_FOLDER) }
  if (!Files.isDirectory(root)) return PlanSaved.NotSaved(PLAN_NO_FOLDER)
  // Where `docs/plans` is, links followed as far as it exists: it has to be inside the folder.
  fun place(): Inside = lookInside(root, PLANS_FOLDER)
  val plans = when (val found = place()) {
    is Inside.Found -> found.file.file
    Inside.Outside -> return PlanSaved.NotSaved(PLAN_LEAVES_FOLDER)
    Inside.Failed -> return PlanSaved.NotSaved(PLAN_NOT_WRITABLE)
  }
  val file = plans.resolve(name)
  try {
    Files.createDirectories(plans)
    // Looked at again now that the folders are there: a link put on the way meanwhile is refused, before anything is written.
    if ((place() as? Inside.Found)?.file?.file != plans || plans.toRealPath() != plans) return PlanSaved.NotSaved(PLAN_LEAVES_FOLDER)
    // A new file only, and never through a link at its name.
    Files.newByteChannel(file, setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)).use { channel ->
      Channels.newOutputStream(channel).use { it.write(text.toByteArray()) }
    }
  }
  catch (_: FileAlreadyExistsException) {
    return PlanSaved.NotSaved(if (Files.isDirectory(plans)) PLAN_NAME_TAKEN else PLAN_NOT_WRITABLE)
  }
  catch (_: IOException) {
    return PlanSaved.NotSaved(PLAN_NOT_WRITABLE)
  }
  catch (_: SecurityException) {
    return PlanSaved.NotSaved(PLAN_NOT_WRITABLE)
  }
  return PlanSaved.Saved("$PLANS_FOLDER/$name")
}

/** How often a name that was taken in the moment between the look and the writing is chosen anew. */
private const val NAME_TRIES = 5

/**
 * [savePlan] under the name of [day] and [title] ([planFileName]), past the names `docs/plans` has. A name that
 * someone else took between the look and the writing is chosen again, a few times. Not for the UI thread.
 */
fun savePlanNamed(folder: Path, day: LocalDate, title: String, text: String): PlanSaved {
  var last: PlanSaved = PlanSaved.NotSaved(PLAN_NAME_TAKEN)
  val extra = HashSet<String>()
  repeat(NAME_TRIES) {
    val taken = when (val plans = lookInside(folder, PLANS_FOLDER)) {
      is Inside.Found -> try {
        if (Files.isDirectory(plans.file.file)) Files.list(plans.file.file).use { all -> all.map { it.fileName.toString() }.toList() } else emptyList()
      }
      catch (_: IOException) {
        return PlanSaved.NotSaved(PLAN_NOT_WRITABLE)
      }
      Inside.Outside -> return PlanSaved.NotSaved(if (Files.isDirectory(folder)) PLAN_LEAVES_FOLDER else PLAN_NO_FOLDER)
      Inside.Failed -> return PlanSaved.NotSaved(if (Files.isDirectory(folder)) PLAN_NOT_WRITABLE else PLAN_NO_FOLDER)
    }
    val name = planFileName(day, title, taken.toSet() + extra)
    last = savePlan(folder, name, text)
    if (last != PlanSaved.NotSaved(PLAN_NAME_TAKEN)) return last
    extra += name
  }
  return last
}

/** What the conversation says of a plan that was approved: where it is, or why it is nowhere. */
fun planSavedNotice(saved: PlanSaved): String = when (saved) {
  is PlanSaved.Saved -> "The plan is saved as ${saved.relative}."
  is PlanSaved.NotSaved -> "The plan was not saved: ${saved.reason}."
}
