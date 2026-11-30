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
import java.nio.file.NoSuchFileException
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import j3.checkpoints.NativeFolders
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
 * link that leads nowhere, is refused and nothing is written over or through it.
 *
 * Nothing is made by a path. The place is looked at once, links followed; then each folder on the way is opened
 * from the one above it, never through a link, a missing one is made in the folder that is open, and the file is
 * made in the last. A link put on the way after the look is therefore refused, or leads nowhere: what is open stays
 * what it was. A file that then does not lie where its path says, because its folder was moved meanwhile, is taken
 * away again and nothing is said to be saved. A file that could not be written whole is taken away too. Reads and
 * writes the disk: not for the UI thread.
 */
fun savePlan(folder: Path, name: String, text: String): PlanSaved = savePlan(folder, name, text, null, null)

/** [savePlan] with seams for tests: [afterLook] runs when the place was looked at and nothing is made yet, [beforeWrite] when the folders are there and the file is not. */
internal fun savePlan(folder: Path, name: String, text: String, afterLook: (() -> Unit)?, beforeWrite: (() -> Unit)?): PlanSaved {
  if (!plainName(name)) return PlanSaved.NotSaved(PLAN_BAD_NAME)
  val root = try { folder.toRealPath() } catch (_: IOException) { return PlanSaved.NotSaved(PLAN_NO_FOLDER) }
  if (!Files.isDirectory(root)) return PlanSaved.NotSaved(PLAN_NO_FOLDER)
  // Which folder this is, as the look finds it: what is opened below has to be this very folder.
  val rootKey = try { Files.readAttributes(root, BasicFileAttributes::class.java).fileKey() } catch (_: IOException) { return PlanSaved.NotSaved(PLAN_NO_FOLDER) }
  // Where `docs/plans` is, links followed as far as it exists: it has to be inside the folder.
  val plans = when (val found = lookInside(root, PLANS_FOLDER)) {
    is Inside.Found -> found.file.file
    Inside.Outside -> return PlanSaved.NotSaved(PLAN_LEAVES_FOLDER)
    Inside.Failed -> return PlanSaved.NotSaved(PLAN_NOT_WRITABLE)
  }
  val steps = root.relativize(plans).map { it.toString() }
  afterLook?.invoke()
  val opened = ArrayList<SecureDirectoryStream<Path>>()
  try {
    val stream = Files.newDirectoryStream(root)
    val top = stream as? SecureDirectoryStream<Path> ?: run {
      // A system that cannot open a file from an open folder: by its path, with the place looked at again.
      stream.close()
      return savePlanByPath(root, plans, name, text, beforeWrite)
    }
    opened += top
    // The folder that is open is the one that was looked at: one put in its place meanwhile, by a link above it, is not written in.
    if (rootKey == null || keyOf(top) != rootKey) return PlanSaved.NotSaved(PLAN_LEAVES_FOLDER)
    val ops = NativeFolders.open(root, rootKey) ?: return savePlanByPath(root, plans, name, text, beforeWrite)
    ops.use {
      var current = top
      val above = ArrayList<String>()
      for (step in steps) {
        val next = try {
          current.newDirectoryStream(Path.of(step), LinkOption.NOFOLLOW_LINKS)
        }
        catch (_: NoSuchFileException) {
          // Made in the folder that is open, and opened from it: not where a path leads by now.
          try { ops.makeFolder(above.toList(), step, keyOf(current)) } catch (_: FileAlreadyExistsException) {}
          current.newDirectoryStream(Path.of(step), LinkOption.NOFOLLOW_LINKS)
        }
        @Suppress("UNCHECKED_CAST")
        current = (next as? SecureDirectoryStream<Path>) ?: run { next.close(); return PlanSaved.NotSaved(PLAN_NOT_WRITABLE) }
        opened += current
        above += step
      }
      beforeWrite?.invoke()
      val file = Path.of(name)
      // A new file only, in the folder that is open, and never through a link at its name.
      val channel = try {
        current.newByteChannel(file, setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS))
      }
      catch (_: FileAlreadyExistsException) {
        return PlanSaved.NotSaved(PLAN_NAME_TAKEN)
      }
      try {
        val made = channel.use {
          Channels.newOutputStream(it).let { out -> out.write(text.toByteArray()); out.flush() }
          current.getFileAttributeView(file, BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS).readAttributes().fileKey()
        }
        // The file lies where its path says: else its folder was moved while it was written, and nothing is saved there.
        val looked = lookInside(root, "$PLANS_FOLDER/$name")
        val there = (looked as? Inside.Found)?.file?.file
        // By the folder's own path too: it is still the folder it was.
        val rootIsRoot = try { folder.toRealPath() == root && Files.readAttributes(root, BasicFileAttributes::class.java).fileKey() == rootKey } catch (_: IOException) { false }
        val same = rootIsRoot && there != null && made != null && try { Files.readAttributes(there, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).fileKey() == made } catch (_: IOException) { false }
        if (!same) {
          runCatching { current.deleteFile(file) }
          // A look that failed says nothing of where the file lies.
          return PlanSaved.NotSaved(if (looked == Inside.Failed) PLAN_NOT_WRITABLE else PLAN_LEAVES_FOLDER)
        }
      }
      catch (e: IOException) {
        // Not left half written: the name would be taken by a file that is no plan.
        runCatching { current.deleteFile(file) }
        return PlanSaved.NotSaved(PLAN_NOT_WRITABLE)
      }
    }
  }
  catch (_: java.nio.file.AccessDeniedException) {
    return PlanSaved.NotSaved(PLAN_NOT_WRITABLE)
  }
  catch (_: java.nio.file.NotDirectoryException) {
    return PlanSaved.NotSaved(PLAN_NOT_WRITABLE)
  }
  catch (e: java.nio.file.FileSystemException) {
    // A step of the way that is a link now, or is gone: it was a folder inside the thread's folder when it was looked
    // at. Any other refusal of the disk, a full one or one that is only read, is that it could not be written.
    val link = e is NoSuchFileException || e.reason?.contains("symbolic link", ignoreCase = true) == true
    return PlanSaved.NotSaved(if (link) PLAN_LEAVES_FOLDER else PLAN_NOT_WRITABLE)
  }
  catch (_: IOException) {
    return PlanSaved.NotSaved(PLAN_NOT_WRITABLE)
  }
  catch (_: SecurityException) {
    return PlanSaved.NotSaved(PLAN_NOT_WRITABLE)
  }
  finally {
    for (stream in opened.asReversed()) runCatching { stream.close() }
  }
  return PlanSaved.Saved("$PLANS_FOLDER/$name")
}

