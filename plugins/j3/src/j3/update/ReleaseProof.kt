package j3.update

import java.nio.file.Path
import java.util.concurrent.TimeUnit

/*
 * The proofs of a download (issue #18, plan "Calls made" 7): the checksum, and on a Mac the developer's signature and
 * Apple's notarization, in this order. The programs are called by their whole path; their output is read by exact
 * fields and never logged.
 */

/** A proof, with the line the window shows for it. */
enum class Proof(val line: String) {
  CHECKSUM("Checksum is the one on GitHub"),
  SIGNATURE("Signed by the same developer as your j3"),
  NOTARIZED("Notarized by Apple"),
}

sealed interface ProofResult {
  data class Passed(val proof: Proof) : ProofResult
  data class Failed(val proof: Proof, val why: String) : ProofResult
  /** The j3 that runs was built by hand: there is no developer to compare. Not a tick. */
  data object NoTeamOfOwn : ProofResult
}

/** The developer of the j3 that runs: its team, none because it was built by hand, or not known because it could not be read. */
sealed interface OwnTeam {
  data class Team(val id: String) : OwnTeam
  data object ByHand : OwnTeam
  data object Unknown : OwnTeam
}

/** What a file is now, its identity on the disk and its SHA-256, or null when it cannot be read: the same before and after the programs. */
fun fileIdentity(file: Path): String? = runCatching {
  val key = java.nio.file.Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes::class.java, java.nio.file.LinkOption.NOFOLLOW_LINKS).fileKey()
  val digest = java.security.MessageDigest.getInstance("SHA-256")
  java.nio.file.Files.newInputStream(file, java.nio.file.LinkOption.NOFOLLOW_LINKS).use { input ->
    val buffer = ByteArray(1 shl 16)
    while (true) {
      val read = input.read(buffer)
      if (read < 0) break
      digest.update(buffer, 0, read)
    }
  }
  "$key:" + digest.digest().joinToString("") { "%02x".format(it) }
}.getOrNull()

/** A program's exit and its output (stdout + stderr), or null when it did not end in time or could not run. */
fun interface Runner {
  fun run(command: List<String>, timeoutMs: Long): Pair<Int, String>?
}

const val CODESIGN: String = "/usr/bin/codesign"
const val SPCTL: String = "/usr/sbin/spctl"

/** How long each program may take. */
const val PROOF_MS: Long = 60_000

/** The words of a release with no checksum at all (ruling 3: the `digest`, else the `.sha256` alone). */
const val NO_CHECKSUM: String = "GitHub gave no checksum for this file."

private val TEAM = Regex("[A-Z0-9]{10}")
private const val DEVELOPER_ID = "Developer ID Application: "

/**
 * The fields of `codesign -dv --verbose=2`: the team (null when it is not set, not one, or named twice with two values)
 * and the first `Authority=`. Pure.
 */
fun signatureFields(output: String): Pair<String?, String?> {
  val lines = output.lines().map { it.trimEnd('\r') }
  val teams = lines.filter { it.startsWith("TeamIdentifier=") }.map { it.removePrefix("TeamIdentifier=") }.distinct()
  val team = teams.singleOrNull()?.takeIf { TEAM.matches(it) }
  val authority = lines.firstOrNull { it.startsWith("Authority=") }?.removePrefix("Authority=")
  return team to authority
}

/**
 * Calls made 7, in order; stops at the first failure. [sha256] is the hash of the bytes written, [sha256File] the hex
 * that the `.sha256` file gave (null when it gave none that is one). [ownTeam] is the developer of the j3 that runs.
 * [fileNow] tells what the file is before and after the programs read it by its path: a file that changed meanwhile fails.
 */
