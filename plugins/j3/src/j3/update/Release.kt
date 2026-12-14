package j3.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

/*
 * What a release of j3 on GitHub says, and whether it is newer than the j3 that runs (issue #18, spec
 * 2026-12-11-j3-self-update-design.md, plan "Calls made" 2 to 4 and 9). Pure: nothing here reads the disk or the net.
 */

/** The one address that j3 asks: the newest release that is neither a draft nor a pre-release. */
const val RELEASES_LATEST_API: String = "https://api.github.com/repos/d1m1tr1/j3/releases/latest"

/** The one host the look asks. */
const val GITHUB_API_HOST: String = "api.github.com"

/** The page of the newest release, for `Open on GitHub`. */
const val RELEASES_LATEST_PAGE: String = "https://github.com/d1m1tr1/j3/releases/latest"

/** Where the window says it found the answer (`Found at`, `Asked`). */
const val FOUND_AT: String = "github.com/d1m1tr1/j3/releases/latest"

/** Each page of a release of j3 starts so: a page of the answer that does not is not opened. */
const val RELEASES_PAGES: String = "https://github.com/d1m1tr1/j3/releases/"

/** A file of a release: its [name], its [size] in bytes, its [url], and the SHA-256 that GitHub gives for it (64 small hex), or null. */
data class Asset(val name: String, val size: Long, val url: String, val sha256: String?)

/** A release: its [version] (the tag without `v`), its [tag], its [page] on GitHub, its [notes] as written, its files. */
data class Release(val version: String, val tag: String, val page: String, val notes: String, val assets: List<Asset>)

private val VERSION = Regex("\\d+(\\.\\d+){1,3}")
private val SHA256 = Regex("[0-9a-fA-F]{64}")
private val JSON = Json { ignoreUnknownKeys = true }

/** The version that [tag] names: one leading `v` taken off, then numbers and dots only; null for anything else. */
fun versionOfTag(tag: String): String? = tag.removePrefix("v").takeIf { VERSION.matches(it) }

/** The object of an answer, or null when the answer is no JSON object. */
private fun objectOf(json: String): JsonObject? = runCatching { JSON.parseToJsonElement(json) as? JsonObject }.getOrNull()

/** A JSON `true` or `false` at [key]; null for anything else, the text `"false"` too. */
private fun JsonObject.flag(key: String): Boolean? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

/** The tag that an answer names, whatever it is; null when the answer is no release. For the words of a tag that is no version. */
fun tagOf(json: String): String? = objectOf(json)?.text("tag_name")

