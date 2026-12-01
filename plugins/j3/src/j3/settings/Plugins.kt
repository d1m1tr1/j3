package j3.settings

import j3.git.lineOf

/*
 * Settings › Plugins, the pure parts: whether a plugin the user picked from disk can be installed, and the rows of
 * the page. A plugin's descriptor is a file of someone else's: every field is shown on one line and cut, and
 * nothing in it is taken for anything but text. j3 contacts nobody here.
 */

/**
 * What a plugin's descriptor says: its [id], [name], [version] and [vendor], the builds of the platform it runs on
 * ([sinceBuild] to [untilBuild], each as written, null when not said), the ids of the modules and plugins it
 * [requires], and for an added plugin that did not start, why ([failure]).
 */
data class PluginFacts(val id: String, val name: String, val version: String, val vendor: String, val sinceBuild: String?, val untilBuild: String?, val requires: List<String>, val failure: String? = null)

/** What j3 is built on: the platform's [build], the [modules] it has and the ids of the [plugins] it brings. */
data class PlatformFacts(val build: String, val modules: Set<String>, val plugins: Set<String>)

const val INSTALL_WARNING: String = "A plugin can read your files and run programs."
const val PLUGINS_ADDED: String = "ADDED BY YOU"
const val PLUGINS_OWN: String = "PART OF J3"
const val PLUGINS_RESTART_NOTE: String = "Changes take effect after a restart."
const val REFUSED_PAID: String = "It requires a module j3 does not have (part of a paid IDE)."
const val PLUGINS_INSTALL: String = "Install from disk…"
const val PLUGINS_RESTART: String = "Restart j3"
const val NEEDS_PRESENT: String = "all present"
const val NOT_A_PLUGIN: String = "This is not a plugin j3 can read."

/** The marketplace switch and its sentence. j3's own words name no vendor and no host (user's ruling of 2026-12-01). */
const val MARKETPLACE_SWITCH: String = "Browse the plugin marketplace"
const val MARKETPLACE_NOTE: String = "Turn on to browse and install plugins from the plugin marketplace. While off, j3 contacts no plugin server."
const val MARKETPLACE_BROWSE: String = "Browse plugins…"

const val ARCHIVE_OUTSIDE: String = "Nothing was installed: the archive holds a file outside its own folder."
const val ARCHIVE_EMPTY: String = "This is not a plugin: the archive is empty."
const val ARCHIVE_ROOT: String = "Nothing was installed: the archive does not hold one plugin folder."
const val ARCHIVE_TOO_LARGE: String = "Nothing was installed: the archive holds more files than j3 reads of a plugin."
const val ARCHIVE_ENTRIES_MAX: Int = 200_000

/** Whether the platform's installer copies the file [fileName] as it is: a `.jar`, by that exact ending. Anything else it unpacks. */
fun copiedAsJar(fileName: String): Boolean = fileName.endsWith(".jar")

/** Whether the platform's own plugin browser may open: only with the marketplace switch stored on, whoever asks for it. */
fun pluginBrowserAllowed(isPluginBrowser: Boolean, marketplace: Boolean): Boolean = !isPluginBrowser || marketplace

/**
 * Why the archive whose entries are named [entries] is refused before it is read; null when every entry stays in
 * the folder it is unpacked to. Refused: no file at all, and an entry that leaves the folder (`..` as a part, a
 * name from the top, a drive, a backslash that some systems take for a separator). A [zip] is unpacked into one
 * folder that replaces the plugin's folder of that name: all of it is in one folder with a plain name. A jar is
 * copied as it is.
 */
fun archiveProblem(entries: List<String>, zip: Boolean = true): String? {
  if (entries.size > ARCHIVE_ENTRIES_MAX) return ARCHIVE_TOO_LARGE
  var files = 0
  var root: String? = null
  for (entry in entries) {
    if (entry.startsWith("/") || entry.startsWith("\\") || (entry.length > 1 && entry[1] == ':')) return ARCHIVE_OUTSIDE
    val parts = entry.split('/', '\\')
    if (parts.any { it == ".." }) return ARCHIVE_OUTSIDE
    // The platform replaces the folder named by the first part of the archive: it is one plain name for all of it.
    if (zip) {
      // The installer names the folder it replaces by the name as written, and unpacks a backslash as a separator.
      if ('\\' in entry) return ARCHIVE_ROOT
      if (parts.dropLastWhile { it.isEmpty() }.any { it == "." || it.isEmpty() }) return ARCHIVE_ROOT
      if (root == null) root = parts[0] else if (parts[0] != root) return ARCHIVE_ROOT
    }
    if (!entry.endsWith("/")) files++
  }
  return if (files == 0) ARCHIVE_EMPTY else null
}

/** The modules of the platform every plugin may ask for: not worth a word in what a plugin needs. */
private const val PLATFORM_MODULES = "com.intellij.modules."
private const val NEEDS_NAMED = 6

/**
 * What the plugin that [requires] these ids needs, by the [names] j3 has for its plugins: `Needs: Terminal, YAML`.
 * An id without a name is a part of the platform (whatever j3 lacks refuses the plugin before this is said), and
 * its module name is not shown; null when nothing is left.
 */
