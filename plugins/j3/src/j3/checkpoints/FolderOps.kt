package j3.checkpoints

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/**
 * Makes folders and links below one folder that it holds open. Nothing is made by a path: each folder on the way is
 * opened from the one above it, a link is never followed, and the new folder or link is made in the folder that is
 * open then. What lies at the new name is never replaced.
 *
 * This keeps a link from leading the new folder or link to another place. It does not keep a folder in its place:
 * a folder that is moved elsewhere while it is open still gets what is made in it.
 */
internal interface FolderOps : AutoCloseable {
  /**
   * Makes the empty folder [name] in the folder that the names [parent] lead to from the held folder. [parentKey] is
   * the file key of the folder the caller holds open for the same place: when the two are not one folder, nothing
   * is made. [lastMoment] runs when the folder is open, just before the new one is made. Fails with
   * [java.nio.file.FileAlreadyExistsException] when something lies at [name].
   */
  fun makeFolder(parent: List<String>, name: String, parentKey: Any?, lastMoment: (() -> Unit)? = null)

  /** As [makeFolder], for a link that names [target]. */
  fun makeLink(parent: List<String>, name: String, target: String, parentKey: Any?, lastMoment: (() -> Unit)? = null)

  /**
   * Whether the names [parent] lead from the held folder, each opened from the one above it with no link followed,
   * to the folder that [key] names. False when one of them is a link now, is gone, or is another folder.
   */
  fun isFolder(parent: List<String>, key: Any?): Boolean

  /**
   * What the link [name] names, in the folder that [parent] leads to; that folder must be the one [parentKey]
   * names, as for [makeFolder]. The link is read, never followed.
   */
  fun readLink(parent: List<String>, name: String, parentKey: Any?): String

  /**
   * Gives [name] in the folder that [parent] leads to the whole [mode]: the permissions with the set-id and sticky
   * bits. That folder must be the one [parentKey] names, and [name] the file that [key] names: another file that
   * took the name meanwhile keeps its mode. A link at [name] is refused, not followed, and a pipe does not hold the call.
   */
  fun setMode(parent: List<String>, name: String, parentKey: Any?, mode: Int, key: Any?)
}

/** The text of the first [length] of [bytes] in [encoding], only when it gives back the same bytes; null otherwise. */
internal fun exactText(bytes: ByteArray, length: Int, encoding: java.nio.charset.Charset): String? =
  String(bytes, 0, length, encoding).takeIf { it.toByteArray(encoding).contentEquals(bytes.copyOf(length)) }

/** [FolderOps] through the system's own calls (`openat`, `mkdirat`, `symlinkat`), on macOS and Linux. */
internal object NativeFolders {
  @Suppress("FunctionName")
  private interface LibC : Library {
    fun open(path: ByteArray, flags: Int): Int
    fun openat(fd: Int, path: ByteArray, flags: Int): Int
    fun mkdirat(fd: Int, path: ByteArray, mode: Int): Int
    fun symlinkat(target: ByteArray, fd: Int, path: ByteArray): Int
    fun readlinkat(fd: Int, path: ByteArray, buf: ByteArray, size: Long): Long
    fun fchmod(fd: Int, mode: Int): Int
    fun renameatx_np(fromFd: Int, from: ByteArray, toFd: Int, to: ByteArray, flags: Int): Int
    fun renameat2(fromFd: Int, from: ByteArray, toFd: Int, to: ByteArray, flags: Int): Int
    fun close(fd: Int): Int
  }

  /** What differs between the systems: the flags for opening a folder without following a link, and how an open folder is told from another. */
  private class Calls(
    val libc: LibC, val openFolder: Int,
    /** The flags for opening a file or a folder to read, without following a link and without waiting on a pipe. */
    val openNoLink: Int,
    val sameFolder: (fd: Int, key: Any) -> Boolean,
    /** A rename from a name in one open folder to a name in another that refuses a taken name. */
    val rename: (from: Int, fromName: ByteArray, to: Int, toName: ByteArray) -> Int,
    /** The errors that say this disk or system cannot rename so. */
    val notHere: Set<Int>,
  )

  private const val ENOENT = 2
  private const val EEXIST = 17
  private const val EXDEV = 18

