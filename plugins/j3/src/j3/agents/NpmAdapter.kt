package j3.agents

import com.intellij.openapi.diagnostic.logger
import j3.J3Paths
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

/*
 * The adapters of Claude Code and Codex as npm packages (#111, spec 2026-12-25). j3 ships a `package.json` and a
 * `package-lock.json` for each, made by `tools/adapter-locks.sh`: names, addresses and checksums only. npm fetches
 * the packages to the user's computer and checks each by its checksum, and node runs the adapter.
 */

private val LOG = logger<NpmAdapter>()

/** The adapter [version] of an agent as npm installs it from the lock file of [id]. [script] is what node runs, in the folder of the install. */
class NpmAdapter(
  val id: String, val name: String, val version: String, val script: String,
  /** The oldest Node.js that the adapter and its packages ask for. */
  val minNode: Int,
  private val file: (String) -> ByteArray = { name -> checkNotNull(NpmAdapter::class.java.getResourceAsStream("/j3/adapters/$id/$name")) { "no $name for $id" }.use { it.readBytes() } },
) {
  internal val manifest: ByteArray get() = file("package.json")
  internal val lock: ByteArray get() = file("package-lock.json")

  /** What an install is marked with: it was made of this lock file. */
  internal val mark: String by lazy { "npm " + MessageDigest.getInstance("SHA-256").digest(lock).joinToString("") { "%02x".format(it) } }
}

val CLAUDE_NPM: NpmAdapter = NpmAdapter("claude-acp", "Claude Code adapter", CLAUDE_ADAPTER_VERSION, "node_modules/@agentclientprotocol/claude-agent-acp/dist/index.js", minNode = 22)
val CODEX_NPM: NpmAdapter = NpmAdapter("codex-acp", "Codex adapter", CODEX_ADAPTER_VERSION, "node_modules/@agentclientprotocol/codex-acp/dist/index.js", minNode = 20)

/** What there is of Node.js for an adapter. */
internal sealed interface NodeHere {
  data class Good(val node: String) : NodeHere
  data object Missing : NodeHere

  /** Older than the adapter asks for. */
  data class TooOld(val major: Int) : NodeHere
}

/** By the file of a `node`: its major version. Asked once while the file is the same. */
private val nodeVersions = ConcurrentHashMap<Triple<String, Long, Long>, Int>()

/** The `node` on the PATH of [env], for an adapter that needs [minimum]. One that says no version counts as none. Not on the UI thread. */
internal fun nodeHere(env: Map<String, String>, minimum: Int): NodeHere {
  val node = resolveCommand("node", pathOf(env)) ?: return NodeHere.Missing
  val key = try {
    val file = Path.of(node).toRealPath()
    Triple(file.toString(), Files.getLastModifiedTime(file).toMillis(), Files.size(file))
  }
  catch (_: IOException) {
    return NodeHere.Missing
  }
  val major = nodeVersions[key] ?: runBlocking { AgentProbe().versionOf(node, withWholePath(env)) }?.substringBefore('.')?.toIntOrNull()?.also { nodeVersions[key] = it } ?: return NodeHere.Missing
  return if (major >= minimum) NodeHere.Good(node) else NodeHere.TooOld(major)
}

/** How npm ended: its [exit] (null: it took too long), and the word it gives for what went wrong. */
internal class NpmEnd(val exit: Int?, val code: String?)

/** How long npm may take. A large adapter never comes this way. */
private const val NPM_LIMIT_MINUTES = 5L

/**
 * The arguments of npm. `ci`: exactly the lock file, or nothing. No optional package: they are copies of the agents. No
 * script of a package runs. No audit: npm would send the list of packages. The layout is said, because [NpmAdapter.script] counts on it.
 */
internal val NPM_ARGUMENTS: List<String> =
  listOf("ci", "--omit=optional", "--ignore-scripts", "--no-audit", "--no-fund", "--no-update-notifier", "--install-strategy=hoisted", "--global=false", "--dry-run=false", "--loglevel=error")

/** Installs [NpmAdapter]s into `<root>/<id>/<version>/`, beside the archives of [AgentInstaller] and by its rules. [run] runs npm in a folder. */
internal class NpmInstaller(
  private val root: Path = J3Paths.agents(),
  private val run: (command: List<String>, folder: Path, env: Map<String, String>) -> NpmEnd = ::runNpm,
) {
  /** The script of an installed [adapter]; null when it is not there whole, or was made of another lock file. */
  fun installed(adapter: NpmAdapter): Path? {
    val folder = folderOf(adapter)
    return folder.resolve(adapter.script).takeIf { whole(folder, adapter) && madeOf(folder) == adapter.mark }
  }

  private fun folderOf(adapter: NpmAdapter): Path = root.resolve(adapter.id).resolve(adapter.version)

  /** npm writes its record of the packages at the end of an install. */
  private fun whole(folder: Path, adapter: NpmAdapter) = Files.isRegularFile(folder.resolve(adapter.script)) && Files.isRegularFile(folder.resolve("node_modules/.package-lock.json"))

  /** Runs [npm] in the environment [env]. The user's settings of npm count: its registry and its proxy. */
  @OptIn(ExperimentalPathApi::class)
  fun install(adapter: NpmAdapter, npm: String, env: Map<String, String>): Path = synchronized(INSTALL_LOCK) {
    installed(adapter)?.let { return it }
    val agentDir = root.resolve(adapter.id)
    val existedBefore = Files.exists(agentDir)
    try {
      Files.createDirectories(agentDir)
      val staging = Files.createTempDirectory(agentDir, STAGING)
      try {
        val made = Files.createDirectory(staging.resolve("made"))
        Files.write(made.resolve("package.json"), adapter.manifest)
        Files.write(made.resolve("package-lock.json"), adapter.lock)
        val end = run(listOf(npm) + NPM_ARGUMENTS, made, withWholePath(env))
        if (end.exit != 0) throw AgentInstallException("Could not download the ${adapter.name}: ${wordsOf(end)}")
        if (!whole(made, adapter)) throw AgentInstallException("Could not download the ${adapter.name}: npm left it unfinished.")
        Files.writeString(made.resolve(MADE_OF), adapter.mark)
        replaceFolder(made, folderOf(adapter))
      }
      finally {
        staging.deleteRecursively()
      }
    }
    catch (e: IOException) {
      LOG.warn("j3: an adapter was not installed (${e.javaClass.simpleName})")
      throw AgentInstallException("Could not install the ${adapter.name}: its folder could not be written.")
    }
    finally {
      if (!existedBefore && installed(adapter) == null) agentDir.deleteRecursively()
    }
    return folderOf(adapter).resolve(adapter.script)
  }

  private fun wordsOf(end: NpmEnd) = when {
    end.exit == null -> "npm took longer than $NPM_LIMIT_MINUTES minutes."
    end.code != null -> "npm ended with ${end.code}."
    else -> "npm ended with exit code ${end.exit}."
  }
}

