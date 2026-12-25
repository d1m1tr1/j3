package j3.agents

import com.intellij.openapi.diagnostic.logger
import j3.J3Paths
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

private val LOG = logger<AdapterSource>()

/**
 * The adapter of the agent [agentId], and how j3 comes to it. It lies in `agents/<id>/<version>`, and needs a Node.js of
 * [minNode] or newer: the one of this computer ([nodeHere]), else j3's [own].
 */
internal abstract class AdapterSource(val agentId: String, val id: String, val version: String, val minNode: Int, val own: OwnNode = OwnNode.NONE) {
  /** The one install of it in the app, for a thread, the background and a check. */
  val shared: SharedInstall<List<String>> = SharedInstall(::installed, ::install)

  /** It is a part of j3: nothing is fetched. */
  open val shipped: Boolean get() = false

  /** The Node.js that runs the adapter: a good one of this computer, else j3's own; with neither, how that of this computer stands. */
  fun node(env: Map<String, String>): NodeHere = nodeHere(env, minNode).let { here -> if (here is NodeHere.Good) here else own.shared.ready() ?: here }

  /** Whether the adapter cannot be got or started before j3's own Node.js is there, and there is a build of that for this computer. */
  abstract fun needsOwn(env: Map<String, String>): Boolean

  /** The Node.js that the adapter on the disk is started with; null when it needs none, or is not there. */
  fun runsOn(env: Map<String, String>): NodeHere.Good? = shared.ready(env)?.let { command -> (node(env) as? NodeHere.Good)?.takeIf { it.node == command.first() } }

  /** Waits for j3's own Node.js, which this or another adapter began to fetch. On the thread of an install. */
  protected fun getOwn(report: InstallReport) {
    try {
      runBlocking { own.shared.command { report.say(it) } }
    }
    catch (_: InterruptedException) {
      throw InstallStopped()
    }
  }

  /** Whether j3 can get the adapter on this computer now; else what is missing is said by [node]. */
  abstract fun canInstall(env: Map<String, String>): Boolean

  /** Whether the adapter lies whole on the disk, in any kind. */
  abstract fun isWhole(): Boolean

  /** What the adapter is started with, as it is on the disk; null when it is not there, or there is nothing to run it with. */
  protected abstract fun installed(env: Map<String, String>): List<String>?

  protected abstract fun install(env: Map<String, String>, report: InstallReport): List<String>
}

/**
 * An adapter that j3 fetches, in each way in which it can: by [npm] where there is a Node.js for it, else as the
 * [archive] of its makers (null: there is none for this computer, or for this agent). Either is as good when it is there.
 */
internal class FetchedAdapter(
  agentId: String, val npm: NpmAdapter, val archive: AgentPackage?, private val problem: (NodeHere) -> AgentStartProblem,
  private val npmInstaller: () -> NpmInstaller = { NpmInstaller() }, private val archiveInstaller: () -> AgentInstaller = { AgentInstaller() }, own: OwnNode = OwnNode.NONE,
) : AdapterSource(agentId, npm.id, npm.version, npm.minNode, own) {
  /** The npm to install with: that of a good Node.js of this computer, else that of j3's own; null when there is neither. */
  private fun npmFor(env: Map<String, String>): List<String>? =
    (if (nodeHere(env, minNode) is NodeHere.Good) resolveCommand("npm", pathOf(env))?.let(::listOf) else null) ?: own.npm()

  override fun needsOwn(env: Map<String, String>): Boolean = own.build != null && npmFor(env) == null && installed(env) == null

  override fun canInstall(env: Map<String, String>): Boolean = archive != null || own.build != null || npmFor(env) != null

  override fun isWhole(): Boolean = npmInstaller().installed(npm) != null || archive?.let { archiveInstaller().installed(it) } != null

  override fun installed(env: Map<String, String>): List<String>? {
    npmInstaller().installed(npm)?.let { script -> (node(env) as? NodeHere.Good)?.let { return listOf(it.node, script.toString()) } }
    return archive?.let { archiveInstaller().installed(it) }?.let { listOf(it.toString()) }
  }

  override fun install(env: Map<String, String>, report: InstallReport): List<String> {
    if (needsOwn(env)) {
      try {
        getOwn(report)
      }
      catch (e: NodeProblem) {
        // One that came and does not run here is no build: then the archive is the way.
        if (own.build != null || archive == null) throw e
        LOG.info("j3: its own Node.js does not run here. The archive is used.")
      }
    }
    val npmProgram = npmFor(env)
    if (npmProgram != null) {
      report.say(versionWord("adapter.getting", npm.name))
      try {
        npmInstaller().install(npm, npmProgram, env)
        return installed(env) ?: throw AgentInstallException(versionWord("adapter.brokenAgain", npm.name))
      }
      catch (e: InstallStopped) {
        throw e
      }
      catch (e: AgentInstallException) {
        if (archive == null) throw e
        LOG.info("j3: ${e.message} The archive is used.")
      }
    }
    if (archive == null) throw problem(node(env))
    report.say(downloadText(archive))
    report.read(0, archive.megabytes * 1_000_000L)
    archiveInstaller().install(archive) { report.read(it, archive.megabytes * 1_000_000L) }
    return installed(env) ?: throw AgentInstallException(versionWord("adapter.brokenAgain", npm.name))
  }
}

