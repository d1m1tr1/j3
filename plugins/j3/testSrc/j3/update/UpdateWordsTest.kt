package j3.update

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

class UpdateWordsTest {
  private val release = releaseOf(answerOf(tag = "v0.1.3", body = "New\\n- a thing"))!!
  private val asset = assetFor(release, Os.MAC, "aarch64")!!
  private val now = 1_000_000L
  private val file = Path.of("/tmp/j3-words/j3-0.1.3-aarch64.dmg")
  private val passed = listOf(ProofResult.Passed(Proof.CHECKSUM), ProofResult.Passed(Proof.SIGNATURE), ProofResult.Passed(Proof.NOTARIZED))

  private fun view(state: UpdateState, working: Int = 0, os: Os = Os.MAC) = updateView(state, "0.1.2", working, now, os)

  @Test
  fun `frame 1 - a newer version, its notes, where it was found and its file`() {
    val v = view(UpdateState.Answer(Look.Newer(release, asset, now)))
    assertEquals("j3 0.1.3 is available", v.title)
    assertEquals("New\n- a thing" to false, v.notes)
    assertEquals(
      listOf(Fact("You have", "0.1.2"), Fact("Found at", "github.com/d1m1tr1/j3/releases/latest", "https://github.com/d1m1tr1/j3/releases/latest"),
             Fact("File", "j3-aarch64.dmg · 588 MB", code = "j3-aarch64.dmg"), Fact("Checked", "just now")),
      v.facts,
    )
    assertEquals("Open on GitHub", v.left)
    assertEquals(listOf("Later", "Download"), v.buttons)
    assertEquals("Download", v.primary)
  }

  @Test
  fun `the size is the real one in MB, rounded down`() {
    assertEquals("588 MB", sizeWords(588_995_614))
    assertEquals("0 MB", sizeWords(999_999))
  }

  @Test
  fun `frame 2 - downloading, with the bar and how far`() {
    val v = view(UpdateState.Downloading(release, 247_400_000, 588_995_614))
    assertEquals("Downloading j3 0.1.3", v.title)
    assertEquals(listOf("247 of 588 MB · from github.com" to Tone.DIM), v.lines)
    assertEquals(listOf("Cancel", "Hide"), v.buttons)
    assertEquals("Hide", v.primary)
    assertTrue(v.bar!! in 0.41f..0.43f)
    assertEquals("j3 0.1.3" to "42%", v.meter)
  }

  @Test
  fun `frame 3 - ready to install, with the ticks, the working threads and what to do`() {
    val v = view(UpdateState.Ready(release, file, passed), working = 2)
    assertEquals("j3 0.1.3 is ready to install", v.title)
    assertEquals(
      listOf(
        "Checksum is the one on GitHub" to Tone.PASSED, "Signed by the same developer as your j3" to Tone.PASSED, "Notarized by Apple" to Tone.PASSED,
        "2 threads are working. Quitting j3 stops them." to Tone.AMBER,
        "Open the installer, quit j3, and drag the new j3 onto Applications. Your threads and settings stay." to Tone.DIM,
      ),
      v.lines,
    )
    assertEquals(listOf("Show in Finder", "Open installer"), v.buttons)
    assertEquals("Open installer", v.primary)
  }

  @Test
  fun `the working line for 0, 1 and 2 threads`() {
    assertNull(workingLine(0))
    assertEquals("1 thread is working. Quitting j3 stops it.", workingLine(1))
    assertEquals("2 threads are working. Quitting j3 stops them.", workingLine(2))
  }

  @Test
  fun `frame 4 - up to date, and no answer`() {
    val up = view(UpdateState.Answer(Look.UpToDate("0.1.3", now - 120_000)))
    assertEquals("j3 is up to date", up.title)
    assertEquals(listOf(Fact("You have", "0.1.3, the newest"), Fact("Asked", FOUND_AT, RELEASES_LATEST_PAGE), Fact("Checked", "2m ago")), up.facts)
    assertEquals(listOf("Close"), up.buttons)
    assertEquals("Close", up.primary)
    val none = view(UpdateState.Answer(Look.Failed("github.com")))
    assertEquals("j3 could not look for a new version", none.title)
    assertEquals(listOf("github.com did not answer. Nothing is wrong with your j3 0.1.2." to Tone.TEXT), none.lines)
    assertEquals("Open on GitHub", none.left)
    assertEquals(listOf("Close", "Try again"), none.buttons)
    assertEquals("Try again", none.primary)
  }

  @Test
  fun `frame 6 - the switch is off`() {
    val v = view(UpdateState.Off)
    assertEquals("Check for Updates", v.title)
    assertEquals(listOf("Looking for new versions of j3 is off." to Tone.TEXT), v.lines)
    assertEquals("Turn it on in Settings › Agents", v.settingsLink)
    assertEquals("Open on GitHub", v.left)
    assertEquals(listOf("Close"), v.buttons)
    assertEquals("Close", v.primary)
  }

