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
 * that the `.sha256` file gave (null when it gave none that is one). [ownTeam] null: the j3 that runs was built by hand.
 */
fun prove(file: Path, sha256: String, asset: Asset, sha256File: String?, os: Os, ownTeam: String?, runner: Runner): List<ProofResult> {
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
  val results = arrayListOf<ProofResult>(checksum)
  val target = file.toString()
  if (ownTeam == null) results += ProofResult.NoTeamOfOwn
  else {
    val verified = runner.run(listOf(CODESIGN, "--verify", "--strict", "--verbose=2", target), PROOF_MS)
    if (verified == null || verified.first != 0) return results + ProofResult.Failed(Proof.SIGNATURE, "The signature is not whole.")
    val shown = runner.run(listOf(CODESIGN, "-dv", "--verbose=2", target), PROOF_MS)
    if (shown == null || shown.first != 0) return results + ProofResult.Failed(Proof.SIGNATURE, "The signature could not be read.")
    val (team, authority) = signatureFields(shown.second)
    if (authority?.startsWith(DEVELOPER_ID) != true) return results + ProofResult.Failed(Proof.SIGNATURE, "It is not signed with a Developer ID.")
    if (team == null || team != ownTeam) return results + ProofResult.Failed(Proof.SIGNATURE, "Another developer signed it.")
    results += ProofResult.Passed(Proof.SIGNATURE)
  }
  val assessed = runner.run(listOf(SPCTL, "--assess", "--type", "open", "--context", "context:primary-signature", "--verbose=2", target), PROOF_MS)
  val notarized = assessed != null && assessed.first == 0 && assessed.second.lines().any { it.trim() == "source=Notarized Developer ID" }
  results += if (notarized) ProofResult.Passed(Proof.NOTARIZED) else ProofResult.Failed(Proof.NOTARIZED, "Apple did not notarize it.")
  return results
}

/** The running j3's team, from its own bundle; null for a dev build, no bundle or no team. Off the UI thread. */
fun ownTeam(runner: Runner, bundle: Path?): String? {
  if (bundle == null || !bundle.fileName.toString().endsWith(".app")) return null
  val shown = runner.run(listOf(CODESIGN, "-dv", "--verbose=2", bundle.toString()), PROOF_MS) ?: return null
  if (shown.first != 0) return null
  return signatureFields(shown.second).first
}

/** The bundle of the j3 that runs (`…/j3.app`), from its home `…/j3.app/Contents`; null when it is not in one. */
fun ownBundle(home: Path): Path? = home.takeIf { it.fileName?.toString() == "Contents" }?.parent?.takeIf { it.fileName.toString().endsWith(".app") }

/** Runs a program with no shell, its output and errors together, 64 KB of them at most. */
object ProcessRunner : Runner {
  override fun run(command: List<String>, timeoutMs: Long): Pair<Int, String>? {
    val process = runCatching { ProcessBuilder(command).redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.from(java.io.File("/dev/null"))).start() }.getOrNull() ?: return null
    val output = java.io.ByteArrayOutputStream()
    val reader = Thread {
      runCatching {
        process.inputStream.use { input ->
          val buffer = ByteArray(8192)
          while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (output.size() < 64 * 1024) output.write(buffer, 0, minOf(read, 64 * 1024 - output.size()))
          }
        }
      }
    }.apply { isDaemon = true; start() }
    try {
      if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
        process.destroyForcibly()
        return null
      }
      reader.join(2_000)
      return process.exitValue() to synchronized(output) { output.toString(Charsets.UTF_8) }
    }
    catch (e: InterruptedException) {
      process.destroyForcibly()
      throw e
    }
  }
}
