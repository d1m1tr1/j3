package j3.agents

import com.intellij.openapi.diagnostic.logger
import j3.J3Paths
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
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
 * The adapter of Claude Code as npm packages (#111, spec 2026-12-25). j3 ships a `package.json` and a
 * `package-lock.json` for it, made by `tools/adapters.sh`: names, addresses and checksums only. npm fetches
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

  /** The folders of the packages that an install must have. An optional one is for one system only, and never installed ([NPM_ARGUMENTS]). A lock file that names none asks for none. */
  internal val packages: List<String> by lazy {
    val named = try { (Json.parseToJsonElement(lock.decodeToString()) as? JsonObject)?.get("packages") as? JsonObject } catch (_: SerializationException) { null }
    named.orEmpty().filter { (folder, about) -> folder.isNotEmpty() && ((about as? JsonObject)?.get("optional") as? JsonPrimitive)?.booleanOrNull != true }.keys.toList()
  }

  /** What an install is marked with: it was made of this lock file. */
  internal val mark: String by lazy { "npm " + MessageDigest.getInstance("SHA-256").digest(lock).joinToString("") { "%02x".format(it) } }
}

val CLAUDE_NPM: NpmAdapter = NpmAdapter("claude-acp", "Claude Code adapter", CLAUDE_ADAPTER_VERSION, "node_modules/@agentclientprotocol/claude-agent-acp/dist/index.js", minNode = 22)

/** What there is of Node.js for an adapter. */
internal sealed interface NodeHere {
  /** [own]: it is j3's own ([OwnNode]), and not one of this computer. */
  data class Good(val node: String, val version: String = "", val own: Boolean = false) : NodeHere
  data object Missing : NodeHere

  /** Older than the adapter asks for. */
  data class TooOld(val major: Int) : NodeHere
}

/** By the file of a `node`: its version. Asked once while the file is the same. */
private val nodeVersions = ConcurrentHashMap<Triple<String, Long, Long>, String>()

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
  val version = nodeVersions[key] ?: runBlocking { AgentProbe().versionOf(node, withWholePath(env)) }?.also { nodeVersions[key] = it } ?: return NodeHere.Missing
  val major = version.substringBefore('.').toIntOrNull() ?: return NodeHere.Missing
  return if (major >= minimum) NodeHere.Good(node, version) else NodeHere.TooOld(major)
}

/** How npm ended: its [exit] (null: it took too long), and the word it gives for what went wrong. */
internal class NpmEnd(val exit: Int?, val code: String?)

/** How long npm may take. A large adapter never comes this way. */
private const val NPM_LIMIT_MINUTES = 5L

/**
 * The arguments of npm. `ci`: exactly the lock file, or nothing. No optional package: they are copies of the agents. No
 * script of a package runs. No audit: npm would send the list of packages. The layout is said, because [NpmAdapter.script] counts on it,
 * and the peers, because most packages are such and a setting of the user can leave them out.
 */
internal val NPM_ARGUMENTS: List<String> =
  listOf("ci", "--omit=optional", "--ignore-scripts", "--no-audit", "--no-fund", "--no-update-notifier", "--install-strategy=hoisted", "--global=false", "--legacy-peer-deps=false", "--dry-run=false", "--loglevel=error")

/** Installs [NpmAdapter]s into `<root>/<id>/<version>/`, beside the archives of [AgentInstaller] and by its rules. [run] runs npm in a folder. */
internal class NpmInstaller(
  private val root: Path = J3Paths.agents(),
  private val run: (command: List<String>, folder: Path, env: Map<String, String>) -> NpmEnd = ::runNpm,
  private val running: () -> List<String>? = ::runningCommands,
  /** The environment of npm with the proxy and the certificates of j3. */
  private val network: (env: Map<String, String>, folder: Path) -> Map<String, String> = { env, folder -> npmEnvironment(env, folder) },
) {
  /** The script of an installed [adapter]; null when it is not there whole, or was made of another lock file. */
  fun installed(adapter: NpmAdapter): Path? {
    val folder = folderOf(adapter)
    return folder.resolve(adapter.script).takeIf { whole(folder, adapter) && madeOf(folder) == adapter.mark }
  }

  private fun folderOf(adapter: NpmAdapter): Path = root.resolve(adapter.id).resolve(adapter.version)

  /** npm writes its record of the packages at the end of an install. Only names are looked at, no contents. */
  private fun whole(folder: Path, adapter: NpmAdapter) =
    Files.isRegularFile(folder.resolve(adapter.script)) && Files.isRegularFile(folder.resolve("node_modules/.package-lock.json")) && adapter.packages.all { Files.isDirectory(folder.resolve(it)) }

  /** Runs [npm], the program or a node with npm's script, in the environment [env]. The user's settings of npm count: its registry and its proxy. */
  @OptIn(ExperimentalPathApi::class)
  fun install(adapter: NpmAdapter, npm: List<String>, env: Map<String, String>): Path = synchronized(INSTALL_LOCK) {
    installed(adapter)?.let { return it }
    refuseInUse(folderOf(adapter), adapter.name, running)
    val agentDir = root.resolve(adapter.id)
    val existedBefore = Files.exists(agentDir)
    try {
      Files.createDirectories(agentDir)
      val staging = Files.createTempDirectory(agentDir, STAGING)
      try {
        val made = Files.createDirectory(staging.resolve("made"))
        Files.write(made.resolve("package.json"), adapter.manifest)
        Files.write(made.resolve("package-lock.json"), adapter.lock)
        val end = run(npm + NPM_ARGUMENTS, made, network(withWholePath(env), staging))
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