  /** A seam for tests: the calls count as ones that could not be loaded. */
  @Volatile internal var notLoaded = false

  private val calls: Calls? by lazy {
    try {
      val os = System.getProperty("os.name").orEmpty()
      val arch = System.getProperty("os.arch").orEmpty()
      when {
        // O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC, as each system numbers them.
        os.startsWith("Mac") -> {
          val libc = Native.load("c", LibC::class.java)
          // The form of `fstat` that fills the layout read below. On Intel the plain name is an older form.
          val fstat = NativeLibrary.getInstance("c").getFunction(if (arch == "aarch64" || arch == "arm64") "fstat" else "fstat\$INODE64")
          Calls(libc, 0x100000 or 0x100 or 0x1000000, openNoLink = 0x100 or 0x1000000 or 0x4, sameFolder = { fd, key ->
            val stat = Memory(512)
            // `(dev=<hex>,ino=<decimal>)` is how the JDK writes the key of a file on these systems.
            val wanted = Regex("\\(dev=([0-9a-f]+),ino=(\\d+)\\)").matchEntire(key.toString())
            wanted != null && fstat.invokeInt(arrayOf(fd, stat)) == 0 &&
            (stat.getInt(0).toLong() and 0xffffffffL) == (java.lang.Long.parseUnsignedLong(wanted.groupValues[1], 16) and 0xffffffffL) &&
            java.lang.Long.toUnsignedString(stat.getLong(8)) == wanted.groupValues[2]
          },
            // RENAME_EXCL. ENOTSUP: a file system that cannot do it.
            rename = { from, fromName, to, toName -> libc.renameatx_np(from, fromName, to, toName, 0x4) }, notHere = setOf(45))
        }
        os.startsWith("Linux") && arch in setOf("amd64", "x86_64", "aarch64", "arm64") -> {
          val libc = Native.load("c", LibC::class.java)
          val flags = if (arch == "amd64" || arch == "x86_64") 0x10000 or 0x20000 or 0x80000 else 0x4000 or 0x8000 or 0x80000
          val noLink = (if (arch == "amd64" || arch == "x86_64") 0x20000 or 0x80000 else 0x8000 or 0x80000) or 0x800
          // The name of an open file there leads to the file itself, wherever its path leads by now.
          Calls(libc, flags, noLink, sameFolder = { fd, key -> Files.readAttributes(Path.of("/proc/self/fd/$fd"), BasicFileAttributes::class.java).fileKey() == key },
                // RENAME_NOREPLACE. EINVAL: a file system that cannot do it; ENOSYS: a system that has no such call.
                rename = { from, fromName, to, toName -> libc.renameat2(from, fromName, to, toName, 0x1) }, notHere = setOf(22, 38))
        }
        else -> null
      }
    }
    catch (_: Throwable) {
      null
    }
  }

  /** Whether this is a system the calls are known for: macOS, and Linux on the two common processors. */
  private val expected: Boolean = run {
    val os = System.getProperty("os.name").orEmpty()
    os.startsWith("Mac") || os.startsWith("Linux") && System.getProperty("os.arch").orEmpty() in setOf("amd64", "x86_64", "aarch64", "arm64")
  }

  /** Whether this system has the calls. Without them a restore makes folders and links as the JDK lets it. */
  val supported: Boolean get() = j3.agents.ON_WINDOWS || calls != null

  /**
   * Holds [root] open, for making folders and links below it. Null on a system the calls are not known for. Fails
   * when [root] cannot be opened as a folder, is not the folder that [rootKey] names, or the calls of a system that
   * has them could not be loaded.
   */
  fun open(root: Path, rootKey: Any): FolderOps? {
    if (j3.agents.ON_WINDOWS) return j3.disk.WindowsFolderOps.open(j3.disk.CoreDisk.get(), root, rootKey)
    val system = calls.takeUnless { notLoaded }
                 // A system that has the calls is never served the weaker way because they did not load.
                 ?: if (expected) throw IOException("the system's calls for making a folder in an open folder could not be loaded") else return null
    val fd = system.libc.open(bytes(root.toString()), system.openFolder)
    if (fd < 0) throw IOException("the folder could not be opened (${Native.getLastError()})")
    val same = try { system.sameFolder(fd, rootKey) } catch (_: Exception) { false }
    if (!same) {
      system.libc.close(fd)
      throw IOException("the folder is not the folder it was")
    }
    return Held(system, fd)
  }