fun prove(file: Path, sha256: String, asset: Asset, sha256File: String?, os: Os, ownTeam: OwnTeam, runner: Runner, fileNow: (Path) -> String? = ::fileIdentity): List<ProofResult> {
  val sum = sha256.lowercase()
  val checksum = when {
    asset.sha256 == null && sha256File == null -> ProofResult.Failed(Proof.CHECKSUM, NO_CHECKSUM)
    // A `.sha256` that is there and is not one is no proof, whatever the digest says.
    sha256File == null -> ProofResult.Failed(Proof.CHECKSUM, "The .sha256 file on GitHub is not one.")
    asset.sha256 != null && asset.sha256 != sum -> ProofResult.Failed(Proof.CHECKSUM, "The checksum differs from GitHub's.")
    sha256File != sum -> ProofResult.Failed(Proof.CHECKSUM, "The checksum differs from the .sha256 file.")
    else -> ProofResult.Passed(Proof.CHECKSUM)
  }
  if (checksum is ProofResult.Failed || os != Os.MAC) return listOf(checksum)
  // The file that the programs will read is the one whose bytes were hashed as they were written.
  val before = fileNow(file)?.takeIf { it.substringAfterLast(':') == sum } ?: return listOf(ProofResult.Failed(Proof.CHECKSUM, CHANGED))
  val results = arrayListOf<ProofResult>(checksum)
  val target = file.toString()
  when (ownTeam) {
    OwnTeam.ByHand -> results += ProofResult.NoTeamOfOwn
    OwnTeam.Unknown -> return results + ProofResult.Failed(Proof.SIGNATURE, OWN_TEAM_UNREAD)
    is OwnTeam.Team -> {
      val verified = runner.run(listOf(CODESIGN, "--verify", "--strict", "--verbose=2", target), PROOF_MS)
      if (verified == null || verified.first != 0) return results + ProofResult.Failed(Proof.SIGNATURE, "The signature is not whole.")
      val shown = runner.run(listOf(CODESIGN, "-dv", "--verbose=2", target), PROOF_MS)
      if (shown == null || shown.first != 0) return results + ProofResult.Failed(Proof.SIGNATURE, "The signature could not be read.")
      val (team, authority) = signatureFields(shown.second)
      if (authority?.startsWith(DEVELOPER_ID) != true) return results + ProofResult.Failed(Proof.SIGNATURE, "It is not signed with a Developer ID.")
      if (team == null || team != ownTeam.id) return results + ProofResult.Failed(Proof.SIGNATURE, "Another developer signed it.")
      results += ProofResult.Passed(Proof.SIGNATURE)
    }
  }
  val assessed = runner.run(listOf(SPCTL, "--assess", "--type", "open", "--context", "context:primary-signature", "--verbose=2", target), PROOF_MS)
  results += when {
    // No answer is not a no: it is said so, and it is no proof either.
    assessed == null -> ProofResult.Failed(Proof.NOTARIZED, MACOS_DID_NOT_ANSWER)
    assessed.first == 0 && assessed.second.lines().any { it.trim() == "source=Notarized Developer ID" } -> ProofResult.Passed(Proof.NOTARIZED)
    else -> ProofResult.Failed(Proof.NOTARIZED, "Apple did not notarize it.")
  }
  if (results.last() is ProofResult.Failed) return results
  // The programs read the file by its path: it must be the one that was hashed, as it was.
  if (fileNow(file) != before) return results + ProofResult.Failed(Proof.CHECKSUM, CHANGED)
  return results
}

private const val CHANGED = "The file changed while j3 checked it."

/** A team of its own that could not be read: not a no, and no proof. */
const val OWN_TEAM_UNREAD: String = "j3 could not read the developer of your j3."

/** No answer of `spctl`: not a no, and no proof. */
const val MACOS_DID_NOT_ANSWER: String = "macOS did not answer whether Apple notarized it."

/**
 * The running j3's developer, from its own bundle: [OwnTeam.ByHand] for no bundle (a dev build), one that is not
 * signed, or signed with no team; [OwnTeam.Unknown] when it cannot be read. Off the UI thread.
 */
fun ownTeam(runner: Runner, bundle: Path?): OwnTeam {
  if (bundle == null || !bundle.fileName.toString().endsWith(".app")) return OwnTeam.ByHand
  val shown = runner.run(listOf(CODESIGN, "-dv", "--verbose=2", bundle.toString()), PROOF_MS) ?: return OwnTeam.Unknown
  val lines = shown.second.lines().map { it.trim() }
  if (shown.first != 0) return if (lines.any { it.endsWith(": code object is not signed at all") }) OwnTeam.ByHand else OwnTeam.Unknown
  signatureFields(shown.second).first?.let { return OwnTeam.Team(it) }
  val teams = lines.filter { it.startsWith("TeamIdentifier=") }.distinct()
  return if (teams == listOf("TeamIdentifier=not set")) OwnTeam.ByHand else OwnTeam.Unknown
}

/** The bundle of the j3 that runs (`…/j3.app`), from its home `…/j3.app/Contents`; null when it is not in one. */
fun ownBundle(home: Path): Path? = home.takeIf { it.fileName?.toString() == "Contents" }?.parent?.takeIf { it.fileName.toString().endsWith(".app") }

/** Runs a program with no shell, its output and errors together, 64 KB of them at most. */
object ProcessRunner : Runner {
  override fun run(command: List<String>, timeoutMs: Long): Pair<Int, String>? {
    val process = runCatching { ProcessBuilder(command).redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.from(java.io.File("/dev/null"))).start() }.getOrNull() ?: return null
    val output = java.io.ByteArrayOutputStream()
    // A read that failed, or an output longer than is kept: no answer, as a part of it could say another thing.
    val failed = java.util.concurrent.atomic.AtomicBoolean()
    val reader = Thread {
      runCatching {
        process.inputStream.use { input ->
          val buffer = ByteArray(8192)
          while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            synchronized(output) {
              if (output.size() + read > 64 * 1024) failed.set(true) else output.write(buffer, 0, read)
            }
          }
        }
      }.onFailure { failed.set(true) }
    }.apply { isDaemon = true; start() }
    try {
      if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
        process.destroyForcibly()
        return null
      }
      reader.join(2_000)
      // An output that was not read to its end is no answer.
      if (reader.isAlive || failed.get()) return null
      return process.exitValue() to synchronized(output) { output.toString(Charsets.UTF_8) }
    }
    catch (e: InterruptedException) {
      process.destroyForcibly()
      throw e
    }
  }
}
