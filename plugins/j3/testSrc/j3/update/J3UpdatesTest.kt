package j3.update

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class J3UpdatesTest {
  @TempDir
  lateinit var folder: Path

  private val release = releaseOf(answerOf(tag = "v0.1.4"))!!
  private val asset = assetFor(release, Os.MAC, "aarch64")!!
  private val newer = Look.Newer(release, asset, 1_000)

  /** The fakes of one test: [looks] counts the looks, [gate] holds a look until it is completed. */
  private inner class Fixture(
    var on: Boolean = true,
    val gate: CompletableDeferred<Unit>? = null,
    val found: Look = newer,
    val holdDownload: Boolean = false,
    val proofGate: CompletableDeferred<Unit>? = null,
    val results: List<ProofResult> = listOf(ProofResult.Passed(Proof.CHECKSUM), ProofResult.Passed(Proof.SIGNATURE), ProofResult.Passed(Proof.NOTARIZED)),
    val placeable: Boolean = true,
    /** The part is put in place of another file after the download made it: the proofs then fail. */
    val swap: Boolean = false,
    val onGate: CompletableDeferred<Unit>? = null,
  ) {
    val scope = TestScope(StandardTestDispatcher())
    var looks = 0
    var downloadCancelled = false
    val part: Path = folder.resolve("j3-0.1.4-aarch64.dmg.part")
    /** The keys of the disk, as Linux gives them. */
    val keys = LinuxKeys()
    /** j3's hold on its part, once the download made it. */
    var own: OwnFile? = null
    /** Whether j3 held its part while the proofs ran. */
    var heldInProofs: Boolean? = null

    /** Another file is put in the place of the part. On Linux it can get the part's key when j3 let the part go. */
    fun swap() {
      val key = keys(part)!!
      Files.delete(part)
      Files.writeString(part, "another's")
      keys.madeAfter(part, key, own!!.held)
    }

    val updates = J3Updates(
      scope.backgroundScope,
      on = {
        onGate?.await()
        on
      },
      look = {
        looks++
        gate?.await()
        found
      },
      download = { _, _, progress ->
        if (holdDownload) {
          progress(10)
          try {
            awaitCancellation()
          }
          finally {
            downloadCancelled = true
          }
        }
        Files.writeString(part, "bytes")
        own = holdFile(part, keys)
        if (swap) swap()
        Downloaded.Done(part, HEX, own)
      },
      proofs = { _, _, _ ->
        heldInProofs = own?.held
        // As the programs do: they do not end at a Cancel.
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { proofGate?.await() }
        results
      },
      place = { _, _, from, ours -> if (placeable) placeFile(from, asset.first, "0.1.4", ours) else null },
      io = StandardTestDispatcher(scope.testScheduler),
    )

    fun run() = scope.runCurrent()
  }

  @Test
  fun `with the switch off nothing is asked and the window says it is off`() {
    val f = Fixture(on = false)
    f.updates.check()
    f.run()
    assertEquals(UpdateState.Off, f.updates.state.value)
    assertEquals(0, f.looks)
  }

  @Test
  fun `two presses at once make one look`() {
    val gate = CompletableDeferred<Unit>()
    val f = Fixture(gate = gate)
    f.updates.check()
    f.run()
    f.updates.check()
    f.run()
    assertEquals(UpdateState.Looking, f.updates.state.value)
    gate.complete(Unit)
    f.run()
    assertEquals(1, f.looks)
    assertEquals(UpdateState.Answer(newer), f.updates.state.value)
  }

  @Test
  fun `the switch is read at each press`() {
    val f = Fixture()
    f.updates.check()
    f.run()
    f.on = false
    f.updates.check()
    f.run()
    assertEquals(UpdateState.Off, f.updates.state.value)
    assertEquals(1, f.looks)
  }

  @Test
  fun `a press while downloading does not look, and Cancel stops the download and is Idle`() {
    val f = Fixture(holdDownload = true)
    f.updates.check()
    f.run()
    f.updates.download()
    f.run()
    assertEquals(UpdateState.Downloading(release, 10, asset.first.size), f.updates.state.value)
    f.updates.check()
    f.run()
    assertEquals(1, f.looks)
    assertTrue(f.updates.state.value is UpdateState.Downloading)
    f.updates.cancel()
    f.run()
    assertEquals(UpdateState.Idle, f.updates.state.value)
    assertTrue(f.downloadCancelled)
  }

  @Test
  fun `all proofs passed give the file its name, and a press then shows it without a look`() {
    val f = Fixture()
    f.updates.check()
    f.run()
    f.updates.download()
    f.run()
    val ready = f.updates.state.value as UpdateState.Ready
    assertEquals(folder.resolve("j3-0.1.4-aarch64.dmg"), ready.file)
    assertTrue(Files.isRegularFile(ready.file))
    assertFalse(Files.exists(f.part))
    f.updates.check()
    f.run()
    assertEquals(ready, f.updates.state.value)
    assertEquals(1, f.looks)
  }

  @Test
  fun `a ready file that was taken away is looked for again`() {
    val f = Fixture()
    f.updates.check()
    f.run()
    f.updates.download()
    f.run()
    Files.delete((f.updates.state.value as UpdateState.Ready).file)
    f.updates.check()
    f.run()
    assertEquals(2, f.looks)
  }

  @Test
  fun `a failed proof deletes the part and says which proof`() {
    val results = listOf(ProofResult.Passed(Proof.CHECKSUM), ProofResult.Failed(Proof.SIGNATURE, "Another developer signed it."))
    val f = Fixture(results = results)
    f.updates.check()
    f.run()
    f.updates.download()
    f.run()
    assertEquals(UpdateState.Failed(release, "j3 deleted the download: Signed by the same developer as your j3 failed.", results), f.updates.state.value)
    assertFalse(Files.exists(f.part))
    assertEquals(listOf<String>(), Files.list(folder).use { it.toList() }.map { it.fileName.toString() })
  }

  @Test
  fun `a j3 built by hand is ready with that line`() {
    val results = listOf(ProofResult.Passed(Proof.CHECKSUM), ProofResult.NoTeamOfOwn, ProofResult.Passed(Proof.NOTARIZED))
    val f = Fixture(results = results)
    f.updates.check()
    f.run()
    f.updates.download()
    f.run()
    assertEquals(results, (f.updates.state.value as UpdateState.Ready).proofs)
  }

  @Test
  fun `Cancel while the proofs run deletes the part and nothing gets a name`() {
    val gate = CompletableDeferred<Unit>()
    val f = Fixture(proofGate = gate)
    f.updates.check()
    f.run()
    f.updates.download()
    f.run()
    assertTrue(f.updates.state.value is UpdateState.Proving)
    f.updates.cancel()
    gate.complete(Unit)
    f.run()
    assertEquals(UpdateState.Idle, f.updates.state.value)
    assertEquals(listOf<String>(), Files.list(folder).use { it.toList() }.map { it.fileName.toString() })
  }

  @Test
  fun `a name that cannot be given is a failure and the part goes`() {
    val f = Fixture(placeable = false)
    f.updates.check()
    f.run()
    f.updates.download()
    f.run()
    assertEquals(DOWNLOADS_NOT_WRITTEN, (f.updates.state.value as UpdateState.Failed).words)
    assertFalse(Files.exists(f.part))
  }

  @Test
  fun `the end of the app stops a download`() {
    val f = Fixture(holdDownload = true)
    f.updates.check()
    f.run()
    f.updates.download()
    f.run()
    f.updates.stop()
    f.run()
    assertTrue(f.downloadCancelled)
  }

  @Test
  fun `the final name never writes over a file, and takes the next free one`() {
    Files.writeString(folder.resolve("j3-0.1.4-aarch64.dmg"), "the user's")
    val part = Files.writeString(folder.resolve("j3-0.1.4-aarch64.dmg.part"), "new")
    assertEquals(folder.resolve("j3-0.1.4-aarch64 (2).dmg"), holdFile(part).use { placeFile(part, asset.first, "0.1.4", it) })
    assertEquals("the user's", Files.readString(folder.resolve("j3-0.1.4-aarch64.dmg")))
    assertEquals("new", Files.readString(folder.resolve("j3-0.1.4-aarch64 (2).dmg")))
    assertFalse(Files.exists(part))
  }

  @Test
  fun `Codex on 3ba1338095d7 - a Cancel as the proofs end gives no file a name, and a part of another is not deleted`() {
    val gate = CompletableDeferred<Unit>()
    val f = Fixture(proofGate = gate)
    f.updates.check()
    f.run()
    f.updates.download()
    f.run()
    // The part is replaced by another file while the proofs run: it is not j3's to delete.
    f.swap()
    f.updates.cancel()
    gate.complete(Unit)
    f.run()
    assertEquals(UpdateState.Idle, f.updates.state.value)
    assertEquals("another's", Files.readString(f.part))
    assertFalse(Files.exists(folder.resolve("j3-0.1.4-aarch64.dmg")))
  }

  @Test
  fun `Codex on 3ba1338095d7 - a new download waits until the stopped one has ended`() {
    val gate = CompletableDeferred<Unit>()
    val f = Fixture(proofGate = gate)
    f.updates.check()
    f.run()
    f.updates.download()
    f.run()
    f.updates.cancel()
    // The stopped one is still in its proofs: a press of Check for Updates starts nothing yet.
    f.updates.check()
    f.run()
    assertEquals(1, f.looks)
    gate.complete(Unit)
    f.run()
    f.updates.check()
    f.run()
    assertEquals(2, f.looks)
  }

  @Test
  fun `whole review - a part put in place of j3's is never named and never deleted`() {
    val f = Fixture(swap = true)
    f.updates.check()
    f.run()
    f.updates.download()
    f.run()
    assertEquals(DOWNLOADS_NOT_WRITTEN, (f.updates.state.value as UpdateState.Failed).words)
    assertEquals("another's", Files.readString(f.part))
    assertFalse(Files.exists(folder.resolve("j3-0.1.4-aarch64.dmg")))
  }

  @Test
  fun `whole review - the switch is read once the settings are read`() {
    val gate = CompletableDeferred<Unit>()
    val f = Fixture(on = false, onGate = gate)
    f.updates.check()
    f.run()
    assertEquals(UpdateState.Idle, f.updates.state.value)
    gate.complete(Unit)
    f.run()
    assertEquals(UpdateState.Off, f.updates.state.value)
  }

  @Test
  fun `whole review - a final name is given only to the file that j3 wrote`() {
    val keys = LinuxKeys()
    val part = Files.writeString(folder.resolve("j3-0.1.4-aarch64.dmg.part"), "ours")
    holdFile(part, keys).use { ours ->
      val key = keys(part)!!
      Files.delete(part)
      Files.writeString(part, "another's")
      keys.madeAfter(part, key, ours.held)
      assertEquals(null, placeFile(part, asset.first, "0.1.4", ours))
    }
    assertFalse(Files.exists(folder.resolve("j3-0.1.4-aarch64.dmg")))
    assertEquals(null, placeFile(part, asset.first, "0.1.4", null))
  }

  @Test
  fun `CI on Linux - a part that j3 let go gets no final name, though its key is the same`() {
    val keys = LinuxKeys()
    val part = Files.writeString(folder.resolve("j3-0.1.4-aarch64.dmg.part"), "ours")
    val ours = holdFile(part, keys)
    ours.close()
    assertEquals(null, placeFile(part, asset.first, "0.1.4", ours))
    assertEquals("ours", Files.readString(part))
    assertFalse(Files.exists(folder.resolve("j3-0.1.4-aarch64.dmg")))
  }

  @Test
  fun `CI on Linux - j3 holds its part while the proofs run, and lets it go when it is named`() {
    val f = Fixture()
    f.updates.check()
    f.run()
    f.updates.download()
    f.run()
    assertTrue(f.updates.state.value is UpdateState.Ready)
    assertEquals(true, f.heldInProofs)
    assertFalse(f.own!!.held)
  }

  @Test
  fun `CI on Linux - j3 lets its part go after a failed proof, a Cancel, a name not given and the end of the app`() {
    /** Downloads with [f], ends it with [end], and checks that the part is gone and j3 holds it no more. */
    fun ends(f: Fixture, end: () -> Unit = {}) {
      f.updates.check()
      f.run()
      f.updates.download()
      f.run()
      end()
      assertFalse(f.own!!.held)
      assertFalse(Files.exists(f.part))
    }
    ends(Fixture(results = listOf(ProofResult.Failed(Proof.CHECKSUM, "The checksum differs from GitHub's."))))
    ends(Fixture(placeable = false))
    val gate = CompletableDeferred<Unit>()
    val cancelled = Fixture(proofGate = gate)
    ends(cancelled) {
      cancelled.updates.cancel()
      gate.complete(Unit)
      cancelled.run()
    }
    val last = CompletableDeferred<Unit>()
    val ended = Fixture(proofGate = last)
    ends(ended) {
      ended.updates.stop()
      ended.run()
      // The programs of the proofs do not end at a stop: j3 holds its part until they end.
      assertTrue(ended.own!!.held)
      last.complete(Unit)
      ended.run()
    }
  }
}