private val NPM_CODE = Regex("(?m)^npm (?:error|ERR!) code ([A-Z0-9_]{2,40})\\s*$")

/** Runs npm, and ends it with all that it started when this thread is interrupted. Of what it prints only its error's code is kept: an address in it can hold a password. */
private fun runNpm(command: List<String>, folder: Path, env: Map<String, String>): NpmEnd {
  val printed = folder.resolveSibling("printed").toFile()
  val process = ProcessBuilder(command).directory(folder.toFile()).redirectErrorStream(true).redirectOutput(printed).redirectInput(ProcessBuilder.Redirect.from(File(if (ON_WINDOWS) "NUL" else "/dev/null")))
    .apply { environment().run { clear(); putAll(env) } }.start()
  var ended = false
  try {
    ended = process.waitFor(NPM_LIMIT_MINUTES, TimeUnit.MINUTES)
  }
  catch (_: InterruptedException) {
    throw InstallStopped()
  }
  finally {
    if (!ended) {
      val all = process.descendants().toList() + process.toHandle()
      all.forEach { it.destroyForcibly() }
      // It writes into the folder that goes next.
      process.waitFor(2, TimeUnit.SECONDS)
    }
  }
  if (!ended) return NpmEnd(null, null)
  val text = printed.inputStream().use { it.readNBytes(64 * 1024) }.decodeToString()
  return NpmEnd(process.exitValue(), NPM_CODE.find(text)?.groupValues?.get(1))
}

/** Why there is no adapter for the agent [name], which has no archive: what is missing of Node.js. */
internal fun nodeProblem(name: String, minimum: Int, node: NodeHere): AgentStartProblem = AgentStartProblem(when (node) {
  NodeHere.Missing -> versionWord("adapter.needsNode", name, "$minimum")
  is NodeHere.TooOld -> versionWord("adapter.nodeTooOld", name, "$minimum", "${node.major}")
  is NodeHere.Good -> versionWord("adapter.needsNpm", name)
})

/**
 * The adapter of the agent [agentId] in each way in which j3 can get it: by [npm] where there is a Node.js for it, else as the
 * [archive] of its makers (null: there is none for this computer, or for this agent). Either is as good when it is there.
 */
internal class AdapterSource(
  val agentId: String, val npm: NpmAdapter, val archive: AgentPackage?, private val problem: (NodeHere) -> AgentStartProblem,
  private val npmInstaller: () -> NpmInstaller = { NpmInstaller() }, private val archiveInstaller: () -> AgentInstaller = { AgentInstaller() },
) {
  /** The one install of it in the app, for a thread, the background and a check. */
  val shared: SharedInstall<List<String>> = SharedInstall(::installed, ::install)

  fun node(env: Map<String, String>): NodeHere = nodeHere(env, npm.minNode)

  /** The npm to install with; null when j3 would not go that way. */
  private fun npmFor(env: Map<String, String>): String? = if (node(env) is NodeHere.Good) resolveCommand("npm", pathOf(env)) else null

  /** Whether j3 can get the adapter on this computer now; else what is missing is said by [node]. */
  fun canInstall(env: Map<String, String>): Boolean = archive != null || npmFor(env) != null

  /** Whether the adapter lies whole on the disk, in either kind. */
  fun isWhole(): Boolean = npmInstaller().installed(npm) != null || archive?.let { archiveInstaller().installed(it) } != null

  /** What the adapter is started with, as it is on the disk; null when it is not there, or there is nothing to run it with. */
  private fun installed(env: Map<String, String>): List<String>? {
    npmInstaller().installed(npm)?.let { script -> (node(env) as? NodeHere.Good)?.let { return listOf(it.node, script.toString()) } }
    return archive?.let { archiveInstaller().installed(it) }?.let { listOf(it.toString()) }
  }

  private fun install(env: Map<String, String>, report: InstallReport): List<String> {
    val npmProgram = npmFor(env)
    if (npmProgram != null) {
      report.say(versionWord("adapter.getting", npm.name))
      try {
        npmInstaller().install(npm, npmProgram, env)
        installed(env)?.let { return it }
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
    return listOf(archiveInstaller().install(archive) { report.read(it, archive.megabytes * 1_000_000L) }.toString())
  }
}