  /** How a rename that did not fail ended: it was done, the two folders are on two disks, or this disk cannot do it in one step. */
  enum class Renamed { DONE, OTHER_DISK, NOT_HERE }

  /**
   * Renames [fromName] in [fromFolder] to [toName] in [toFolder], in one step of the system that refuses a taken
   * name: what lies at [toName], also a thing that came there a moment ago, is never replaced. Each folder is opened
   * with no link followed and must be the folder that its key ([fromKey], [toKey]) names; else nothing is done. A
   * link at [fromName] is renamed as a link. A change of case alone is done where the disk does it in this step.
   * [lastMoment] runs when both folders are open, just before the rename: for tests. Fails with
   * [java.nio.file.FileAlreadyExistsException] when [toName] is taken. Null on a system the calls are not known for.
   */
  fun renameExclusive(fromFolder: Path, fromKey: Any?, fromName: String, toFolder: Path, toKey: Any?, toName: String, lastMoment: (() -> Unit)? = null): Renamed? {
    if (j3.agents.ON_WINDOWS) return j3.disk.WindowsFolderOps.renameExclusive(j3.disk.CoreDisk.get(), fromFolder, fromKey, fromName, toFolder, toKey, toName, lastMoment)
    val system = calls.takeUnless { notLoaded }
                 ?: if (expected) throw IOException("the system's calls for a rename in an open folder could not be loaded") else return null
    for (part in listOf(fromName, toName)) if (part.isEmpty() || part == "." || part == ".." || '/' in part) throw IOException("$part is not the name of one file")
    val from = openHeld(system, fromFolder, fromKey)
    try {
      val to = openHeld(system, toFolder, toKey)
      try {
        lastMoment?.invoke()
        val done = try { system.rename(from, bytes(fromName), to, bytes(toName)) } catch (_: UnsatisfiedLinkError) { throw IOException("this system cannot rename a file in one step") }
        if (done == 0) return Renamed.DONE
        // No rename here ever replaces: a disk that ignores case does a change of case alone in the step above (APFS), or refuses it as taken.
        return when (val error = Native.getLastError()) {
          EEXIST -> throw java.nio.file.FileAlreadyExistsException(toName)
          EXDEV -> Renamed.OTHER_DISK
          ENOENT -> throw java.nio.file.NoSuchFileException(fromName)
          in system.notHere -> Renamed.NOT_HERE
          else -> throw IOException("$fromName could not be renamed ($error)")
        }
      }
      finally {
        system.libc.close(to)
      }
    }
    finally {
      system.libc.close(from)
    }
  }

  /** Opens [folder] with no link followed in its last place, and only when it is the folder that [key] names. */
  private fun openHeld(system: Calls, folder: Path, key: Any?): Int {
    val fd = system.libc.open(bytes(folder.toString()), system.openFolder)
    if (fd < 0) throw IOException("${folder.fileName} is not a folder that can be opened (${Native.getLastError()})")
    val same = key != null && try { system.sameFolder(fd, key) } catch (_: Exception) { false }
    if (!same) {
      system.libc.close(fd)
      throw IOException("${folder.fileName} is not the folder it was")
    }
    return fd
  }


  private fun bytes(text: String): ByteArray {
    if ('\u0000' in text) throw IOException("a name holds a character no name can hold")
    // As the JDK names a file to the system: UTF-8 on macOS, with the letters as they are, and the system's own encoding elsewhere.
    val encoded = text.toByteArray(encoding)
    if (String(encoded, encoding) != text) throw IOException("a name cannot be written in this system's encoding")
    return encoded + 0
  }

  private val mac = System.getProperty("os.name").orEmpty().startsWith("Mac")
  private val encoding: java.nio.charset.Charset =
    if (mac) Charsets.UTF_8 else try { java.nio.charset.Charset.forName(System.getProperty("sun.jnu.encoding")) } catch (_: Exception) { Charsets.UTF_8 }

  private class Held(private val system: Calls, private val root: Int) : FolderOps {
    private var closed = false

