package j3.threads

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** The agent's name for the tool that loads a skill, and what its adapter puts before the skill's name in the title. */
const val SKILL_TOOL = "Skill"
private const val SKILL_TITLE = "Load skill: "
private const val CHIP_SHOWN = 32
private const val CHIPS = 3
private const val LISTED = 64

/**
 * The skill [call] loads, as the agent names it (`superpowers:brainstorming`, `my-skill`); null for a call that
 * loads none. It is what the agent gave its skill tool, or else the one word after `Load skill: ` in the title.
 */
fun skillName(call: TranscriptItem.ToolCall): String? {
  if (call.toolName != SKILL_TOOL) return null
  call.subject?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
  val titled = call.title.takeIf { it.startsWith(SKILL_TITLE) }?.removePrefix(SKILL_TITLE)?.trim() ?: return null
  return titled.takeIf { it.isNotEmpty() && it.none { ch -> ch.isWhitespace() } }
}

/**
 * The skills loaded in the current turn of [items], each once, in the order they were loaded. The turn begins at
 * the last message that started one: a message steered into a turn starts none.
 */
fun skillsOfTurn(items: List<TranscriptItem>): List<String> {
  val from = items.indexOfLast { it is TranscriptItem.UserMessage && !it.steer }
  val names = LinkedHashSet<String>()
  for (at in from + 1 until items.size) (items[at] as? TranscriptItem.ToolCall)?.let { skillName(it) }?.let { names += it }
  return names.toList()
}

/** The chips of the info line: the first skills by their short names, and how many [more] there are. */
data class SkillChips(val shown: List<String>, val more: Int)

/** [names] as chips: three, then a number. A skill of a plugin is said without the plugin, and a long name is cut. */
fun skillChips(names: List<String>): SkillChips = SkillChips(
  names.take(CHIPS).map { name ->
    val short = pluginOf(name)?.role ?: name.trim()
    if (short.length > CHIP_SHOWN) short.take(CHIP_SHOWN) + "…" else short
  },
  (names.size - CHIPS).coerceAtLeast(0),
)

/** A name that can be one part of a path: letters, digits, `.`, `_` and `-`, beginning with a letter or a digit. */
private val PART = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")

/**
 * The file of the skill the agent calls [name], when it is found where Claude keeps skills: in the thread's
 * [folder], then in the user's [home], and for a skill of a plugin in the newest copy of that plugin,
 * and there only in that plugin's own skills. Null when it
 * is not found, and for any name that is not plain names: a name is the agent's text, and is made into a path only
 * when each part of it can be nothing but the name of one folder. Only names of folders are read, never a file.
 * The file is given as the path it really has, with no link in it. Asks the file system: not for the UI thread.
 */
fun skillFile(name: String, home: Path, folder: Path?): Path? {
  val parts = name.split(':')
  if (parts.size > 2 || parts.any { !PART.matches(it) || ".." in it }) return null
  val skill = parts.last()
  // The place of the user's skills may be a link as a whole: the user keeps skills where the user likes.
  fun fileIn(skills: Path): Path? = skillFileIn(skills, skills.toRealPathOrNull() ?: return null, skill)
  if (parts.size == 1) {
    return folder?.let { fileIn(it.resolve(".claude").resolve("skills")) } ?: fileIn(home.resolve(".claude").resolve("skills"))
  }
  // A plugin is kept as `<where it came from>/<plugin>/<version>`; the copy changed last is the one in use.
  val cache = home.resolve(".claude").resolve("plugins").resolve("cache")
  return folders(cache).flatMap { folders(it.resolve(parts[0])) }
    .sortedByDescending { runCatching { Files.getLastModifiedTime(it).toMillis() }.getOrDefault(0L) }
    // The folder that was checked is the one the file must lie in: a link put in its place since is not followed.
    .firstNotNullOfOrNull { copy -> ownSkills(copy, cache)?.let { skillFileIn(it, it, skill) } }
}

/**
 * The skills folder of the plugin's [copy], as the path it really has. Null when a link stands anywhere between the
 * [cache] of plugins and that folder: a link can lead to the copy or to the skills of another plugin, which lie
 * inside the cache too. The cache itself may be a link.
 */
private fun ownSkills(copy: Path, cache: Path): Path? = try {
  val named = cache.toRealPath().resolve(cache.relativize(copy)).resolve("skills")
  named.takeIf { copy.resolve("skills").toRealPath() == it }
}
catch (_: IOException) {
  null
}

private fun Path.toRealPathOrNull(): Path? = try { toRealPath() } catch (_: IOException) { null }

/**
 * The file of the skill [skill] in the folder [skills], as the path it really has. The file must lie in [root],
 * which is the real path of [skills] as it was checked: a link in the way that leads somewhere else is not followed.
 */
internal fun skillFileIn(skills: Path, root: Path, skill: String): Path? {
  val file = skills.resolve(skill).resolve("SKILL.md")
  if (!Files.isRegularFile(file)) return null
  return try {
    // The real file is what is given: the path through the place could lead elsewhere a moment later.
    file.toRealPath().takeIf { it.startsWith(root) }
  }
  catch (_: IOException) {
    null
  }
}

/** The folders in [dir], at most [LISTED] of them, among its first entries; none when it cannot be listed. */
private fun folders(dir: Path): List<Path> = try {
  if (!Files.isDirectory(dir)) emptyList() else Files.newDirectoryStream(dir).use { stream -> stream.asSequence().take(LISTED * 8).filter { Files.isDirectory(it) }.take(LISTED).toList() }
}
catch (_: IOException) {
  emptyList()
}

/** A skill's file longer than this is not shown. */
private const val SKILL_TEXT_MAX = 1_000_000

/**
 * The text of [file], as [skillFile] gave it, [max] bytes at most; null when it is longer, when it cannot be read,
 * and when the path is no longer what it was. Every folder on the way is opened from the folder above it and no
 * link is followed, the file's own name included: between the lookup and the click a folder may have become a link
 * to another place, and what lies there is never read. What is shown is the text read here, not the path opened
 * again. On a system that cannot open folders that way nothing is read. Reads the file: not for the UI thread.
 */
fun skillText(file: Path, max: Int = SKILL_TEXT_MAX): String? {
  val root = file.root ?: return null
  val names = (0 until file.nameCount).map { file.getName(it).toString() }
  if (names.isEmpty() || names.any { '/' in it }) return null
  return try {
    val bytes = j3.changes.readInside(root, names.joinToString("/"), strict = true) { j3.changes.firstBytes(it, max + 1) }
    if (bytes.size > max) null else String(bytes, Charsets.UTF_8)
  }
  catch (_: IOException) {
    null
  }
}
