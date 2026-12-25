package j3.agents

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.logger
import j3.J3Paths
import j3.threads.HomeGuard
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

private val LOG = logger<AgentInstaller>()

/** What a folder is called while it is deleted: never a version, so nothing takes what is left of it for an adapter. */
private const val GOING = "removing-"

/** Whether [name] is one that [removeOldAdapters] gives: a version, and the time in nanoseconds after it. Any other name is somebody else's. */
private fun isLeftover(name: String): Boolean {
  if (!name.startsWith(GOING)) return false
  val version = name.removePrefix(GOING).substringBeforeLast('-', "")
  return isVersion(version) && name.substringAfterLast('-').let { it.length == 19 && it.all(Char::isDigit) }
}

/** The place that the folder [version] goes to while it is deleted, beside it. */
internal fun goingPlace(version: Path): Path = version.resolveSibling(GOING + version.fileName + "-" + "%019d".format(System.nanoTime().coerceAtLeast(0)))

/** The folders of the adapters under `agents`: j3 cleans up in no other. */
private val ADAPTER_FOLDERS = listOf("claude-acp", "codex-acp")

/** Deletes what an abrupt end of j3 left under [root]: the folders of installs that ended half, and of versions that were being deleted. For the start of j3; an install that runs already is not touched. */
fun removeHalfInstalls(root: Path, folders: List<String> = ADAPTER_FOLDERS): Unit = synchronized(INSTALL_LOCK) {
  for (id in folders) {
    val folder = root.resolve(id)
    if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) continue
    val there = try { Files.newDirectoryStream(folder).use { it.toList() } } catch (_: IOException) { continue }
    for (each in there) {
      val name = each.fileName.toString()
      val half = name.startsWith(STAGING) && name.length > STAGING.length && name.removePrefix(STAGING).all(Char::isDigit)
      if ((half || isLeftover(name)) && Files.isDirectory(each, LinkOption.NOFOLLOW_LINKS)) delete(each)
    }
  }
}

private fun isVersion(name: String): Boolean = '.' in name && VERSION.matches(name)

/** As the other one, once the version of [pkg] is there whole. */
fun removeOldAdapters(root: Path, pkg: AgentPackage, running: () -> List<String>?): List<String> =
  if (AgentInstaller(root).installed(pkg) == null) emptyList() else removeOldAdapters(root, pkg.id, pkg.version, running)

/**
 * Deletes the folders of other versions of the adapter [id] than [pinned] under [root], and gives those versions. Only
 * once [pinned] is there whole, which whoever calls has made sure of, and none that a process runs from: [running] gives the commands of the
 * processes that j3 can see, null when they cannot be listed. No link is followed or deleted, and nothing whose name is no version.
 * One that could not be deleted is tried again the next time.
 */
@OptIn(ExperimentalPathApi::class)
fun removeOldAdapters(root: Path, id: String, pinned: String, running: () -> List<String>?): List<String> {
  val gone = ArrayList<String>()
  try {
    // The folder itself, and each in it, by its real place at this moment.
    val folder = root.toRealPath().resolve(id)
    if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) return emptyList()
    val there = Files.newDirectoryStream(folder).use { it.toList() }.filter { Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }
    for (left in there) if (isLeftover(left.fileName.toString())) delete(left)
    val old = there.filter { it.fileName.toString().let { name -> name != pinned && isVersion(name) } }
    if (old.isEmpty()) return emptyList()
    val commands = running() ?: return emptyList()
    for (each in old) {
      val version = each.fileName.toString()
      if (runsFrom(listOf(each, root.resolve(id).resolve(version)), commands)) continue
      if (each.toRealPath() != each) continue
      // Out of the way in one step: half a folder is never found by its version.
      val going = Files.move(each, goingPlace(each), StandardCopyOption.ATOMIC_MOVE)
      gone += version
      delete(going)
    }
  }
  catch (e: IOException) {
    LOG.info("j3 adapters: an old one was left (${e.javaClass.simpleName})")
  }
  return gone
}

@OptIn(ExperimentalPathApi::class)
private fun delete(folder: Path) {
  try { folder.deleteRecursively() } catch (e: Exception) { LOG.info("j3 adapters: an old one was not deleted whole (${e.javaClass.simpleName})") }
}

/** Whether one of [commands] names something in one of [places]: a folder as j3 writes its path, and as the system does. */
private fun runsFrom(places: List<Path>, commands: List<String>): Boolean = places.map { it.toString() + java.io.File.separator }.any { place -> commands.any { place in it } }

/** A broken adapter [name] in [folder] is not taken away under a process that runs from it, nor when the processes cannot be listed ([running]). */
internal fun refuseInUse(folder: Path, name: String, running: () -> List<String>?) {
  if (!Files.exists(folder)) return
  val commands = running()
  if (commands == null || runsFrom(listOf(folder, folder.toRealPath()), commands)) throw AgentInstallException(versionWord("adapter.inUse", name))
}

/** The programs and the words of all processes that this user can see; null when the list cannot be right. */
internal fun runningCommands(): List<String>? = try {
  val seen = ProcessHandle.allProcesses().toList()
  val commands = seen.flatMap { process -> process.info().let { listOfNotNull(it.command().orElse(null), it.commandLine().orElse(null)) } }
  // This process is always one of them, and always has a program.
  commands.takeIf { it.isNotEmpty() && seen.any { process -> process.pid() == ProcessHandle.current().pid() && process.info().command().isPresent } }
}
catch (_: Exception) {
  null
}

/** The clean-up of the old adapters, once for each agent in each run of j3. */
internal object AdapterCleanup {
  private val done = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

  /** The pinned adapter of [source] opened a session: it works, and the ones before it are needed no more. Off the caller's thread. */
  fun afterSession(source: AdapterSource) {
    // A test has no app, and folders of its own.
    val app = ApplicationManager.getApplication()?.takeIf { !it.isUnitTestMode } ?: return
    if (!done.add(source.agentId)) return
    app.executeOnPooledThread {
      HomeGuard.ensureOwned()
      if (!source.isWhole()) return@executeOnPooledThread
      val gone = removeOldAdapters(J3Paths.agents(), source.id, source.version, ::runningCommands)
      if (gone.isNotEmpty()) LOG.info("j3 adapters: deleted ${gone.size} of other versions")
      val node = source.own.build?.takeIf { source.own.shared.ready() != null } ?: return@executeOnPooledThread
      removeOldAdapters(J3Paths.home(), node.id, node.version, ::runningCommands)
    }
  }
}
