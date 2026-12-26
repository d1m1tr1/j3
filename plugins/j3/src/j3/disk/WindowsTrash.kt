package j3.disk

import com.sun.jna.platform.win32.Shell32
import com.sun.jna.platform.win32.ShellAPI
import java.io.IOException
import java.nio.file.Path

private const val DELETE = 3

/** Into the bin of the system, and not erased, wherever its disk has one. */
private const val CAN_UNDO = 0x0040

/** The question that every delete can have is not asked: j3 has asked. */
private const val NOT_ASKED = 0x0010

/** Where a file would be erased, on a disk with no bin or for a file too large for it, Windows asks the user first. */
private const val WARN_OF_ERASING = 0x4000

/** The longest path that the shell takes. It refuses a longer one, or reads only its start. */
private const val SHELL_PATH = 259

/** What the shell of Windows answered: its [code], 0 for done, and whether the user or it left something out. */
internal class ShellAnswer(val code: Int, val aborted: Boolean)

/** The shell's delete of one path, with its flags. */
private fun shellDelete(path: String, flags: Int): ShellAnswer {
  val asked = ShellAPI.SHFILEOPSTRUCT()
  asked.wFunc = DELETE
  asked.pFrom = asked.encodePaths(arrayOf(path))
  asked.fFlags = flags.toShort()
  val code = Shell32.INSTANCE.SHFileOperation(asked)
  return ShellAnswer(code, asked.fAnyOperationsAborted)
}

/**
 * Moves what lies at the whole path [path] to the bin of Windows. Where Windows would erase it, it asks the user
 * itself, and nothing happens without that yes. Fails when it is not done.
 */
@Throws(IOException::class)
internal fun recycle(path: Path, shell: (path: String, flags: Int) -> ShellAnswer = ::shellDelete) {
  val name = path.toString()
  if (name.length > SHELL_PATH) throw IOException("its path is too long for the bin of the system")
  val answer = shell(name, CAN_UNDO or NOT_ASKED or WARN_OF_ERASING)
  if (answer.code != 0) throw IOException("the system answered ${answer.code}")
  if (answer.aborted) throw IOException("it was not agreed to")
}