    override fun makeFolder(parent: List<String>, name: String, parentKey: Any?, lastMoment: (() -> Unit)?) =
      inFolder(parent, name, parentKey, lastMoment) { folder -> system.libc.mkdirat(folder, bytes(name), 0x1ff) }

    override fun makeLink(parent: List<String>, name: String, target: String, parentKey: Any?, lastMoment: (() -> Unit)?) =
      inFolder(parent, name, parentKey, lastMoment) { folder -> system.libc.symlinkat(bytes(target), folder, bytes(name)) }

    override fun isFolder(parent: List<String>, key: Any?): Boolean {
      if (closed || key == null) return false
      for (part in parent) if (part.isEmpty() || part == "." || part == ".." || '/' in part) return false
      var folder = root
      try {
        for (part in parent) {
          val next = system.libc.openat(folder, bytes(part), system.openFolder)
          if (next < 0) return false
          if (folder != root) system.libc.close(folder)
          folder = next
        }
        return try { system.sameFolder(folder, key) } catch (_: Exception) { false }
      }
      finally {
        if (folder != root) system.libc.close(folder)
      }
    }

    override fun readLink(parent: List<String>, name: String, parentKey: Any?): String = atFolder(parent, name, parentKey) { folder ->
      val buffer = ByteArray(4096)
      val length = system.libc.readlinkat(folder, bytes(name), buffer, buffer.size.toLong())
      if (length < 0) throw IOException("$name could not be read as a link (${Native.getLastError()})")
      if (length >= buffer.size) throw IOException("$name names a place too long to read")
      // A link is made again from this text: one whose bytes the text does not give back is not copied as another.
      exactText(buffer, length.toInt(), encoding) ?: throw IOException("$name names a place that cannot be written in this system's encoding")
    }

    override fun setMode(parent: List<String>, name: String, parentKey: Any?, mode: Int, key: Any?) = atFolder(parent, name, parentKey) { folder ->
      if (key == null) throw IOException("$name is not known by its key")
      val file = system.libc.openat(folder, bytes(name), system.openNoLink)
      if (file < 0) throw IOException("$name could not be opened (${Native.getLastError()})")
      try {
        val same = try { system.sameFolder(file, key) } catch (_: Exception) { false }
        if (!same) throw IOException("$name is not the file it was")
        if (system.libc.fchmod(file, mode and 0xfff) != 0) throw IOException("$name did not take its mode (${Native.getLastError()})")
      }
      finally {
        system.libc.close(file)
      }
    }

    private fun inFolder(parent: List<String>, name: String, parentKey: Any?, lastMoment: (() -> Unit)?, make: (Int) -> Int) =
      atFolder(parent, name, parentKey) { folder ->
        lastMoment?.invoke()
        if (make(folder) != 0) {
          val error = Native.getLastError()
          if (error == EEXIST) throw java.nio.file.FileAlreadyExistsException((parent + name).joinToString("/"))
          throw IOException("$name could not be made (${error})")
        }
      }

    /** Runs [act] with the folder that [parent] leads to, opened from the held one with no link followed, and only when it is the folder [parentKey] names. */
    private fun <T> atFolder(parent: List<String>, name: String, parentKey: Any?, act: (Int) -> T): T {
      if (closed) throw IOException("the folder is not held any more")
      for (part in parent + name) if (part.isEmpty() || part == "." || part == ".." || '/' in part) throw IOException("$part is not the name of one file")
      var folder = root
      try {
        for (part in parent) {
          val next = system.libc.openat(folder, bytes(part), system.openFolder)
          if (next < 0) throw IOException("$part is not a folder that can be opened (${Native.getLastError()})")
          if (folder != root) system.libc.close(folder)
          folder = next
        }
        val same = parentKey != null && try { system.sameFolder(folder, parentKey) } catch (_: Exception) { false }
        if (!same) throw IOException("${parent.joinToString("/").ifEmpty { "the folder" }} is not the folder it was")
        return act(folder)
      }
      finally {
        if (folder != root) system.libc.close(folder)
      }
    }

    override fun close() {
      if (!closed) {
        closed = true
        system.libc.close(root)
      }
    }
  }
}
