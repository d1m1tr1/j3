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
}

/** [FolderOps] through the system's own calls (`openat`, `mkdirat`, `symlinkat`), on macOS and Linux. */
internal object NativeFolders {
  @Suppress("FunctionName")
  private interface LibC : Library {
    fun open(path: ByteArray, flags: Int): Int
    fun openat(fd: Int, path: ByteArray, flags: Int): Int
    fun mkdirat(fd: Int, path: ByteArray, mode: Int): Int
    fun symlinkat(target: ByteArray, fd: Int, path: ByteArray): Int
    fun renameatx_np(fromFd: Int, from: ByteArray, toFd: Int, to: ByteArray, flags: Int): Int
    fun renameat2(fromFd: Int, from: ByteArray, toFd: Int, to: ByteArray, flags: Int): Int
    fun close(fd: Int): Int
  }

  /** What differs between the systems: the flags for opening a folder without following a link, and how an open folder is told from another. */
  private class Calls(
    val libc: LibC, val openFolder: Int, val sameFolder: (fd: Int, key: Any) -> Boolean,
    /** A rename from a name in one open folder to a name in another; [exclusive] refuses a taken name. */
    val rename: (from: Int, fromName: ByteArray, to: Int, toName: ByteArray, exclusive: Boolean) -> Int,
    /** The errors that say this disk or system cannot rename so. */
    val notHere: Set<Int>,
  )

  private const val ENOENT = 2
  private const val EEXIST = 17
  private const val EXDEV = 18
  private const val ENOTEMPTY_MAC = 66
  private const val ENOTEMPTY_LINUX = 39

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
          Calls(libc, 0x100000 or 0x100 or 0x1000000, sameFolder = { fd, key ->
            val stat = Memory(512)
            // `(dev=<hex>,ino=<decimal>)` is how the JDK writes the key of a file on these systems.
            val wanted = Regex("\\(dev=([0-9a-f]+),ino=(\\d+)\\)").matchEntire(key.toString())
            wanted != null && fstat.invokeInt(arrayOf(fd, stat)) == 0 &&
            (stat.getInt(0).toLong() and 0xffffffffL) == (java.lang.Long.parseUnsignedLong(wanted.groupValues[1], 16) and 0xffffffffL) &&
            java.lang.Long.toUnsignedString(stat.getLong(8)) == wanted.groupValues[2]
          },
            // RENAME_EXCL. ENOTSUP: a file system that cannot do it.
            rename = { from, fromName, to, toName, exclusive -> libc.renameatx_np(from, fromName, to, toName, if (exclusive) 0x4 else 0) }, notHere = setOf(45))
        }
        os.startsWith("Linux") && arch in setOf("amd64", "x86_64", "aarch64", "arm64") -> {
          val libc = Native.load("c", LibC::class.java)
          val flags = if (arch == "amd64" || arch == "x86_64") 0x10000 or 0x20000 or 0x80000 else 0x4000 or 0x8000 or 0x80000
          // The name of an open file there leads to the file itself, wherever its path leads by now.
          Calls(libc, flags, sameFolder = { fd, key -> Files.readAttributes(Path.of("/proc/self/fd/$fd"), BasicFileAttributes::class.java).fileKey() == key },
                // RENAME_NOREPLACE. EINVAL: a file system that cannot do it; ENOSYS: a system that has no such call.
                rename = { from, fromName, to, toName, exclusive -> libc.renameat2(from, fromName, to, toName, if (exclusive) 0x1 else 0) }, notHere = setOf(22, 38))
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
  val supported: Boolean get() = calls != null

  /**
   * Holds [root] open, for making folders and links below it. Null on a system the calls are not known for. Fails
   * when [root] cannot be opened as a folder, is not the folder that [rootKey] names, or the calls of a system that
   * has them could not be loaded.
   */
  fun open(root: Path, rootKey: Any): FolderOps? {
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
   * link at [fromName] is renamed as a link. A change of case alone on a disk that ignores case is done too.
   * [lastMoment] runs when both folders are open, just before the rename: for tests. Fails with
   * [java.nio.file.FileAlreadyExistsException] when [toName] is taken. Null on a system the calls are not known for.
   */
  fun renameExclusive(fromFolder: Path, fromKey: Any?, fromName: String, toFolder: Path, toKey: Any?, toName: String, lastMoment: (() -> Unit)? = null): Renamed? {
    val system = calls.takeUnless { notLoaded }
                 ?: if (expected) throw IOException("the system's calls for a rename in an open folder could not be loaded") else return null
    for (part in listOf(fromName, toName)) if (part.isEmpty() || part == "." || part == ".." || '/' in part) throw IOException("$part is not the name of one file")
    val from = openHeld(system, fromFolder, fromKey)
    try {
      val to = openHeld(system, toFolder, toKey)
      try {
        lastMoment?.invoke()
        val done = try { system.rename(from, bytes(fromName), to, bytes(toName), true) } catch (_: UnsatisfiedLinkError) { throw IOException("this system cannot rename a file in one step") }
        if (done == 0) return Renamed.DONE
        var error = Native.getLastError()
        if (error == EEXIST && fromName != toName && fromName.equals(toName, ignoreCase = true) && sameFile(fromFolder.resolve(fromName), toFolder.resolve(toName)) &&
            try { system.sameFolder(to, fromKey!!) } catch (_: Exception) { false }) {
          // A disk that ignores case and did not do it in the step above: the new name is the file's own, so a plain rename only changes the case.
          if (system.rename(from, bytes(fromName), to, bytes(toName), false) == 0) return Renamed.DONE
          error = Native.getLastError()
        }
        return when (error) {
          EEXIST, ENOTEMPTY_MAC, ENOTEMPTY_LINUX -> throw java.nio.file.FileAlreadyExistsException(toName)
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

  private fun sameFile(a: Path, b: Path): Boolean = try {
    val nofollow = java.nio.file.LinkOption.NOFOLLOW_LINKS
    Files.readAttributes(a, BasicFileAttributes::class.java, nofollow).fileKey()?.let { it == Files.readAttributes(b, BasicFileAttributes::class.java, nofollow).fileKey() } == true
  }
  catch (_: IOException) {
    false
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

    private fun inFolder(parent: List<String>, name: String, parentKey: Any?, lastMoment: (() -> Unit)?, make: (Int) -> Int) {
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
        lastMoment?.invoke()
        if (make(folder) != 0) {
          val error = Native.getLastError()
          if (error == EEXIST) throw java.nio.file.FileAlreadyExistsException((parent + name).joinToString("/"))
          throw IOException("$name could not be made (${error})")
        }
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
