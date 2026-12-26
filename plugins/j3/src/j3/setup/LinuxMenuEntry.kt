package j3.setup

import com.intellij.ide.ApplicationInitializedListener
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.util.system.OS
import j3.J3Paths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** The line by which j3 knows an entry that it wrote itself. */
internal const val MENU_ENTRY_MARK = "X-J3-Entry=true"

/**
 * The entry of j3 in the menu of a Linux desktop, for the j3 unpacked in [app]. The dock takes the name and the icon of
 * a window from it; the archive has no installer that could write it. [data] is the user's folder for such entries
 * ([dataFolder]), [note] a file of j3's own that names the folder an entry was written for.
 */
internal class LinuxMenuEntry(private val app: Path, private val data: Path, private val note: Path) {
  /**
   * Writes the entry once for each folder that j3 runs from: one that the user changed or deleted since stays as it is.
   * An entry that is not j3's own, or a link, is never touched. True when it was written.
   */
  fun write(): Boolean {
    val program = app.resolve("bin/j3")
    val icon = app.resolve("bin/j3.svg")
    if (!Files.isRegularFile(program) || !Files.isRegularFile(icon)) return false
    if (app.toString().any { it.isISOControl() }) return false
    if (Files.exists(note) && Files.readString(note) == app.toString()) return false
    val file = data.resolve("applications/j3.desktop")
    if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || MENU_ENTRY_MARK !in Files.readAllLines(file)) return false
    }
    replace(file, """
      [Desktop Entry]
      Type=Application
      Name=j3
      Comment=A desk for coding agents
      Exec=${execValue(program.toString())}
      Icon=${icon.toString().replace("\\", "\\\\")}
      Terminal=false
      Categories=Development;
      StartupWMClass=j3
      StartupNotify=true
      $MENU_ENTRY_MARK
    """.trimIndent() + "\n")
    replace(note, app.toString())
    return true
  }

  private fun replace(file: Path, text: String) {
    Files.createDirectories(file.parent)
    val temp = Files.createTempFile(file.parent, ".j3-", ".tmp")
    try {
      Files.writeString(temp, text)
      Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
    finally {
      Files.deleteIfExists(temp)
    }
  }
}

/** [program] as the value of `Exec`: quoted as the desktop entry format says, then escaped as every value of it is. */
internal fun execValue(program: String): String {
  val quoted = program.replace("%", "%%").replace(Regex("[\"`$\\\\]")) { "\\" + it.value }
  return "\"" + quoted.replace("\\", "\\\\") + "\""
}

/** The user's folder for data: [named] (`XDG_DATA_HOME`) when it is a whole path, else the usual one in [home]. */
internal fun dataFolder(named: String?, home: String): Path =
  named?.takeIf { it.startsWith("/") }?.let(Path::of) ?: Path.of(home, ".local", "share")

/** Writes the [LinuxMenuEntry] of a packaged j3 as the app starts. */
internal class LinuxMenuEntryStarter : ApplicationInitializedListener {
  override suspend fun execute() {
    if (OS.CURRENT != OS.Linux || PluginManagerCore.isRunningFromSources() || J3Paths.inTest()) return
    withContext(Dispatchers.IO) {
      try {
        val data = dataFolder(System.getenv("XDG_DATA_HOME"), System.getProperty("user.home"))
        LinuxMenuEntry(PathManager.getHomeDir(), data, J3Paths.home().resolve("menu-entry.txt")).write()
      }
      catch (e: java.io.IOException) {
        logger<LinuxMenuEntryStarter>().warn("j3: the menu entry was not written", e)
      }
    }
  }
}