  @Test
  fun `frame 7 - the failures`() {
    val failed = listOf(ProofResult.Passed(Proof.CHECKSUM), ProofResult.Failed(Proof.SIGNATURE, "Another developer signed it."))
    val proof = view(UpdateState.Failed(release, proofFailedWords(Proof.SIGNATURE), failed))
    assertEquals("j3 0.1.3 is not ready to install", proof.title)
    assertEquals(listOf("Checksum is the one on GitHub" to Tone.PASSED, "Signed by the same developer as your j3" to Tone.FAILED,
                        "j3 deleted the download: Signed by the same developer as your j3 failed." to Tone.TEXT), proof.lines)
    assertEquals(listOf("Close"), proof.buttons)
    assertEquals("Close", proof.primary)
    assertEquals("Open on GitHub", proof.left)

    val noFile = view(UpdateState.Answer(Look.Newer(release, null, now)))
    assertEquals("j3 0.1.3 is available", noFile.title)
    assertEquals(listOf("There is no j3 0.1.3 for this computer." to Tone.TEXT), noFile.lines)
    assertNull(noFile.notes)
    assertEquals(listOf("Close"), noFile.buttons)
    assertEquals("Close", noFile.primary)

    val room = view(UpdateState.Failed(release, noRoomWords("0.1.3", 588_995_614), asset = asset))
    assertEquals("j3 0.1.3 is available", room.title)
    assertEquals(listOf("There is not room for j3 0.1.3 in Downloads: it needs 588 MB." to Tone.TEXT), room.lines)
    assertEquals(listOf("Close"), room.buttons)
    assertEquals("Close", room.primary)

    val wait = view(UpdateState.Answer(Look.Wait(14)))
    assertEquals("j3 could not look for a new version", wait.title)
    assertEquals(listOf("GitHub asks j3 to wait. Try again in 14m." to Tone.TEXT), wait.lines)
    assertEquals(listOf("Close"), wait.buttons)
    assertEquals("Close", wait.primary)

    val stopped = view(UpdateState.Failed(release, DOWNLOAD_STOPPED, asset = asset))
    assertEquals("Downloading j3 0.1.3", stopped.title)
    assertEquals(listOf("The download stopped: github.com did not answer." to Tone.TEXT), stopped.lines)
    assertEquals(listOf("Close", "Try again"), stopped.buttons)
    assertEquals("Try again", stopped.primary)

    val notVersion = view(UpdateState.Answer(Look.NotAVersion))
    assertEquals(listOf("j3 could not read the newest version on GitHub." to Tone.TEXT), notVersion.lines)
    assertEquals("Open on GitHub", notVersion.left)
  }

  @Test
  fun `frame 8 - built by hand is downloaded, never ready, and Windows checks only the checksum`() {
    val hand = view(UpdateState.Ready(release, file, listOf(ProofResult.Passed(Proof.CHECKSUM), ProofResult.NoTeamOfOwn, ProofResult.Passed(Proof.NOTARIZED))))
    assertEquals("j3 0.1.3 is downloaded", hand.title)
    assertEquals("This j3 was built by hand: there is no developer to compare." to Tone.AMBER, hand.lines[1])
    assertFalse((listOf(hand.title) + hand.lines.map { it.first }).any { "ready" in it }, hand.toString())
    val windows = view(UpdateState.Ready(release, file, listOf(ProofResult.Passed(Proof.CHECKSUM))), os = Os.WINDOWS)
    assertEquals("j3 0.1.3 is ready to install", windows.title)
    assertEquals(listOf("Checksum is the one on GitHub" to Tone.PASSED, "On Windows, j3 checks only the checksum." to Tone.DIM), windows.lines)
    assertEquals(listOf("Show in Explorer", "Open installer"), windows.buttons)
    val linux = view(UpdateState.Ready(release, file, listOf(ProofResult.Passed(Proof.CHECKSUM))), os = Os.LINUX)
    assertEquals("On Linux, j3 checks only the checksum." to Tone.DIM, linux.lines[1])
    assertEquals(listOf("Show in Files"), linux.buttons)
  }

  @Test
  fun `a screen reader hears whether a proof passed`() {
    assertEquals("Passed: Notarized by Apple", lineSaid("Notarized by Apple" to Tone.PASSED))
    assertEquals("Failed: Notarized by Apple", lineSaid("Notarized by Apple" to Tone.FAILED))
    assertEquals("Look", lineSaid("Look" to Tone.TEXT))
  }

  @Test
  fun `Codex on 990c07a97445 - a j3 built by hand whose download failed a proof never says ready, and a failed read says why`() {
    val failed = listOf(ProofResult.Passed(Proof.CHECKSUM), ProofResult.NoTeamOfOwn, ProofResult.Failed(Proof.NOTARIZED, "macOS did not answer whether Apple notarized it."))
    val v = view(UpdateState.Failed(release, proofFailedWords(Proof.NOTARIZED), failed))
    assertFalse((listOf(v.title) + v.lines.map { it.first }).any { "ready" in it }, v.toString())
    assertTrue(v.lines.contains("macOS did not answer whether Apple notarized it." to Tone.DIM), v.toString())
    val plain = view(UpdateState.Failed(release, proofFailedWords(Proof.SIGNATURE), listOf(ProofResult.Passed(Proof.CHECKSUM), ProofResult.Failed(Proof.SIGNATURE, "Another developer signed it."))))
    assertEquals(3, plain.lines.size)
  }

  @Test
  fun `whole review - a stopped download does not say that j3 looks`() {
    val v = view(UpdateState.Idle)
    assertFalse(v.lines.any { "Looking" in it.first }, v.toString())
    assertEquals("Close", v.primary)
  }
}
