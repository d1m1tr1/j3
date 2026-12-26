package j3.workspaces

import j3.form
import j3.projects.J3Projects
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributeView

@Serializable
private data class Record(val id: String, val name: String, val projects: List<String> = emptyList(), val lastUsed: Long? = null)

private val FORMAT = Json { ignoreUnknownKeys = true }

/** A record larger than this is not read: j3 never writes one. */
private const val RECORD_MAX = 1L shl 20

private const val RECORD = "workspace.json"

/** Which workspace is current, beside the records: a name with a dot, so no workspace's folder can have it. */
private const val CURRENT = "current.json"

/** The largest record of the current workspace that is read. */
private const val CURRENT_MAX = 1024L

@Serializable
private data class Current(val id: String)

/** What a record file held. */
private sealed interface Read {
  data object Missing : Read
  /** There, but not readable as a record of its folder: read as absent, and never written over. */
  data object Broken : Read
  data class Ok(val workspace: Workspace) : Read
}

/**
 * The workspaces of the j3 home [home]. A workspace's record is `home/workspaces/<id>/workspace.json`, in the folder
 * that is its internal project; [DEFAULT_ID]'s is `home/workspaces/default.json`, so nothing is written into
 * `home/workspace`. Until Default's record is first written it is [migrated] from [projects] (`projects.json`, which
 * this store only reads). Records are written whole through a temporary file and an atomic move, readable by the user
 * alone. A record that is broken, over 1 MB, of another id than its folder's, or reached through a link is read as
 * absent and never written over. A project folder in the j3 home is never one of a workspace's projects.
 */