fun needsLine(requires: List<String>, names: Map<String, String>): String? {
  val needed = requires.asSequence().filter { !it.startsWith(PLATFORM_MODULES) && it.isNotBlank() }.distinct()
    .mapNotNull { id -> names[id]?.takeIf { it.isNotBlank() }?.let { lineOf(it.take(400), 80) } }.toList()
  if (needed.isEmpty()) return null
  val shown = needed.take(if (needed.size > NEEDS_NAMED) 1 else NEEDS_NAMED)
  return "Needs: " + shown.joinToString(", ") + if (needed.size > shown.size) " and ${needed.size - shown.size} more" else ""
}

/**
 * Why an added plugin did not start, in j3's words, by the [kind] of reason the platform gave (the simple name of
 * its class); null for one the user turned off.
 */
fun pluginFailure(kind: String?): String? = when (kind) {
  "PluginIsMarkedDisabled" -> null
  "DependencyIsNotResolved", "DependencyIsExcluded", "DependencyIsNotVisible", "RequiredContentModuleIsExcluded" -> "It requires a module or plugin j3 does not have."
  "PluginIsIncompatibleWithProduct" -> "It is built for another version of the platform."
  "PluginVersionIsSuperseded" -> "A newer version of it is installed."
  "PluginDeclaresConflictingId" -> "j3 has a plugin with the same id."
  else -> "j3 could not start it."
}

/**
 * Whether a restart is needed for what is on to be what was [loaded] at start: a plugin [installing] or [removing]
 * in this run, or an [added] one that is on and was not loaded, or was loaded and is now among the [disabled]. One
 * that failed at start is left out: a restart does not change it.
 */
fun pluginsPending(added: List<PluginFacts>, loaded: Set<String>, disabled: Set<String>, installing: List<PluginFacts>, removing: Set<String>): Boolean {
  if (installing.isNotEmpty() || removing.isNotEmpty()) return true
  return added.any { it.failure == null && (it.id in loaded) == (it.id in disabled) }
}

/** Modules that only a paid product of the platform's vendor has. j3 does not work around their absence. */
private val PAID_MODULES = setOf("com.intellij.modules.ultimate", "com.intellij.modules.database", "com.intellij.database")

private const val REQUIRES_READ = 500
private const val BUILD_PARTS = 6
private const val ANY = Int.MAX_VALUE

/** A build as numbers (`253.2100.7`; `*` and `SNAPSHOT` are the highest there is; a product's letters before it aside), or null when it is none. */
private fun buildOf(text: String): IntArray? {
  if (text.isEmpty() || text.length > 60) return null
  val dash = text.indexOf('-')
  val numbers = if (dash > 0 && text.substring(0, dash).all { it in 'A'..'Z' }) text.substring(dash + 1) else text
  val parts = numbers.split('.')
  if (parts.size > BUILD_PARTS) return null
  val out = IntArray(parts.size)
  for ((k, part) in parts.withIndex()) {
    out[k] = when {
      part == "*" || part == "SNAPSHOT" -> ANY
      part.isEmpty() || part.length > 9 || part.any { it !in '0'..'9' } -> return null
      else -> part.toInt()
    }
    // After a `*` nothing more is said.
    if (out[k] == ANY && k != parts.size - 1) return null
  }
  return out
}

/** How [a] stands to [b], number by number; a missing number is [missing]. */
private fun compare(a: IntArray, b: IntArray, missing: Int): Int {
  for (k in 0 until maxOf(a.size, b.size)) {
    val left = if (k < a.size) a[k] else if (a.isNotEmpty() && a[a.size - 1] == ANY) ANY else missing
    val right = if (k < b.size) b[k] else 0
    if (left != right) return left.compareTo(right)
  }
  return 0
}

/**
 * Why the plugin of [descriptor] cannot be installed in j3 on [platform], as one sentence under `<name> cannot be
 * installed`; null when it can. Refused: a descriptor without an id, an id j3 has itself, a plugin built for other
 * builds of the platform, and one that requires a module or plugin j3 does not have — said plainly for a module of
 * a paid IDE.
 */
fun installRefusal(descriptor: PluginFacts, platform: PlatformFacts): String? {
  if (descriptor.id.isBlank()) return "This is not a plugin: it says no id."
  if (descriptor.id in platform.plugins) return "j3 already has a plugin with this id."
  val since = descriptor.sinceBuild?.trim()?.takeIf { it.isNotEmpty() }
  val until = descriptor.untilBuild?.trim()?.takeIf { it.isNotEmpty() }
  val from = since?.let { buildOf(it) ?: return "It says a version range that cannot be read." }
  val to = until?.let { buildOf(it) ?: return "It says a version range that cannot be read." }
  val build = buildOf(platform.build.trim())
  if (build != null) {
    val shown = lineOf(platform.build, 60)
    if (from != null && compare(from, build, 0) > 0) return "It is built for another version of the platform: it needs $since or newer, and j3 is built on $shown."
    if (to != null && compare(to, build, 0) < 0) return "It is built for another version of the platform: it needs $until or older, and j3 is built on $shown."
  }
  if (descriptor.requires.size > REQUIRES_READ) return "It requires more than j3 reads of a plugin."
  if (descriptor.requires.any { it.isBlank() }) return "It says a requirement that cannot be read."
  val missing = descriptor.requires.filter { it !in platform.modules && it !in platform.plugins }.distinct()
  if (missing.isEmpty()) return null
  if (missing.any { it in PAID_MODULES }) return REFUSED_PAID
  val first = lineOf(missing[0].take(500), 120)
  return if (missing.size == 1) "It requires $first, which j3 does not have." else "It requires $first and ${missing.size - 1} more, which j3 does not have."
}

