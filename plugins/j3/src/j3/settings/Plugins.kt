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

/** The question before anything is installed: `Install Docker 253.1?` */
fun installTitle(descriptor: PluginFacts): String = "Install " + listOf(name(descriptor), version(descriptor)).filter { it.isNotEmpty() }.joinToString(" ") + "?"

/**
 * One row of the page. An [added] plugin has `Remove` and a switch ([on]); one of j3's own is always on and says
 * `bundled` for its version. [note] stands dim beside it (`off: failed at start`, `always on`), and [why] is what
 * `Why?` shows for a plugin that failed.
 */
data class PluginRow(val id: String, val name: String, val version: String, val vendor: String, val added: Boolean, val on: Boolean, val note: String?, val why: String?)

/**
 * The rows: the plugins the user [added] first, then j3's own ([bundled]), each by name. An added plugin is off
 * when it is among the [disabled], when it failed at start, and when j3 has a plugin of its id (j3's wins).
 */
fun pluginRows(bundled: List<PluginFacts>, added: List<PluginFacts>, disabled: Set<String>): List<PluginRow> {
  val own = HashSet<String>(bundled.size * 2)
  for (plugin in bundled) own += plugin.id
  val out = ArrayList<PluginRow>(bundled.size + added.size)
  for (plugin in added) {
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

/** The heads of the page's two parts with how many rows each has; a part without rows has no head. */
fun pluginSections(rows: List<PluginRow>): List<Pair<String, Int>> {
  val added = rows.count { it.added }
  return listOfNotNull((PLUGINS_ADDED to added).takeIf { added > 0 }, (PLUGINS_OWN to rows.size - added).takeIf { rows.size > added })
}
