// j3: signing of the macOS image through the platform's own signing path, on this Mac. See plugins/j3/PLATFORM_EDITS.md.
package org.jetbrains.intellij.build

import com.intellij.diagnostic.rethrowControlFlowException
import kotlinx.collections.immutable.PersistentMap
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.isDirectory
import kotlin.io.path.name

/** The signing identity's name (`Developer ID Application: … (TEAMID)`, or its hash). With [J3_SIGN_KEYCHAIN_ENV], it turns signing on. */
const val J3_SIGN_IDENTITY_ENV: String = "J3_MACOS_SIGN_IDENTITY"

/** The keychain that holds the identity: a temporary one made for the build, never the login keychain. */
const val J3_SIGN_KEYCHAIN_ENV: String = "J3_MACOS_KEYCHAIN"

/** For a local trial with a self-signed certificate only: no secure timestamp, which Apple gives Developer ID signatures alone. */
const val J3_SIGN_NO_TIMESTAMP_ENV: String = "J3_MACOS_SIGN_NO_TIMESTAMP"

/** j3's entitlements for executables and bundles, from the root of the repository. */
const val J3_ENTITLEMENTS: String = "build/mac/j3-entitlements.plist"

/** How j3 signs: the identity's name, the keychain's path, and whether a secure timestamp is asked. No password: the keychain is unlocked before the build. */
class J3MacSigning(val identity: String, val keychain: String, val timestamp: Boolean) {
  // Never the identity in a log, a span or a message.
  override fun toString(): String = "J3MacSigning(keychain=$keychain, timestamp=$timestamp)"
}

/** The signing [env] asks for: both variables set and not blank; null for none, and then the build is as it was. */
fun j3MacSigning(env: Map<String, String>): J3MacSigning? {
  val identity = env[J3_SIGN_IDENTITY_ENV]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
  val keychain = env[J3_SIGN_KEYCHAIN_ENV]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
  return J3MacSigning(identity, keychain, timestamp = env[J3_SIGN_NO_TIMESTAMP_ENV] != "1")
}

/** The tools of j3's build: the platform's own, with j3's signing tool when [env] asks for signing ([j3MacSigning]). Unchanged otherwise. */
fun j3ProprietaryBuildTools(env: Map<String, String>, communityRoot: Path, run: (List<String>) -> String = ::runTool): ProprietaryBuildTools {
  val signing = j3MacSigning(env) ?: return ProprietaryBuildTools.DUMMY
  return ProprietaryBuildTools.DUMMY.copy(signTool = J3MacSignTool(signing, communityRoot.resolve(J3_ENTITLEMENTS), run = run))
}

/** Whether the build signs the macOS image: then the platform's signing step runs, and its own notarization does not (the release workflow notarizes the .dmg). */
fun j3SignsMac(env: Map<String, String>): Boolean = j3MacSigning(env) != null

/** The pauses before each new try when Apple's timestamp service does not answer: a build that fails here costs more than an hour. */
private val TIMESTAMP_PAUSES_S = listOf(5L, 15L, 30L, 60L, 120L)

/**
 * Signs macOS files on this Mac with `codesign`, as the platform asks: each binary with the hardened runtime and a
 * secure timestamp, executables and bundles with j3's entitlements, the app inside its `.sit` archive inside out.
 * Windows and Linux files are left as they are. Every command goes through [run], which throws when one fails.
 */
class J3MacSignTool(
  private val signing: J3MacSigning,
  private val entitlements: Path,
  private val pause: (Long) -> Unit = Thread::sleep,
  private val run: (List<String>) -> String = ::runTool,
) : SignTool {
  /** What the platform puts in its options and spans: never the identity, which is j3's own and comes from the environment. */
  override val macOsCodesignIdentity: MacOsCodesignIdentity = MacOsCodesignIdentity("j3", "from the environment")

  /** Native files in jars are signed as the jars are packed, so their indexes are written for what they hold. */
  override val signNativeFileMode: SignNativeFileMode = SignNativeFileMode.ENABLED

  override fun signFiles(files: List<Path>, context: BuildContext?, options: PersistentMap<String, String>) = sign(files, context, options)

  /** [signFiles], with the options as a plain map. */
  fun sign(files: List<Path>, context: BuildContext?, options: Map<String, String>) {
    // Only what the platform asks to sign for macOS: its options name the identity. Windows and Linux files are not.
    if (options["mac_codesign_identity"] == null) return
    check(Files.isRegularFile(entitlements)) { "Missing $entitlements" }
    when (options["contentType"]) {
      "application/x-mac-app-zip" -> for (file in files) signAppArchive(file, context?.paths?.tempDir)
      else -> for (file in files) signBinary(file)
    }
  }

  override fun signFilesWithGpg(files: List<Path>, context: BuildContext) {}

  /** None: a native library is then signed here, as it is unpacked. */
  override fun getPresignedLibraryFile(path: String, libName: String, libVersion: String, context: BuildContext): Path? = null

  override fun commandLineClient(context: BuildContext, os: OsFamily, arch: JvmArchitecture): Path? = null

  /** The `codesign` command for [target], with j3's entitlements when [entitled]. */
  fun codesign(target: Path, entitled: Boolean): List<String> = buildList {
    add("/usr/bin/codesign"); add("--force")
    if (signing.timestamp) add("--timestamp")
    addAll(listOf("--options", "runtime", "--keychain", signing.keychain, "--sign", signing.identity))
    if (entitled) addAll(listOf("--entitlements", entitlements.toString()))
    add(target.toString())
  }

  private fun signBinary(file: Path) {
    runMasked(codesign(file, entitled = isMachOExecutable(file)))
  }

  /** The app in the `.sit` [archive]: unpacked, its nested bundles signed deepest first, then the app, and packed again in its place. */
  private fun signAppArchive(archive: Path, tempDir: Path?) {
    val dir = if (tempDir != null) Files.createDirectories(tempDir).let { Files.createTempDirectory(it, "j3-sign-") } else Files.createTempDirectory("j3-sign-")
    try {
      runMasked(listOf("/usr/bin/ditto", "-x", "-k", archive.toString(), dir.toString()))
      val app = Files.list(dir).use { files -> files.filter { it.name.endsWith(".app") && it.isDirectory() }.toList() }.singleOrNull()
        ?: error("The archive holds no single .app")
      for (bundle in nestedBundles(app)) runMasked(codesign(bundle, entitled = entitledBundle(bundle)))
      runMasked(codesign(app, entitled = true))
      Files.delete(archive)
      // No resource forks, extended attributes or quarantine as `._` files: signatures are in the binaries and `_CodeSignature`.
      runMasked(listOf("/usr/bin/ditto", "-c", "-k", "--norsrc", "--noextattr", "--noqtn", "--keepParent", app.toString(), archive.toString()))
    }
    finally {
      dir.toFile().deleteRecursively()
    }
  }

  private fun runMasked(command: List<String>) {
    val timestamps = command.first() == "/usr/bin/codesign" && signing.timestamp
    val pauses = TIMESTAMP_PAUSES_S.iterator()
    while (true) {
      try {
        run(command)
        return
      }
      catch (e: Exception) {
        rethrowControlFlowException(e)
        val message = e.message.orEmpty().replace(signing.identity, "<identity>")
        if (!timestamps || !pauses.hasNext() || !message.contains("The timestamp service is not available")) {
          throw IllegalStateException(message.take(2000))
        }
        val seconds = pauses.next()
        println("Timestamp service unavailable. Retrying in $seconds seconds.")
        pause(seconds * 1000)
      }
    }
  }
}