/**
 * The adapter of the agent [name] that is a part of j3 (#111): one file that needs Node.js and nothing else, made by
 * `tools/adapters.sh`. j3's jar holds it, as it holds the grammars, and node cannot run a file in a jar: it is laid into
 * j3's folder, and before each start it must still have the checksum [sha256], else it is laid out anew. It ends with
 * `.mjs`, for a Node.js that takes a lone `.js` for a script of the old kind.
 */
internal class ShippedAdapter(
  agentId: String, private val name: String, id: String, version: String, minNode: Int, private val sha256: String,
  private val root: () -> Path = { J3Paths.agents() },
  own: OwnNode = OwnNode.NONE,
  private val code: () -> ByteArray = { checkNotNull(ShippedAdapter::class.java.getResourceAsStream("/j3/adapters/$id/$id.mjs")) { "no adapter $id" }.use { it.readBytes() } },
) : AdapterSource(agentId, id, version, minNode, own) {
  override val shipped: Boolean get() = true

  private fun script(): Path = root().resolve(id).resolve(version).resolve("$id.mjs")

  override fun needsOwn(env: Map<String, String>): Boolean = own.build != null && node(env) !is NodeHere.Good

  override fun canInstall(env: Map<String, String>): Boolean = own.build != null || node(env) is NodeHere.Good

  override fun isWhole(): Boolean = try {
    val script = script()
    Files.isRegularFile(script) && MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(script)).joinToString("") { "%02x".format(it) } == sha256
  }
  catch (_: IOException) {
    false
  }

  override fun installed(env: Map<String, String>): List<String>? {
    val node = node(env) as? NodeHere.Good ?: return null
    return try {
      listOf(node.node, laidOut().toString())
    }
    catch (e: IOException) {
      LOG.warn("j3: an adapter was not laid out (${e.javaClass.simpleName})")
      null
    }
  }

  /** Comes here only when [installed] gave nothing: it gets j3's own Node.js, or says why there is none. */
  override fun install(env: Map<String, String>, report: InstallReport): List<String> {
    if (needsOwn(env)) getOwn(report)
    return installed(env) ?: throw problem(env)
  }

  private fun problem(env: Map<String, String>): Exception = when (val node = node(env)) {
    NodeHere.Missing -> AgentStartProblem(versionWord("adapter.needsNode", name, "$minNode"))
    is NodeHere.TooOld -> AgentStartProblem(versionWord("adapter.nodeTooOld", name, "$minNode", "${node.major}"))
    is NodeHere.Good -> AgentInstallException("Could not lay out the $name adapter: its folder could not be written.")
  }

  @OptIn(ExperimentalPathApi::class)
  private fun laidOut(): Path = synchronized(INSTALL_LOCK) {
    val script = script()
    if (isWhole()) return script
    Files.createDirectories(script.parent)
    val staging = Files.createTempDirectory(script.parent.parent, STAGING)
    try {
      // In one step: a node of another thread can be reading the file.
      Files.move(Files.write(staging.resolve("$id.mjs"), code()), script, StandardCopyOption.ATOMIC_MOVE)
    }
    finally {
      staging.deleteRecursively()
    }
    return script
  }
}
