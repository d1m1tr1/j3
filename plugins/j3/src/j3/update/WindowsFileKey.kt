package j3.update

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.win32.StdCallLibrary
import java.nio.file.FileSystems
import java.nio.file.Path

/** FILE_ID_INFO holds a volume serial number and the two halves of a 128-bit file ID. */
internal data class WindowsFileKey(val volume: Long, val low: Long, val high: Long)

@Suppress("FunctionName")
internal interface WindowsFileApi : StdCallLibrary {
  fun CreateFileW(name: WString, access: Int, share: Int, security: Pointer?, creation: Int, flags: Int, template: Pointer?): Pointer?
  fun GetFileInformationByHandleEx(handle: Pointer, kind: Int, info: Pointer, size: Int): Int
  fun CloseHandle(handle: Pointer): Int
}

private const val READ_ATTRIBUTES = 0x80
private const val SHARE_READ_WRITE_DELETE = 7
private const val OPEN_EXISTING = 3
private const val OPEN_REPARSE_POINT = 0x00200000
private const val DIRECTORY = 0x10
private const val REPARSE_POINT = 0x400
private const val ATTRIBUTE_TAG_INFO = 9
private const val FILE_ID_INFO = 18

private val kernel by lazy { Native.load("kernel32", WindowsFileApi::class.java) }

/** Use the local Windows provider only. A failed lookup must never authorize a rename or deletion. */
internal fun windowsFileKey(path: Path): WindowsFileKey? {
  if (path.fileSystem !== FileSystems.getDefault() || !path.isAbsolute) return null
  return try {
    readWindowsFileKey(kernel, path.toString())
  }
  catch (_: LinkageError) {
    null
  }
  catch (e: RuntimeException) {
    com.intellij.diagnostic.rethrowControlFlowException(e)
    null
  }
}

internal fun readWindowsFileKey(api: WindowsFileApi, path: String): WindowsFileKey? {
  val handle = api.CreateFileW(WString(path), READ_ATTRIBUTES, SHARE_READ_WRITE_DELETE, null, OPEN_EXISTING, OPEN_REPARSE_POINT, null)
    ?: return null
  if (Pointer.nativeValue(handle) == -1L) return null
  try {
    Memory(24).use { info ->
      if (api.GetFileInformationByHandleEx(handle, ATTRIBUTE_TAG_INFO, info, 8) == 0) return null
      if (info.getInt(0) and (DIRECTORY or REPARSE_POINT) != 0) return null
      if (api.GetFileInformationByHandleEx(handle, FILE_ID_INFO, info, 24) == 0) return null
      val key = WindowsFileKey(info.getLong(0), info.getLong(8), info.getLong(16))
      return key.takeUnless { it.low == 0L && it.high == 0L }
    }
  }
  finally {
    api.CloseHandle(handle)
  }
}