/** The bundles inside [app], deepest first: each directory that is an app, a framework, a plug-in or a helper, or holds its own `Contents/Info.plist` (the Java runtime). */
fun nestedBundles(app: Path): List<Path> {
  val out = ArrayList<Path>()
  Files.walk(app).use { all ->
    all.filter { it != app && it.isDirectory() && !Files.isSymbolicLink(it) }.forEach { dir ->
      val name = dir.name
      val bundle = name.endsWith(".app") || name.endsWith(".framework") || name.endsWith(".bundle") || name.endsWith(".xpc") || name.endsWith(".appex") ||
                   Files.isRegularFile(dir.resolve("Contents/Info.plist"))
      if (bundle) out.add(dir)
    }
  }
  return out.sortedByDescending { it.nameCount }
}

/** Whether a nested [bundle] runs on its own and so carries j3's entitlements: an app or a helper. */
fun entitledBundle(bundle: Path): Boolean = bundle.name.endsWith(".app") || bundle.name.endsWith(".xpc") || bundle.name.endsWith(".appex")

/** Whether [file] is a Mach-O executable (not a library): it carries j3's entitlements. A universal file is judged by its first slice. */
fun isMachOExecutable(file: Path): Boolean {
  val head = ByteArray(4096)
  val read = Files.newInputStream(file).use { it.readNBytes(head, 0, head.size) }
  if (read < 16) return false
  val big = ByteBuffer.wrap(head, 0, read).order(ByteOrder.BIG_ENDIAN)
  return when (big.getInt(0)) {
    // A universal file: the first slice's offset, big-endian, and its own header there.
    0xCAFEBABE.toInt() -> {
      val offset = big.getInt(16).toLong()
      val slice = ByteArray(16)
      val got = Files.newByteChannel(file).use { channel -> channel.position(offset); channel.read(ByteBuffer.wrap(slice)) }
      got == 16 && machOFileType(slice) == 2
    }
    else -> machOFileType(head) == 2
  }
}

/** The file type of the Mach-O header at the start of [bytes] (2: executable); -1 for no Mach-O header. */
private fun machOFileType(bytes: ByteArray): Int {
  val little = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
  return when (little.getInt(0)) {
    0xFEEDFACF.toInt(), 0xFEEDFACE.toInt() -> little.getInt(12)
    else -> -1
  }
}

/** Runs [command] and gives what it printed; throws when it fails or takes more than 30 minutes. What it prints is read beside the wait, so a tool that stalls is stopped in time. */
fun runTool(command: List<String>): String {
  val process = ProcessBuilder(command).redirectErrorStream(true).start()
  val output = StringBuilder()
  val reader = Thread { runCatching { process.inputStream.bufferedReader().use { output.append(it.readText()) } } }.also { it.isDaemon = true; it.start() }
  if (!process.waitFor(30, TimeUnit.MINUTES)) {
    process.destroyForcibly()
    error("${command.first()} took too long for ${command.last()}")
  }
  reader.join(10_000)
  val said = synchronized(output) { output.toString() }
  if (process.exitValue() != 0) {
    val identity = command.indexOf("--sign").takeIf { it >= 0 }?.let { command.getOrNull(it + 1) }
    val safe = if (identity.isNullOrEmpty()) said else said.replace(identity, "<identity>")
    error("${command.first()} failed (exit ${process.exitValue()}) for ${command.last()}: ${safe.take(2000)}")
  }
  return said
}
