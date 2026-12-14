package j3.update

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

class ReleaseProofTest {
  /** A file of the test, as the download leaves it: the proofs read it before and after the programs. */
  private val file: Path = java.nio.file.Files.createTempFile("j3-proof", ".dmg.part").also { java.nio.file.Files.writeString(it, "image") }

  @org.junit.jupiter.api.AfterEach
  fun gone() {
    java.nio.file.Files.deleteIfExists(file)
  }
  private val asset = Asset("j3-aarch64.dmg", 1, "https://github.com/d1m1tr1/j3/releases/download/v0.1.4/j3-aarch64.dmg", HEX)

  /** `codesign -dv --verbose=2` of a signed image, as the release workflow makes it (written by hand). */
  private fun shown(team: String = "ABCDE12345", authority: String = "Developer ID Application: Someone (ABCDE12345)") = """
    Executable=/x/j3-0.1.4-aarch64.dmg.part
    Identifier=j3-aarch64
    Format=disk image
    CodeDirectory v=20100 size=179 flags=0x0(none) hashes=1+6 location=embedded
    Signature size=9045
    Authority=$authority
    Authority=Developer ID Certification Authority
    Authority=Apple Root CA
    Timestamp=14 Dec 2026 at 10:00:00
    TeamIdentifier=$team
  """.trimIndent()

  private val notarized = "/tmp/j3-proof/j3-0.1.4-aarch64.dmg.part: accepted\nsource=Notarized Developer ID\norigin=Developer ID Application: Someone (ABCDE12345)"

  /** A runner of the test: the answers by program and first argument; each command is kept. */
  private class Fake(val verify: Pair<Int, String>? = 0 to "valid on disk", val show: Pair<Int, String>?, val assess: Pair<Int, String>?) : Runner {
    val ran = ArrayList<List<String>>()
    override fun run(command: List<String>, timeoutMs: Long): Pair<Int, String>? {
      ran += command
      return when {
        command[0] == CODESIGN && command[1] == "--verify" -> verify
        command[0] == CODESIGN && command[1] == "-dv" -> show
        command[0] == SPCTL -> assess
        else -> error("not a program of the proofs: $command")
      }
    }
  }

  private fun fake(show: String = shown(), assess: Pair<Int, String>? = 0 to notarized, verify: Pair<Int, String>? = 0 to "valid") = Fake(verify, 0 to show, assess)

  /** What the file is, as the proofs see it: the hash that was written, the same before and after. */
  private val same: (Path) -> String? = { "key:$HEX" }

  private fun passed(vararg proofs: Proof) = proofs.map { ProofResult.Passed(it) }

  @Test
  fun `all three pass on a Mac, with the programs called by their whole path`() {
    val runner = fake()
    assertEquals(passed(Proof.CHECKSUM, Proof.SIGNATURE, Proof.NOTARIZED), prove(file, HEX, asset, HEX, Os.MAC, OwnTeam.Team("ABCDE12345"), runner, fileNow = same))
    assertEquals(listOf(CODESIGN, CODESIGN, SPCTL), runner.ran.map { it[0] })
    assertEquals("/usr/bin/codesign", CODESIGN)
    assertEquals("/usr/sbin/spctl", SPCTL)
    assertEquals(listOf(SPCTL, "--assess", "--type", "open", "--context", "context:primary-signature", "--verbose=2", file.toString()), runner.ran.last())
  }

  @Test
  fun `a hash that differs from the digest or from the sha256 file fails the checksum and runs nothing`() {
    val other = "0".repeat(64)
    for ((digest, line) in listOf(HEX to HEX, other to HEX, HEX to other)) {
      val runner = fake()
      val got = prove(file, if (digest == HEX && line == HEX) other else HEX, asset.copy(sha256 = digest), line, Os.MAC, OwnTeam.Team("ABCDE12345"), runner, fileNow = same)
      assertTrue(got.single() is ProofResult.Failed && (got.single() as ProofResult.Failed).proof == Proof.CHECKSUM, got.toString())
      assertTrue(runner.ran.isEmpty())
    }
  }

