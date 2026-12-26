package j3

import com.sun.jna.LastErrorException
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.platform.win32.Advapi32
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.win32.StdCallLibrary
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Path

/*
 * What `rwx------` and `rw-------` are on Windows: the list of who may do what has one entry, the user, and nothing comes
 * down from the folder above. Java can write such a list, but neither closes it to the folder above nor says whether it
 * is closed, so Windows is asked itself. What it holds then is read back and compared: a disk with no such lists
 * (FAT, many network shares) takes everything and keeps nothing.
 */

/** What Windows is asked for one file or folder. A text here is a security descriptor as Windows writes it (`O:…D:…`). */
internal interface OwnerDisk {
  /** The user of this process, as Windows numbers users (`S-1-5-…`). */
  fun user(): String

  /** Makes the new folder or file [path] with [rights] from its first moment. */
  fun make(path: Path, folder: Boolean, rights: String)

  /** Gives [path] the [rights], and the ones it has then. Never through a link; refused when it is not a [kind]. */
  fun close(path: Path, kind: OwnKind, rights: String): String

  /** [rights] in the words Windows uses for them when it is asked. */
  fun inItsWords(rights: String): String
}

/**
 * The rights of a folder or a file that is [user]'s alone. What is made in the folder later gets the same entry. With
 * [admins], for an installer, Windows and its administrators have them too: a setup that asks for an administrator's
 * password runs as that one, and could not read its own file.
 */
internal fun aloneRights(user: String, folder: Boolean, admins: Boolean = false): String {
  val who = if (admins) listOf(user, "SY", "BA") else listOf(user)
  return "O:${user}D:P" + who.joinToString("") { "(A;${if (folder) "OICI" else ""};FA;;;$it)" }
}

/** How a list came to be (`AI`, `AR`) says nothing about who is in it. `P`, closed to the folder above, does. */
private val HOW_MADE = Regex("D:(P?)(?:AI|AR)+\\(")

private fun plainRights(rights: String): String = HOW_MADE.replace(rights) { "D:${it.groupValues[1]}(" }

/** [makeForOwner] on Windows. */
internal fun makeForOwner(path: Path, folder: Boolean, disk: OwnerDisk) {
  disk.make(path, folder, aloneRights(disk.user(), folder))
  try {
    keepForOwner(path, if (folder) OwnKind.FOLDER else OwnKind.FILE, disk)
  }
  catch (e: IOException) {
    // It was made here and is empty.
    runCatching { java.nio.file.Files.deleteIfExists(path) }
    throw e
  }
}

/** [keepForOwner] on Windows. */
internal fun keepForOwner(path: Path, kind: OwnKind, disk: OwnerDisk, admins: Boolean = false) {
  val wanted = aloneRights(disk.user(), kind == OwnKind.FOLDER, admins)
  val has = disk.close(path, kind, wanted)
  if (plainRights(has) != plainRights(disk.inItsWords(wanted))) throw IOException("this disk does not keep a file for its owner alone")
}

@Suppress("FunctionName")
private interface SecurityApi : StdCallLibrary {
  fun ConvertStringSecurityDescriptorToSecurityDescriptorW(text: WString, revision: Int, descriptor: PointerByReference, size: IntByReference?): Int
  fun ConvertSecurityDescriptorToStringSecurityDescriptorW(descriptor: Pointer, revision: Int, parts: Int, text: PointerByReference, length: IntByReference?): Int
  fun GetSecurityDescriptorOwner(descriptor: Pointer, owner: PointerByReference, defaulted: IntByReference): Int
  fun GetSecurityDescriptorDacl(descriptor: Pointer, present: IntByReference, dacl: PointerByReference, defaulted: IntByReference): Int
  fun GetKernelObjectSecurity(handle: Pointer, parts: Int, descriptor: Pointer?, size: Int, needed: IntByReference): Int
  fun SetSecurityInfo(handle: Pointer, type: Int, parts: Int, owner: Pointer?, group: Pointer?, dacl: Pointer?, sacl: Pointer?): Int
}

@Suppress("FunctionName")
private interface FileApi : StdCallLibrary {
  fun CreateDirectoryW(name: WString, security: Pointer): Int
  fun CreateFileW(name: WString, access: Int, share: Int, security: Pointer?, creation: Int, flags: Int, template: Pointer?): Pointer?
  fun GetFileInformationByHandleEx(handle: Pointer, kind: Int, info: Pointer, size: Int): Int
  fun CloseHandle(handle: Pointer): Int
  fun LocalFree(memory: Pointer): Pointer?
}

