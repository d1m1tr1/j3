package j3.ui.web

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream

class BrowserDataTest {
  @TempDir lateinit var temp: Path

  private fun profile(): Path {
    val root = temp.toRealPath()
    assumeTrue(Files.newDirectoryStream(root).use { it is SecureDirectoryStream<Path> })
    return Files.createDirectory(root.resolve("jcef_cache"))
  }

  @Test fun waitsForRestartAndOnlyClearsTheTwoCacheDirectoriesOnce() {
    val profile = profile()
    val cookie = Files.createFile(Files.createDirectories(profile.resolve("Default/Network")).resolve("Cookies"))
    val other = Files.createFile(profile.resolveSibling("browser-places.txt"))
    val temporary = Files.createDirectory(profile.resolveSibling("jcef_cache_temp"))
    Files.createSymbolicLink(profile.resolve("shortcut"), other)
    val current = BrowserClearing()
    assertTrue(current.request(profile))
    Files.createFile(profile.resolve("updated-during-exit"))
    assertTrue(current.request(profile))
    assertTrue(current.prepare(profile) { true })
    assertTrue(Files.exists(cookie))
    val next = BrowserClearing()
    assertFalse(next.prepare(profile) { true })
    assertTrue(Files.exists(cookie))
    assertTrue(next.prepare(profile) { false })
    assertTrue(Files.exists(other))
    assertFalse(Files.exists(profile))
    assertFalse(Files.exists(temporary))
    Files.createDirectory(profile)
    assertTrue(next.prepare(profile) { false })
    assertTrue(Files.isDirectory(profile))
  }

  @Test fun rejectProfileMarkerAndParentLinksWithoutFollowingThem() {
    val profile = profile()
    val other = Files.createDirectory(profile.resolveSibling("other"))
    val safe = Files.createFile(other.resolve("keep"))
    val marker = profile.resolveSibling(".j3-clear-browser-on-restart")
    Files.createSymbolicLink(marker, safe)
    assertFalse(BrowserClearing().request(profile))
    assertFalse(BrowserClearing().prepare(profile) { false })
    Files.delete(marker)
    val redirected = Files.createSymbolicLink(profile.resolveSibling("redirect"), profile.parent)
    assertFalse(BrowserClearing().request(redirected.resolve("jcef_cache")))
    assertTrue(BrowserClearing().request(profile))
    Files.delete(profile)
    Files.createSymbolicLink(profile, other)
    assertFalse(BrowserClearing().prepare(profile) { false })
    assertTrue(Files.exists(safe))
    assertTrue(Files.exists(marker))
  }

  @Test fun incompleteStorageOrMissingMarkersNeverCauseADeletion() {
    val profile = profile()
    val cookie = Files.createFile(profile.resolve("Cookies"))
    assertTrue(BrowserClearing().prepare(profile) { error("No marker must not start Chromium") })
    assertTrue(Files.exists(cookie))
    val other = Files.createDirectory(profile.resolveSibling("other"))
    Files.createSymbolicLink(profile.resolveSibling("jcef_cache_temp"), other)
    assertFalse(BrowserClearing().request(profile))
    assertTrue(Files.exists(cookie))
    assertTrue(Files.exists(other))
  }

  @Test fun replacementDirectoryOrDamagedMarkerBlocksTheBrowserAndPreservesBothFolders() {
    val profile = profile()
    val next = BrowserClearing()
    assertTrue(BrowserClearing().request(profile))
    val previous = Files.move(profile, profile.resolveSibling("old"))
    val replacement = Files.createDirectory(profile)
    assertFalse(next.prepare(profile) { false })
    assertTrue(Files.exists(previous))
    assertTrue(Files.exists(replacement))
    Files.writeString(profile.resolveSibling(".j3-clear-browser-on-restart"), "../../wrong")
    assertFalse(next.prepare(profile) { false })
    assertTrue(Files.exists(replacement))
    assertFalse(next.request(previous))
  }
}