  @Test
  fun `no digest takes the sum of the sha256 file alone, and neither is a failure`() {
    assertEquals(passed(Proof.CHECKSUM), prove(file, HEX, asset.copy(sha256 = null), HEX, Os.WINDOWS, OwnTeam.ByHand, fake()))
    assertEquals(listOf(ProofResult.Failed(Proof.CHECKSUM, NO_CHECKSUM)), prove(file, HEX, asset.copy(sha256 = null), null, Os.WINDOWS, OwnTeam.ByHand, fake()))
    assertTrue(prove(file, HEX, asset, null, Os.WINDOWS, OwnTeam.ByHand, fake()).single() is ProofResult.Failed)
  }

  @Test
  fun `a signature that is not whole, of another team, not a Developer ID or with no team fails`() {
    for (runner in listOf(fake(verify = 1 to "invalid"), fake(verify = null), fake(show = shown(team = "ZZZZZ99999")), fake(show = shown(authority = "Apple Development: Someone (ABCDE12345)")),
                          fake(show = shown(team = "not set")), fake(show = shown() + "\nTeamIdentifier=ZZZZZ99999"))) {
      val got = prove(file, HEX, asset, HEX, Os.MAC, OwnTeam.Team("ABCDE12345"), runner, fileNow = same)
      assertEquals(ProofResult.Passed(Proof.CHECKSUM), got.first())
      assertEquals(Proof.SIGNATURE, (got.last() as ProofResult.Failed).proof)
      assertTrue(runner.ran.none { it[0] == SPCTL })
    }
  }

  @Test
  fun `a refused notarization, one with no such source, or a timeout fails`() {
    for (assess in listOf(3 to "rejected\nsource=Unnotarized Developer ID", 0 to "accepted\nsource=Developer ID", null, 0 to "accepted\nthe source=Notarized Developer ID is not this")) {
      val got = prove(file, HEX, asset, HEX, Os.MAC, OwnTeam.Team("ABCDE12345"), fake(assess = assess), fileNow = same)
      assertEquals(Proof.NOTARIZED, (got.last() as ProofResult.Failed).proof, assess.toString())
    }
  }

  @Test
  fun `a j3 built by hand has no developer to compare, runs no codesign, and still asks Apple`() {
    val runner = fake()
    assertEquals(listOf(ProofResult.Passed(Proof.CHECKSUM), ProofResult.NoTeamOfOwn, ProofResult.Passed(Proof.NOTARIZED)), prove(file, HEX, asset, HEX, Os.MAC, OwnTeam.ByHand, runner, fileNow = same))
    assertTrue(runner.ran.none { it[0] == CODESIGN })
  }

  @Test
  fun `Windows and Linux have the checksum only, with no program run`() {
    for (os in listOf(Os.WINDOWS, Os.LINUX)) {
      val runner = fake()
      assertEquals(passed(Proof.CHECKSUM), prove(file, HEX, asset, HEX, os, OwnTeam.Team("ABCDE12345"), runner))
      assertTrue(runner.ran.isEmpty())
    }
  }

  @Test
  fun `the fields of codesign are read exactly`() {
    assertEquals("ABCDE12345" to "Developer ID Application: Someone (ABCDE12345)", signatureFields(shown()))
    assertNull(signatureFields(shown() + "\nTeamIdentifier=ZZZZZ99999").first)
    assertEquals("ABCDE12345", signatureFields(shown() + "\nTeamIdentifier=ABCDE12345").first)
    assertNull(signatureFields("note: TeamIdentifier=ABCDE12345").first)
  }

  @Test
  fun `the team of the j3 that runs comes from its bundle, and a build by hand has none`() {
    val runner = fake()
    assertEquals(OwnTeam.Team("ABCDE12345"), ownTeam(runner, Path.of("/tmp/j3-proof/j3.app")))
    assertEquals(listOf(CODESIGN, "-dv", "--verbose=2", "/tmp/j3-proof/j3.app"), runner.ran.single())
    assertEquals(OwnTeam.ByHand, ownTeam(fake(), null))
    assertEquals(OwnTeam.ByHand, ownTeam(fake(), Path.of("/Users/x/platform")))
    assertEquals(OwnTeam.ByHand, ownTeam(fake(show = shown(team = "not set")), Path.of("/tmp/j3-proof/j3.app")))
    assertEquals(Path.of("/tmp/j3-proof/j3.app"), ownBundle(Path.of("/tmp/j3-proof/j3.app/Contents")))
    assertNull(ownBundle(Path.of("/Users/x/platform")))
  }

