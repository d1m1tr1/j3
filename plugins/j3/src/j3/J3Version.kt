package j3

import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.diagnostic.Logger

/** The file in the app that holds the version of j3, and nothing else. The release workflow compares a tag with it. */
const val VERSION_FILE = "j3/version.txt"

private val VERSION = Regex("\\d+(\\.\\d+){1,3}")

/**
 * The version that [read] gives, the text of [VERSION_FILE]. When the file is not there, cannot be read or holds no
 * version, it is the version of the [platform], and [say] gets one line about it.
 */
fun releaseVersion(read: () -> String?, platform: () -> String, say: (String) -> Unit): String {
  val text = try { read()?.trim() } catch (e: java.io.IOException) { null }
  if (text != null && VERSION.matches(text)) return text
  say("j3: $VERSION_FILE holds no version, so the version of the platform is shown")
  return platform()
}

/** The version that [read] gives when it is one; null for no file, a file that cannot be read, or anything else in it. */
fun ownVersion(read: () -> String?): String? = (try { read()?.trim() } catch (e: java.io.IOException) { null })?.takeIf { VERSION.matches(it) }

private fun readVersionFile(): String? = J3Version::class.java.classLoader.getResourceAsStream(VERSION_FILE)?.use { it.readAllBytes().decodeToString() }

/** The version of j3 that this app shows. Read once. */
object J3Version {
  val shown: String by lazy {
    releaseVersion(
      read = ::readVersionFile,
      platform = { ApplicationInfo.getInstance().fullVersion },
      say = { Logger.getInstance(J3Version::class.java).warn(it) },
    )
  }

  /** The version of j3 when [VERSION_FILE] holds one; null when it does not (a build by hand): then no release is newer. */
  val own: String? by lazy { ownVersion(::readVersionFile) }
}