private const val OWNER = 1
private const val DACL = 4
private const val CLOSED_TO_ABOVE = 0x80000000.toInt()
private const val FILE_OBJECT = 1
private const val READ_ATTRIBUTES = 0x80
private const val READ_RIGHTS = 0x00020000
private const val WRITE_RIGHTS = 0x00040000
private const val WRITE_OWNER = 0x00080000
private const val WRITE = 0x40000000
private const val SHARE_ALL = 7
private const val CREATE_NEW = 1
private const val OPEN_EXISTING = 3
private const val NORMAL = 0x80
private const val OF_FOLDERS_TOO = 0x02000000
private const val NOT_THROUGH_A_LINK = 0x00200000
private const val ATTRIBUTE_TAG_INFO = 9
private const val DIRECTORY = 0x10
private const val REPARSE_POINT = 0x400
private const val UNIX_SOCKET = 0x80000023.toInt()
private const val FILE_EXISTS = 80
private const val ALREADY_EXISTS = 183

/** Windows itself. */
internal object WindowsOwnerDisk : OwnerDisk {
  private val security by lazy { Native.load("advapi32", SecurityApi::class.java) }
  private val files by lazy { Native.load("kernel32", FileApi::class.java) }

  private val me: String by lazy {
    val token = WinNT.HANDLEByReference()
    if (!Advapi32.INSTANCE.OpenProcessToken(Kernel32.INSTANCE.GetCurrentProcess(), WinNT.TOKEN_QUERY, token)) failed("the user")
    try {
      val size = IntByReference()
      Advapi32.INSTANCE.GetTokenInformation(token.value, WinNT.TOKEN_INFORMATION_CLASS.TokenUser, null, 0, size)
      val user = WinNT.TOKEN_USER(size.value)
      if (!Advapi32.INSTANCE.GetTokenInformation(token.value, WinNT.TOKEN_INFORMATION_CLASS.TokenUser, user, size.value, size)) failed("the user")
      Advapi32Util.convertSidToStringSid(user.User.Sid)
    }
    finally {
      Kernel32.INSTANCE.CloseHandle(token.value)
    }
  }

  override fun user(): String = asked { me }

  override fun make(path: Path, folder: Boolean, rights: String): Unit = asked {
    withDescriptor(rights) { descriptor ->
      // SECURITY_ATTRIBUTES: its size, the descriptor, and that no other program gets the handle.
      Memory(3L * Native.POINTER_SIZE).use { with ->
        with.clear()
        with.setInt(0, with.size().toInt())
        with.setPointer(Native.POINTER_SIZE.toLong(), descriptor)
        val name = WString(path.toAbsolutePath().toString())
        if (folder) {
          if (files.CreateDirectoryW(name, with) == 0) notMade(path)
        }
        else {
          val made = files.CreateFileW(name, WRITE, SHARE_ALL, with, CREATE_NEW, NORMAL or NOT_THROUGH_A_LINK, null)
          if (isNone(made)) notMade(path)
          files.CloseHandle(made!!)
        }
      }
    }
    Unit
  }

  override fun close(path: Path, kind: OwnKind, rights: String): String = asked {
    // The owner may always change the list, but the owner only where the list says so: that is asked for only where another one owns it.
    withOpen(path, kind, 0) { handle ->
      if (ownerIn(rightsOf(handle)) == ownerIn(inItsWords(rights))) closed(handle, rights, withOwner = false) else null
    } ?: withOpen(path, kind, WRITE_OWNER) { handle -> closed(handle, rights, withOwner = true) }
  }

  private fun ownerIn(rights: String): String = rights.substringBefore("D:")

  private fun <T> withOpen(path: Path, kind: OwnKind, more: Int, use: (Pointer) -> T): T {
    val handle = files.CreateFileW(WString(path.toAbsolutePath().toString()), READ_ATTRIBUTES or READ_RIGHTS or WRITE_RIGHTS or more, SHARE_ALL, null,
                                   OPEN_EXISTING, OF_FOLDERS_TOO or NOT_THROUGH_A_LINK, null)
    if (isNone(handle)) failed("open")
    try {
      if (!isA(kind, handle!!)) throw IOException("not a plain ${kind.name.lowercase()}")
      return use(handle)
    }
    finally {
      files.CloseHandle(handle!!)
    }
  }