private fun name(descriptor: PluginFacts): String = lineOf(descriptor.name.take(500), 120).ifEmpty { lineOf(descriptor.id.take(500), 120) }

private fun version(descriptor: PluginFacts): String = lineOf(descriptor.version.take(200), 40)

/** The head of a refusal: `Database Tools cannot be installed`. */
fun refusalTitle(name: String): String = lineOf(name.take(500), 120) + " cannot be installed"

/** After the file in the question before an install: the vendor as the plugin names itself, `· vendor Vendor s.r.o.` */
fun installVendor(vendor: String): String = "· vendor " + lineOf(vendor.take(500), 120)

/** The question before anything is installed: `Install Docker 253.1?` */
fun installTitle(descriptor: PluginFacts): String = "Install " + listOf(name(descriptor), version(descriptor)).filter { it.isNotEmpty() }.joinToString(" ") + "?"

/**
 * One row of the page. An [added] plugin has `Remove` and a switch ([on]); one of j3's own is always on and says
 * `bundled` for its version. [note] stands dim beside it (`off: failed at start`, `always on`), and [why] is what
 * `Why?` shows for a plugin that failed. A [pending] row is installed or removed at the next start: it has neither.
 */
data class PluginRow(val id: String, val name: String, val version: String, val vendor: String, val added: Boolean, val on: Boolean, val note: String?, val why: String?, val pending: Boolean = false)

/**
 * The rows: the plugins the user [added] first, then j3's own ([bundled]), each by name. An added plugin is off
 * when it is among the [disabled], when it failed at start, and when j3 has a plugin of its id (j3's wins). Those
 * [installing] in this run and those [removing] say what the restart does; an installed one stands for the plugin
 * of its id it replaces.
 */
fun pluginRows(bundled: List<PluginFacts>, added: List<PluginFacts>, disabled: Set<String>, installing: List<PluginFacts> = emptyList(), removing: Set<String> = emptySet()): List<PluginRow> {
  val own = HashSet<String>(bundled.size * 2)
  for (plugin in bundled) own += plugin.id
  val coming = HashSet<String>(installing.size * 2)
  for (plugin in installing) coming += plugin.id
  val out = ArrayList<PluginRow>(bundled.size + added.size + installing.size)
  for (plugin in installing) {
    out += PluginRow(lineOf(plugin.id.take(800), 200), name(plugin), version(plugin), lineOf(plugin.vendor.take(500), 120), true, true, "on after a restart", null, pending = true)
  }
  for (plugin in added) {
    // Replaced at the restart by the one being installed.
    if (plugin.id in coming) continue
    if (plugin.id in removing) {
      out += PluginRow(lineOf(plugin.id.take(800), 200), name(plugin), version(plugin), lineOf(plugin.vendor.take(500), 120), true, false, "removed at restart", null, pending = true)
      continue
    }
    val note = when {
      plugin.id in own -> "off: j3 has its own"
      plugin.failure != null -> "off: failed at start"
      plugin.id in disabled -> "off"
      else -> null
    }
    out += PluginRow(lineOf(plugin.id.take(800), 200), name(plugin), version(plugin), lineOf(plugin.vendor.take(500), 120), true, note == null, note, plugin.failure?.let { lineOf(it.take(1_200), 300) })
  }
  for (plugin in bundled) out += PluginRow(lineOf(plugin.id.take(800), 200), name(plugin), "bundled", "", false, true, "always on", null)
  return out.sortedWith(compareBy<PluginRow> { !it.added }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
}

/** The id of the platform's core: it is the app itself, and no plugin a person turns on or off. */
private const val PLATFORM_CORE = "com.intellij"

/**
 * The plugins of j3's own part of the page: those it brings, without the platform's core and without a part whose
 * name names another product ([j3.foreignNames]): such a name would be j3's page naming a vendor.
 */
fun shownBundled(bundled: List<PluginFacts>): List<PluginFacts> =
  bundled.filter { it.id != PLATFORM_CORE && j3.foreignNames(it.name).isEmpty() && j3.foreignNames(it.id.substringAfterLast('.')).isEmpty() }

/** The heads of the page's two parts with how many rows each has; a part without rows has no head. */
fun pluginSections(rows: List<PluginRow>): List<Pair<String, Int>> {
  val added = rows.count { it.added }
  return listOfNotNull((PLUGINS_ADDED to added).takeIf { added > 0 }, (PLUGINS_OWN to rows.size - added).takeIf { rows.size > added })
}
