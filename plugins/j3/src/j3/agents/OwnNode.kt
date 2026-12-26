package j3.agents

import com.intellij.openapi.diagnostic.logger
import j3.J3Paths
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/*
 * j3's own Node.js (#112, spec 2026-12-25-j3-easy-start-design, E1 to E3): the official build, for a computer that has none
 * that is new enough. It runs the adapters and their npm, by its whole path, and stands on nobody's PATH.
 */

private val LOG = logger<OwnNode>()

/** The release that j3 pins, of the line that is supported until 2028-04-30. A security release of Node.js means a new pin. */
const val NODE_VERSION: String = "24.24.0"

private class NodeBuild(val name: String, val sha256: String, val megabytes: Int)

/** Each sum is that of `SHASUMS256.txt` of the release, read on 2026-12-25. At a release of j3 they are compared with the signed one. */
private val NODE_BUILDS: Map<String, NodeBuild> = listOf(
  NodeBuild("darwin-arm64.tar.gz", "a729e07b7a04780eaf657544ab0a6d6c25a64a06f835cbc4caf50d9fe4126e14", 53),
  NodeBuild("darwin-x64.tar.gz", "584e8ea7a28ae61bd74d550c23883026b6febf7c0def35588a0ff62128875272", 55),
  NodeBuild("linux-arm64.tar.gz", "b6f6681e3560e4d61ffbcd6686e25640624276f4b6b28015647bbeee0fb9a5a8", 58),
  NodeBuild("linux-x64.tar.gz", "dde10a3a9dc4b3a942ecd0aef322dd9ed3ad869eebe7988cfba8101efd6ea937", 59),
  NodeBuild("win-arm64.zip", "e182bd1026a6811c5ef22d8380dcc0bbb78006f752ee911f830f9b418e0da22f", 34),
  NodeBuild("win-x64.zip", "97cde0e6f2bfc44422cdb37ea507ca06f257b8bd70852ee532d44684e46561fc", 38),
).associateBy { it.name.substringBefore('.') }

/** The oldest systems that the builds run on, as BUILDING.md of the release names them. */
private const val OLDEST_GLIBC = "2.28"
private const val OLDEST_MAC = "13.5"

/**
 * The build for the system [os] with the version [osVersion] and the processor [arch], as the runtime names them; null
 * when none runs there. [glibc]: the version of a Linux's C library; null: not known, and then the build is tried.
 */
internal fun nodePackageFor(os: String, arch: String, osVersion: String? = null, musl: Boolean = false, glibc: String? = null): AgentPackage? {
  fun older(version: String?, oldest: String) = version != null && (compareVersions(version, oldest) ?: 0) < 0
  val system = when {
    os.startsWith("Mac", ignoreCase = true) -> if (older(osVersion, OLDEST_MAC)) return null else "darwin"
    os.startsWith("Windows", ignoreCase = true) -> "win"
    os.startsWith("Linux", ignoreCase = true) -> if (musl || older(glibc, OLDEST_GLIBC)) return null else "linux"
    else -> return null
  }
  val processor = when (arch.lowercase()) {
    "aarch64", "arm64" -> "arm64"
    "amd64", "x86_64", "x64" -> "x64"
    else -> return null
  }
  val build = NODE_BUILDS["$system-$processor"] ?: return null
  val top = "node-v$NODE_VERSION-$system-$processor"
  val windows = system == "win"
  return AgentPackage(
    id = "node", name = "Node.js build", version = NODE_VERSION, archiveUrl = "https://nodejs.org/dist/v$NODE_VERSION/node-v$NODE_VERSION-${build.name}", sha256 = build.sha256,
    command = if (windows) "node.exe" else "bin/node", megabytes = build.megabytes, top = top,
    only = if (windows) setOf("node.exe", "node_modules/npm/", "LICENSE") else setOf("bin/node", "lib/node_modules/npm/", "LICENSE"),
    links = if (windows) emptySet() else setOf("$top/bin/npm", "$top/bin/npx", "$top/bin/corepack"),
  )
}

/** The build for this computer; null when none runs on it. Not on the UI thread: a Linux is asked for its C library. */
internal fun nodePackageHere(): AgentPackage? {
  val os = System.getProperty("os.name").orEmpty()
  val linux = os.startsWith("Linux", ignoreCase = true)
  val musl = linux && isMusl()
  return nodePackageFor(os, System.getProperty("os.arch").orEmpty(), System.getProperty("os.version"), musl, if (linux && !musl) glibcHere() else null)
}

/** The version of glibc, as `getconf` says it (`glibc 2.31`); null when it says none. */
private fun glibcHere(): String? = try {
  val process = ProcessBuilder("getconf", "GNU_LIBC_VERSION").redirectError(ProcessBuilder.Redirect.DISCARD).start()
  if (!process.waitFor(5, TimeUnit.SECONDS)) null.also { process.destroyForcibly() }
  else process.inputStream.use { it.readNBytes(200) }.decodeToString().trim().substringAfter("glibc ", "").ifEmpty { null }
}
catch (_: IOException) {
  null
}

/** What went wrong with j3's own Node.js: its download, or the check of what came. */
internal enum class NodeTrouble { DOWNLOAD, CHECK }

/** j3's own Node.js did not come. */
internal class NodeProblem(val trouble: NodeTrouble, message: String) : AgentInstallException(message)

/** The names of npm's files and the sum of the program, in the folder of j3's Node.js. */
private const val PARTS = ".j3-parts"