class WorkspaceStore(
  private val home: Path,
  private val projects: () -> List<String> = { J3Projects(home.resolve("projects.json")).list() },
  private val clock: () -> Long = System::currentTimeMillis,
  /** Runs after a delete has checked the folder and before it removes anything: for a test to swap a folder in between. */
  private val beforeRemoval: () -> Unit = {},
  /** Runs before every write and delete: throws when this process does not own the home. */
  private val owned: () -> Unit = {},
) {
  private val lock = LOCK
  private val workspaces: Path = home.resolve("workspaces")

  /** Where the home really is, taken once at the first delete or write after the home exists and kept from then on. */
  @Volatile
  private var takenHome: Path? = null

  /**
   * [takenHome], taken now when it was not yet and the home is there: a delete starts from it, so a home swapped for a
   * link later leads nowhere else. Never taken again once taken.
   */
  private fun realHome(): Path? = synchronized(lock) {
    takenHome ?: runCatching { home.toRealPath() }.getOrNull()?.also { takenHome = it }
  }

  /** Every workspace: Default first, then the others by name. */
  fun list(): List<Workspace> = synchronized(lock) {
    val others = entries().mapNotNull { (read(it.resolve(RECORD), it.fileName.toString()) as? Read.Ok)?.workspace }
    listOf(default()) + others.sortedWith(compareBy({ it.name.lowercase() }, { it.id }))
  }

  /**
   * The workspace set current last ([setCurrent]), as `workspaces/current.json` names it; Default when none was set,
   * or the file is broken or names a workspace that is not there. Times of use never choose it.
   */
  fun current(): Workspace = synchronized(lock) {
    val all = list()
    val id = readCurrent() ?: return all.first()
    all.firstOrNull { it.id == id } ?: all.first()
  }

  /**
   * Makes [id] the current workspace, and notes it as used now for the list. False when there is no such workspace, or
   * what names it cannot be written.
   */
  fun setCurrent(id: String): Boolean = synchronized(lock) {
    if (list().none { it.id == id }) return false
    if (!writeText(workspaces.resolve(CURRENT), FORMAT.encodeToString(Current.serializer(), Current(id)))) return false
    touch(id, clock())
    true
  }

  private fun readCurrent(): String? {
    if (Files.isSymbolicLink(workspaces)) return null
    val file = workspaces.resolve(CURRENT)
    return try {
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > CURRENT_MAX) return null
      FORMAT.decodeFromString(Current.serializer(), Files.readString(file)).id.takeIf { isWorkspaceId(it) }
    }
    catch (_: Exception) {
      null
    }
  }

  /**
   * The internal folder to open for [id] ([folderOf]): null for an id j3 does not make, a workspace with no readable
   * record, and a folder that is a link or is reached through one. Default's folder may not exist yet.
   */
  fun folder(id: String): Path? = synchronized(lock) {
    val folder = folderOf(home, id) ?: return null
    if (id == DEFAULT_ID) return folder.takeIf { !Files.isSymbolicLink(it) && (!Files.exists(it, LinkOption.NOFOLLOW_LINKS) || Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS)) }
    folder.takeIf { ownFolder(it) && read(it.resolve(RECORD), id) is Read.Ok }
  }

  /**
   * Makes a workspace named [name] with no project, its folder and its record. [IllegalArgumentException] with the
   * words to show when the name is not one ([nameProblem]).
   */
  fun create(name: String): Workspace = synchronized(lock) {
    nameProblem(name, list().map { it.name })?.let { throw IllegalArgumentException(it) }
    check(!Files.isSymbolicLink(workspaces)) { "the workspaces folder is a link" }
    owned()
    Files.createDirectories(workspaces)
    // Every name in the folder is taken, broken records too: their folders are not reused.
    val taken = HashSet(names()).apply { add(DEFAULT_ID) }
    var id = workspaceId(name.trim(), taken)
    // A folder made meanwhile by another process takes its id too.
    while (!madeFolder(id)) {
      taken.add(id)
      id = workspaceId(name.trim(), taken)
    }
    val made = Workspace(id, name.trim(), emptyList(), null)
    check(write(workspaces.resolve(id).resolve(RECORD), made)) { "the record of a new workspace is too large" }
    made
  }

  private fun madeFolder(id: String): Boolean = try {
    Files.createDirectory(workspaces.resolve(id), *j3.ownerOnly(workspaces, folder = true))
    true
  }
  catch (_: FileAlreadyExistsException) {
    false
  }

  /** Renames [id]. False when there is no such workspace; [IllegalArgumentException] when the name is not one. */
  fun rename(id: String, name: String): Boolean = change(id) { workspace ->
    nameProblem(name, list().filter { it.id != id }.map { it.name })?.let { throw IllegalArgumentException(it) }
    workspace.copy(name = name.trim()).takeIf { it != workspace }
  }

  /** Adds the folder [path] to [id]. False when it was there already, is not absolute, or is in the j3 home. */
  fun addProject(id: String, path: String): Boolean {
    val folder = projectPath(path) ?: return false
    return change(id) { workspace -> if (workspace.projects.any { samePlace(it) == folder }) null else workspace.copy(projects = workspace.projects + folder) }
  }

  /** Takes the folder [path] out of [id]. The folder, its threads and `projects.json` are left as they are. */
  fun removeProject(id: String, path: String): Boolean {
    val folder = projectPath(path) ?: samePlace(path)
    return change(id) { workspace ->
      val left = workspace.projects.filterNot { samePlace(it) == folder }
      if (left.size == workspace.projects.size) null else workspace.copy(projects = left)
    }
  }

  /**
   * Takes the folder [path] out of [id] and says the index it had there; null when it was not there or [id] has no
   * readable record. Throws [IOException] when the record cannot be written. For the removal of a project.
   */
  fun removeProjectAt(id: String, path: String): Int? = synchronized(lock) {
    val folder = projectPath(path) ?: samePlace(path)
    var at: Int? = null
    val wrote = change(id) { workspace ->
      val index = workspace.projects.indexOfFirst { samePlace(it) == folder }
      if (index < 0) null else workspace.copy(projects = workspace.projects.filterIndexed { i, _ -> i != index }).also { at = index }
    }
    if (at != null && !wrote) throw IOException("the record of $id could not be written")
    if (wrote) at else null
  }

  /**
   * Puts the folder [path] into [id] at the index [at], or at the end when its list is shorter now. False when it is
   * there already, or [id] has no readable record (it was deleted meanwhile). Throws [IOException] when the record
   * cannot be written. Only this one path is put in: what another window changed meanwhile stays.
   */
  fun insertProjectAt(id: String, path: String, at: Int): Boolean = synchronized(lock) {
    val folder = projectPath(path) ?: return false
    var wanted = false
    val wrote = change(id) { workspace ->
      if (workspace.projects.any { samePlace(it) == folder }) null
      else workspace.copy(projects = workspace.projects.toMutableList().apply { add(at.coerceIn(0, size), folder) }).also { wanted = true }
    }
    if (wanted && !wrote) throw IOException("the record of $id could not be written")
    wrote
  }

  /** Runs [block] under the lock of every store of the process. A caller that takes [J3Projects]' lock too takes it inside this one, as [default] does. */
  fun <T> locked(block: () -> T): T = synchronized(lock) { block() }

  /**
   * Writes Default's record as [migrated] gives it now, when it has none yet: from then on a project added to
   * `projects.json` from another workspace does not come into Default. False when the record was there or could
   * not be written.
   */
  fun keepDefault(): Boolean = synchronized(lock) {
    if (Files.exists(recordOf(DEFAULT_ID), LinkOption.NOFOLLOW_LINKS)) return false
    change(DEFAULT_ID) { it }
  }

  /** Notes that [id] was used at [now]. */
  fun touch(id: String, now: Long): Boolean = change(id) { it.copy(lastUsed = now) }

  /**
   * Deletes the workspace [id]: its record and its internal folder, never through a link: a link inside is removed as
   * a link. Default, an id j3 does not make, and a workspace whose record cannot be read are refused (false).
   */
  fun delete(id: String): Boolean = synchronized(lock) {
    if (id == DEFAULT_ID) return false
    val folder = folderOf(home, id) ?: return false
    if (!ownFolder(folder) || read(folder.resolve(RECORD), id) !is Read.Ok) return false
    owned()
    beforeRemoval()
    removeTree(id)
  }

  /**
   * Removes `workspaces/<id>` with what is in it, each folder opened from the one above it without following a link,
   * from the root down through the real home taken when the store was made, so a folder swapped for a link after the
   * checks is not walked through. False, with nothing removed, where the
   * JDK's own file system or its stepwise folders are not there, or `workspaces/` or the folder is no longer a folder;
   * false too when an error stops it part way, with what was removed by then gone.
   */
  private fun removeTree(id: String): Boolean {
    val start = realHome() ?: return false
    val system = j3.code.ownFileSystem(path = start.toString()) ?: return false
    val names = start.map { it.toString() } + "workspaces"
    return try {
      var opened: java.nio.file.DirectoryStream<Path> = Files.newDirectoryStream(system.getPath(start.root.toString()))
      try {
        for (name in names) {
          val at = opened as? SecureDirectoryStream<Path> ?: return false
          val next = at.newDirectoryStream(system.getPath(name), LinkOption.NOFOLLOW_LINKS)
          opened.close()
          opened = next
        }
        removeIn(opened as? SecureDirectoryStream<Path> ?: return false, system.getPath(id))
      }
      finally {
        opened.close()
      }
      true
    }
    catch (_: IOException) {
      false
    }
  }

  /** Removes the folder [name] of [parent] and what is in it; a link inside is removed as a link. */
  private fun removeIn(parent: SecureDirectoryStream<Path>, name: Path) {
    parent.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS).use { folder ->
      for (entry in folder.map { it.fileName }) {
        val attributes = folder.getFileAttributeView(entry, BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS).readAttributes()
        if (attributes.isDirectory) removeIn(folder, entry) else folder.deleteFile(entry)
      }
    }
    parent.deleteDirectory(name)
  }

  /** Applies [edit] to [id] and writes the result; [edit] gives null for no change. False when nothing was written. */
  private fun change(id: String, edit: (Workspace) -> Workspace?): Boolean = synchronized(lock) {
    if (folderOf(home, id) == null || Files.isSymbolicLink(workspaces)) return false
    val file = recordOf(id)
    val current = when (val read = read(file, id)) {
      is Read.Ok -> read.workspace
      Read.Broken -> return false
      Read.Missing -> if (id == DEFAULT_ID) default() else return false
    }
    if (id != DEFAULT_ID && !ownFolder(file.parent)) return false
    val changed = edit(current) ?: return false
    Files.createDirectories(workspaces)
    write(file, changed)
  }

  private fun default(): Workspace =
    (read(recordOf(DEFAULT_ID), DEFAULT_ID) as? Read.Ok)?.workspace
    ?: migrated(projects().mapNotNull { projectPath(it) }).single()

  private fun recordOf(id: String): Path = if (id == DEFAULT_ID) workspaces.resolve("$DEFAULT_ID.json") else workspaces.resolve(id).resolve(RECORD)

  /** The folders of the workspaces other than Default, not through a link. */
  private fun entries(): List<Path> =
    names().filter { it != DEFAULT_ID && isWorkspaceId(it) }.map { workspaces.resolve(it) }.filter { ownFolder(it) }

  private fun names(): List<String> {
    if (Files.isSymbolicLink(workspaces) || !Files.isDirectory(workspaces)) return emptyList()
    return Files.newDirectoryStream(workspaces).use { stream -> stream.map { it.fileName.toString() } }
  }

  /** A folder right inside `workspaces/`, which is itself no link. */
  private fun ownFolder(folder: Path): Boolean =
    !Files.isSymbolicLink(workspaces) && folder.parent == workspaces && Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)

  private fun read(file: Path, id: String): Read {
    if (Files.isSymbolicLink(workspaces)) return if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) Read.Broken else Read.Missing
    if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return Read.Missing
    return try {
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > RECORD_MAX) return Read.Broken
      val record = FORMAT.decodeFromString(Record.serializer(), Files.readString(file))
      if (record.id != id || record.name.isBlank()) Read.Broken
      else Read.Ok(Workspace(record.id, record.name.trim(), record.projects.mapNotNull { projectPath(it) }.distinct(), record.lastUsed))
    }
    catch (_: Exception) {
      Read.Broken
    }
  }

  /** Writes the record of [workspace]; false, with the file as it was, when it would be too large to be read again. */
  private fun write(file: Path, workspace: Workspace): Boolean =
    writeText(file, FORMAT.encodeToString(Record.serializer(), Record(workspace.id, workspace.name, workspace.projects, workspace.lastUsed)))

  /**
   * Writes [text] whole to [file] through a temporary file and an atomic move, readable by the user alone; false when
   * it is over 1 MB. A `workspaces/` swapped for a link between the check here and the move can put this small file
   * into the link's target: left so, as a write takes nothing away and whoever can swap folders in j3's own home can
   * write there anyway.
   */
  private fun writeText(file: Path, text: String): Boolean {
    owned()
    if (text.toByteArray(Charsets.UTF_8).size > RECORD_MAX) return false
    if (Files.isSymbolicLink(workspaces)) return false
    realHome()
    Files.createDirectories(file.parent)
    val temp = Files.createTempFile(file.parent, ".${file.fileName}", ".tmp", *j3.ownerOnly(file.parent, folder = false))
    try {
      Files.writeString(temp, text)
      Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
    finally {
      Files.deleteIfExists(temp)
    }
    return true
  }

  /** [path] as a project of a workspace: absolute and normalised; null when it is not, or is in the j3 home. */
  private fun projectPath(path: String): String? {
    val written = runCatching { Path.of(path) }.getOrNull() ?: return null
    if (!written.isAbsolute) return null
    val normal = written.normalize()
    if (inside(normal, home.toAbsolutePath().normalize())) return null
    val homeNow = runCatching { home.toRealPath() }.getOrNull()
    val real = realOf(normal)
    if (homeNow != null && real != null && inside(real, homeNow)) return null
    return samePlace(normal.form())
  }

  private fun inside(path: Path, folder: Path): Boolean = path.startsWith(folder)

  /** Where [path] really is: its nearest folder that exists, its links followed, with the missing rest after it. */
  private fun realOf(path: Path): Path? {
    var existing: Path = path
    while (!Files.exists(existing)) existing = existing.parent ?: return null
    val real = runCatching { existing.toRealPath() }.getOrNull() ?: return null
    return real.resolve(existing.relativize(path)).normalize()
  }

  private companion object {
    /** One lock for every store of the process: two stores of one home do not write over each other. */
    val LOCK = Any()
  }
}