  @Test
  fun `Codex on 647188cc92f4 - a team of its own that cannot be read is no build by hand, and fails the signature`() {
    for (runner in listOf(Fake(show = null, assess = null), Fake(show = 1 to "error: something else", assess = null), Fake(show = 0 to "Executable=/x\nAuthority=Developer ID Application: A (B)", assess = null))) {
      assertEquals(OwnTeam.Unknown, ownTeam(runner, Path.of("/tmp/j3-proof/j3.app")))
    }
    assertEquals(OwnTeam.ByHand, ownTeam(Fake(show = 1 to "/tmp/j3-proof/j3.app: code object is not signed at all", assess = null), Path.of("/tmp/j3-proof/j3.app")))
    val got = prove(file, HEX, asset, HEX, Os.MAC, OwnTeam.Unknown, fake(), fileNow = same)
    assertEquals(ProofResult.Failed(Proof.SIGNATURE, "j3 could not read the developer of your j3."), got.last())
  }

  @Test
  fun `Codex on 647188cc92f4 - a notarization that macOS did not answer is said so, and fails`() {
    val got = prove(file, HEX, asset, HEX, Os.MAC, OwnTeam.Team("ABCDE12345"), fake(assess = null), fileNow = same)
    assertEquals(ProofResult.Failed(Proof.NOTARIZED, "macOS did not answer whether Apple notarized it."), got.last())
  }

  @Test
  fun `Codex on 647188cc92f4 - a file that changed while the programs read it fails`() {
    var reads = 0
    val got = prove(file, HEX, asset, HEX, Os.MAC, OwnTeam.Team("ABCDE12345"), fake(), fileNow = { "read ${reads++}" })
    assertEquals(ProofResult.Failed(Proof.CHECKSUM, "The file changed while j3 checked it."), got.last())
    assertEquals(ProofResult.Failed(Proof.CHECKSUM, "The file changed while j3 checked it."), prove(file, HEX, asset, HEX, Os.MAC, OwnTeam.Team("ABCDE12345"), fake(), fileNow = { null }).last())
  }

  @Test
  fun `Codex on 647188cc92f4 - a program whose output was not read to its end gives nothing`() {
    assertNull(ProcessRunner.run(listOf("/bin/sh", "-c", "sleep 5"), 300))
    assertEquals(0 to "hello\n", ProcessRunner.run(listOf("/bin/echo", "hello"), 5_000))
  }

  @Test
  fun `Codex on f6f36ad5d52d - the file read before the programs must have the hash that was written`() {
    val got = prove(file, HEX, asset, HEX, Os.MAC, OwnTeam.Team("ABCDE12345"), fake(), fileNow = { "key:" + "0".repeat(64) })
    assertEquals(ProofResult.Failed(Proof.CHECKSUM, "The file changed while j3 checked it."), got.single())
    assertEquals(passed(Proof.CHECKSUM, Proof.SIGNATURE, Proof.NOTARIZED), prove(file, HEX, asset, HEX, Os.MAC, OwnTeam.Team("ABCDE12345"), fake(), fileNow = { "key:$HEX" }))
  }

  @Test
  fun `Codex on f6f36ad5d52d - a team named twice, once not set, is not a build by hand`() {
    assertEquals(OwnTeam.Unknown, ownTeam(fake(show = shown(team = "not set") + "\nTeamIdentifier=ZZZZZ99999"), Path.of("/tmp/j3-proof/j3.app")))
  }

  @Test
  fun `Codex on f6f36ad5d52d - an output longer than 64 KB gives nothing`() {
    assertNull(ProcessRunner.run(listOf("/bin/sh", "-c", "yes | head -c 70000"), 5_000))
  }
}