  /** Gives what is open as [handle] the [rights], its owner too [withOwner], and says which it has then. */
  private fun closed(handle: Pointer, rights: String, withOwner: Boolean): String {
    withDescriptor(rights) { descriptor ->
      val owner = PointerByReference()
      val dacl = PointerByReference()
      if (security.GetSecurityDescriptorOwner(descriptor, owner, IntByReference()) == 0) failed("owner")
      val present = IntByReference()
      if (security.GetSecurityDescriptorDacl(descriptor, present, dacl, IntByReference()) == 0) failed("list")
      // No list at all is everybody: never written.
      if (present.value == 0 || dacl.value == null) throw IOException("no list of rights")
      val parts = DACL or CLOSED_TO_ABOVE or if (withOwner) OWNER else 0
      val answer = security.SetSecurityInfo(handle, FILE_OBJECT, parts, owner.value.takeIf { withOwner }, null, dacl.value, null)
      if (answer != 0) throw IOException("rights could not be set ($answer)")
    }
    return rightsOf(handle)
  }

  override fun inItsWords(rights: String): String = asked { withDescriptor(rights, ::textOf) }

  private fun isA(kind: OwnKind, handle: Pointer): Boolean = Memory(8).use { info ->
    if (files.GetFileInformationByHandleEx(handle, ATTRIBUTE_TAG_INFO, info, 8) == 0) failed("kind")
    val attributes = info.getInt(0)
    val folder = attributes and DIRECTORY != 0
    val link = attributes and REPARSE_POINT != 0
    when (kind) {
      OwnKind.FOLDER -> folder && !link
      OwnKind.FILE -> !folder && !link
      // Windows keeps a socket as a file that points elsewhere, with a mark of its own.
      OwnKind.SOCKET -> !folder && link && info.getInt(4) == UNIX_SOCKET
    }
  }

  private fun rightsOf(handle: Pointer): String {
    val needed = IntByReference()
    security.GetKernelObjectSecurity(handle, OWNER or DACL, null, 0, needed)
    if (needed.value <= 0) failed("read")
    return Memory(needed.value.toLong()).use { descriptor ->
      if (security.GetKernelObjectSecurity(handle, OWNER or DACL, descriptor, needed.value, needed) == 0) failed("read")
      textOf(descriptor)
    }
  }

  private fun textOf(descriptor: Pointer): String {
    val text = PointerByReference()
    if (security.ConvertSecurityDescriptorToStringSecurityDescriptorW(descriptor, 1, OWNER or DACL, text, null) == 0) failed("text")
    try {
      return text.value.getWideString(0)
    }
    finally {
      files.LocalFree(text.value)
    }
  }

  private fun <T> withDescriptor(rights: String, use: (Pointer) -> T): T {
    val descriptor = PointerByReference()
    if (security.ConvertStringSecurityDescriptorToSecurityDescriptorW(WString(rights), 1, descriptor, null) == 0) failed("descriptor")
    try {
      return use(descriptor.value)
    }
    finally {
      files.LocalFree(descriptor.value)
    }
  }

  private fun isNone(handle: Pointer?): Boolean = handle == null || Pointer.nativeValue(handle) == -1L

  private fun notMade(path: Path): Nothing {
    val error = Native.getLastError()
    if (error == FILE_EXISTS || error == ALREADY_EXISTS) throw FileAlreadyExistsException(path.toString())
    throw IOException("Windows did not make it ($error)")
  }

  /** The step and the number that Windows gives, and no path: this can be in a log. */
  private fun failed(step: String): Nothing = throw IOException("Windows refused: $step (${Native.getLastError()})")

  /** A Windows that does not answer is a refusal like any other. */
  private fun <T> asked(ask: () -> T): T = try {
    ask()
  }
  catch (e: LinkageError) {
    throw IOException("Windows was not asked", e)
  }
  catch (e: LastErrorException) {
    throw IOException("Windows refused", e)
  }
  catch (e: com.sun.jna.platform.win32.Win32Exception) {
    throw IOException("Windows refused", e)
  }
}