/** The first run of a program that just came can take long: the antivirus of Windows reads all of it before it starts. */
private const val FIRST_RUN_LIMIT_MS = 60_000L

/** The one Node.js of j3's own in the app, in `<root>/node/<version>`. [pkg] is asked once, off the UI thread. */
internal class OwnNode(
  private val pkg: () -> AgentPackage?, private val root: () -> Path = { J3Paths.home() },
  private val installer: (root: Path, finish: (Path) -> Unit, whole: (Path) -> Boolean) -> AgentInstaller = { at, finish, whole -> AgentInstaller(at, finish = finish, whole = whole) },
) {
  /** The one install of it, for both adapters. */
  val shared: SharedInstall<NodeHere.Good> = SharedInstall({ installed() }, { _, report -> install(report) })

  private val made: AgentPackage? by lazy(pkg)

  /** A build that came and did not run here is none, until j3 starts again. */
  @Volatile private var runsNot = false

  /** The build that j3 would fetch; null when none runs on this computer. */
  val build: AgentPackage? get() = made.takeIf { !runsNot }

  /** The program that was looked at whole last, as its file was, and what came of it. */
  private var looked: Pair<FileMark, Boolean>? = null

  private fun installerNow() = installer(root(), ::finish, ::whole)

  /** The program that lies on the disk whole. Its sum and npm's files are compared once in a run, and again when the program is another file. */
  private fun installed(): NodeHere.Good? {
    val build = build ?: return null
    return installerNow().installed(build)?.let { NodeHere.Good(it.toString(), build.version, own = true) }
  }

  private fun npmFolder(folder: Path): Path = folder.resolve(if (made?.command == "node.exe") "node_modules/npm" else "lib/node_modules/npm")
  private fun npmScript(folder: Path): Path = npmFolder(folder).resolve("bin/npm-cli.js")

  /** What npm is started with: the program and npm's script, by their whole paths; null when they are not there. */
  fun npm(): List<String>? = installed()?.let { good ->
    val build = build ?: return null
    listOf(good.node, npmScript(root().resolve(build.id).resolve(build.version)).toString())
  }

  @Synchronized
  private fun whole(folder: Path): Boolean = try {
    val program = folder.resolve(checkNotNull(made).command)
    val about = Files.readAttributes(program, java.nio.file.attribute.BasicFileAttributes::class.java)
    val mark = FileMark(program.toString(), about.size(), about.lastModifiedTime().toMillis())
    if (!Files.isRegularFile(npmScript(folder))) false
    else looked?.takeIf { it.first == mark }?.second ?: run {
      val parts = Files.readAllLines(folder.resolve(PARTS))
      val same = parts.first() == sumOf(program) && parts.drop(1).all { Files.isRegularFile(folder.resolve(it)) }
      if (!same) LOG.info("j3: its own Node.js has parts that are gone or changed")
      looked = mark to same
      same
    }
  }
  catch (_: IOException) {
    false
  }

  /** Before the new folder is in its place: the program runs here, and what must be there is written down. */
  @Synchronized
  private fun finish(folder: Path) {
    val build = checkNotNull(made)
    val program = folder.resolve(build.command)
    if (!Files.isRegularFile(npmScript(folder))) throw NodeProblem(NodeTrouble.CHECK, versionWord("node.noNpm"))
    if (runBlocking { AgentProbe().versionOf(program.toString(), withWholePath(System.getenv()), FIRST_RUN_LIMIT_MS) } != build.version) {
      runsNot = true
      throw NodeProblem(NodeTrouble.DOWNLOAD, versionWord("node.runsNot"))
    }
    val names = Files.walk(npmFolder(folder)).use { all -> all.filter { Files.isRegularFile(it) }.map { folder.relativize(it).joinToString("/") }.sorted().toList() }
    Files.write(folder.resolve(PARTS), listOf(sumOf(program)) + names)
    looked = null
  }

  private fun install(report: InstallReport): NodeHere.Good {
    val build = build ?: throw NodeProblem(NodeTrouble.DOWNLOAD, versionWord("node.runsNot"))
    val all = build.megabytes * 1_000_000L
    report.say(versionWord("node.getting", build.version, "${build.megabytes}"))
    report.read(0, all)
    try {
      synchronized(this) { looked = null }
      installerNow().install(build) { report.read(it, all) }
      return installed() ?: throw NodeProblem(NodeTrouble.CHECK, versionWord("adapter.brokenAgain", build.name))
    }
    catch (e: InstallStopped) {
      throw e
    }
    catch (e: NodeProblem) {
      throw e
    }
    catch (e: AgentInstallException) {
      throw NodeProblem(if (e is BadSum) NodeTrouble.CHECK else NodeTrouble.DOWNLOAD, e.message.orEmpty())
    }
    catch (e: IOException) {
      LOG.warn("j3: its own Node.js was not installed (${e.javaClass.simpleName})")
      throw NodeProblem(NodeTrouble.DOWNLOAD, versionWord("node.folder"))
    }
  }

  private fun sumOf(file: Path): String {
    val digest = MessageDigest.getInstance("SHA-256")
    Files.newInputStream(file).use { input ->
      val buffer = ByteArray(1 shl 16)
      while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        digest.update(buffer, 0, read)
      }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }

  companion object {
    /** For a computer, or a test, with no build of its own. */
    val NONE: OwnNode = OwnNode({ null })

    /** The app's. */
    val app: OwnNode = OwnNode(::nodePackageHere)
  }
}