/** The release an answer of `releases/latest` names; null for an answer that is not one, a draft, a pre-release, or a tag that is no version. */
fun releaseOf(json: String): Release? {
  val root = objectOf(json) ?: return null
  // GitHub gives neither as `latest`; j3 checks both again, and a field that is not `false` is not trusted.
  if (root.flag("draft") != false || root.flag("prerelease") != false) return null
  val tag = root.text("tag_name") ?: return null
  val version = versionOfTag(tag) ?: return null
  // Only a page of j3's own releases is opened; any other address in the answer gives the page of the newest release.
  val page = root.text("html_url")?.takeIf { it.startsWith(RELEASES_PAGES) && it.none { c -> c.isWhitespace() } } ?: RELEASES_LATEST_PAGE
  val assets = (root["assets"] as? JsonArray).orEmpty().mapNotNull { element ->
    val asset = element as? JsonObject ?: return@mapNotNull null
    val name = asset.text("name") ?: return@mapNotNull null
    val size = (asset["size"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it >= 0 } ?: return@mapNotNull null
    val url = asset.text("browser_download_url") ?: return@mapNotNull null
    Asset(name, size, url, sha256OfDigest(asset.text("digest")))
  }
  return Release(version, tag, page, root.text("body").orEmpty(), assets)
}

/** The hex of a `digest` of GitHub (`sha256:<64 hex>`), in small letters; null for any other. */
fun sha256OfDigest(digest: String?): String? {
  if (digest == null || !digest.startsWith("sha256:")) return null
  return digest.removePrefix("sha256:").takeIf { SHA256.matches(it) }?.lowercase()
}

/** < 0, 0, > 0 by numbers part by part (a missing part is 0); null when either is no version. */
fun compareJ3Versions(a: String, b: String): Int? {
  if (!VERSION.matches(a) || !VERSION.matches(b)) return null
  val left = a.split('.').map { it.toBigInteger() }
  val right = b.split('.').map { it.toBigInteger() }
  for (i in 0 until maxOf(left.size, right.size)) {
    val c = (left.getOrNull(i) ?: java.math.BigInteger.ZERO).compareTo(right.getOrNull(i) ?: java.math.BigInteger.ZERO)
    if (c != 0) return c
  }
  return 0
}

/** Whether [release] is newer than [own]; false when [own] is null (j3 does not know its own version). */
fun isNewer(release: Release, own: String?): Boolean = own != null && (compareJ3Versions(release.version, own) ?: 0) > 0

enum class Os { MAC, WINDOWS, LINUX, OTHER }

/** The system that runs j3. */
fun currentOs(): Os = when {
  com.intellij.openapi.util.SystemInfo.isMac -> Os.MAC
  com.intellij.openapi.util.SystemInfo.isWindows -> Os.WINDOWS
  com.intellij.openapi.util.SystemInfo.isLinux -> Os.LINUX
  else -> Os.OTHER
}

/** The name of j3's file for [os] on [arch] (Calls made 3); null when the release workflow makes none. */
fun fileNameFor(os: Os, arch: String): String? {
  val a = arch.lowercase()
  return when {
    os == Os.MAC && (a == "aarch64" || a == "arm64") -> "j3-aarch64.dmg"
    os == Os.WINDOWS && (a == "amd64" || a == "x86_64") -> "j3.exe"
    os == Os.LINUX && (a == "amd64" || a == "x86_64") -> "j3.tar.gz"
    else -> null
  }
}

/** The asset for this computer and its `.sha256` (Calls made 3); null when there is none, or its `.sha256` is not there. */
fun assetFor(release: Release, os: Os, arch: String): Pair<Asset, Asset>? {
  val name = fileNameFor(os, arch) ?: return null
  val file = release.assets.singleOrNull { it.name == name } ?: return null
  val sum = release.assets.singleOrNull { it.name == "$name.sha256" } ?: return null
  return file to sum
}

/** Whether the release has the file for this computer but no `.sha256` beside it: it cannot be proven, and is not offered. */
fun fileWithoutSum(release: Release, os: Os, arch: String): Boolean {
  val name = fileNameFor(os, arch) ?: return false
  return release.assets.any { it.name == name } && assetFor(release, os, arch) == null
}

private val COMMENT = Regex("<!--[\\s\\S]*?(-->|$)")
private val PICTURE = Regex("!\\[([^\\]]*)]\\([^)]*\\)")
private val TAG = Regex("</?[A-Za-z][^<>]*>")
private val LINK = Regex("\\[([^\\]]*)]\\(\\s*<?([^)\\s>]*)>?[^)]*\\)")
/** A definition of a link, also inside a quote or the item of a list: `> [r]: http://…`. */
private val LINK_DEFINITION = Regex("(?m)^[ \\t>]*(?:(?:[-*+]|\\d{1,9}[.)])[ \\t]+)?\\[[^\\]]+]:[ \\t]*<?(\\S*?)>?([ \\t].*)?$")

/**
 * Calls made 9: the text of the notes to draw, and whether it was cut. At most [max] characters are read, cut at the
 * last line end before it. HTML comments and tags are taken out first, again until none is left, so that no taking out
 * makes a new picture or tag. Then a picture becomes its `alt` text, and any other picture a link of it (`![` is `[`):
 * no picture is left, of any kind. A link and a definition of a link that is not `https` become plain words or go. A click on what is
 * left opens only `https` ([notesLinkOpens]).
 */
fun releaseNotes(body: String, max: Int = 20_000): Pair<String, Boolean> {
  val cut = body.length > max
  var text = if (!cut) body else body.substring(0, max).let { head -> head.lastIndexOf('\n').takeIf { it > 0 }?.let { head.substring(0, it) } ?: head }
  while (true) {
    val before = text
    text = TAG.replace(COMMENT.replace(text, ""), "")
    if (text == before) break
  }
  text = PICTURE.replace(text) { it.groupValues[1] }.replace("![", "[")
  text = LINK.replace(text) { found -> if (notesLinkOpens(found.groupValues[2])) found.value else found.groupValues[1] }
  text = LINK_DEFINITION.replace(text) { found -> if (notesLinkOpens(found.groupValues[1])) found.value else "" }
  return text.trimEnd() to cut
}

/** The name in Downloads that j3 makes for [asset] of [version] (Calls made 4), with [taken] asked for each name tried; null after `(9)`. */
fun downloadName(asset: Asset, version: String, taken: (String) -> Boolean): String? {
  if (!VERSION.matches(version)) return null
  // The name is made from the names j3 expects, never from the answer: any other name is not saved.
  val (stem, end) = when (asset.name) {
    "j3-aarch64.dmg" -> "j3-$version-aarch64" to ".dmg"
    "j3.exe" -> "j3-$version" to ".exe"
    "j3.tar.gz" -> "j3-$version" to ".tar.gz"
    else -> return null
  }
  return (1..9).map { if (it == 1) "$stem$end" else "$stem ($it)$end" }.firstOrNull { !taken(it) }
}

/** Whether a click on a link of the notes opens [url]: only a whole `https` address with a host, nothing else. */
fun notesLinkOpens(url: String): Boolean {
  if (!url.startsWith("https://") || url.any { it.isWhitespace() }) return false
  return runCatching { java.net.URI(url).host }.getOrNull().isNullOrEmpty().not()
}