/** The file key of the folder that [stream] holds open; null when the system gives none. */
private fun keyOf(stream: SecureDirectoryStream<Path>): Any? = stream.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes().fileKey()

/**
 * [savePlan] where a file cannot be made from an open folder: by its path. The place is looked at again when the
 * folders are made, and the file is made as a new one, never through a link at its name. A link put on the way
 * between that look and the writing is not seen here.
 */
private fun savePlanByPath(root: Path, plans: Path, name: String, text: String, beforeWrite: (() -> Unit)?): PlanSaved {
  val file = plans.resolve(name)
  try {
    Files.createDirectories(plans)
    val again = lookInside(root, PLANS_FOLDER)
    if (again == Inside.Failed) return PlanSaved.NotSaved(PLAN_NOT_WRITABLE)
    if ((again as? Inside.Found)?.file?.file != plans || plans.toRealPath() != plans) return PlanSaved.NotSaved(PLAN_LEAVES_FOLDER)
    beforeWrite?.invoke()
    val channel = Files.newByteChannel(file, setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS))
    try {
      channel.use { Channels.newOutputStream(it).let { out -> out.write(text.toByteArray()); out.flush() } }
    }
    catch (e: IOException) {
      runCatching { Files.deleteIfExists(file) }
      return PlanSaved.NotSaved(PLAN_NOT_WRITABLE)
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
      catch (_: java.io.UncheckedIOException) {
        // A listing that fails half-way says so in this way.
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
