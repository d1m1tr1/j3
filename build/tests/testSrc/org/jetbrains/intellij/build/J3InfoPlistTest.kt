// j3: the Info.plist of the macOS bundle, see build/src/org/jetbrains/intellij/build/RebasedProperties.kt.
package org.jetbrains.intellij.build

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class J3InfoPlistTest {
  private val platform = """
    <dict>
      <key>CFBundleDocumentTypes</key>
      <array>
        <dict>
          <key>CFBundleTypeName</key>
          <string>All documents</string>
        </dict>
      </array>
      <key>CFBundleGetInfoString</key>
      <string>j3 263.7307, build IC-263.7307.12. Copyright JetBrains s.r.o., (c) 2000-2026</string>
      <key>CFBundleShortVersionString</key>
      <string>263.7307</string>
      <key>CFBundleVersion</key>
      <string>IC-263.7307.12</string>
      <key>NSCameraUsageDescription</key>
      <string>An application in j3 requests access to the device's camera.</string>
      <key>NSMicrophoneUsageDescription</key>
      <string>An application in j3 requests access to the device's microphone.</string>
      <key>NSDesktopFolderUsageDescription</key>
      <string>An application in j3 requests access to the user's Desktop folder.</string>
      <key>NSDocumentsFolderUsageDescription</key>
      <string>An application in j3 requests access to the user's Documents folder.</string>
      <key>NSDownloadsFolderUsageDescription</key>
      <string>An application in j3 requests access to the user's Downloads folder.</string>
      <key>NSNetworkVolumesUsageDescription</key>
      <string>An application in j3 requests access to files on a network volume.</string>
      <key>NSRemovableVolumesUsageDescription</key>
      <string>An application in j3 requests access to files on a removable volume.</string>
      <key>NSLocationUsageDescription</key>
      <string>An application in j3 requests access to the user's location information.</string>
      <key>NSBluetoothAlwaysUsageDescription</key>
      <string>An application in j3 requests access to Bluetooth.</string>
      <key>NSAppleEventsUsageDescription</key>
      <string>An application in j3 requests the ability to send Apple events.</string>
      <key>NSLocalNetworkUsageDescription</key>
      <string>j3's features, such as SSH and database connectivity, require permissions for accessing the local network.</string>
    </dict>
  """.trimIndent()

  private val look = "A command that an agent or you started in j3 wants to look here. Most work does not need it: you can refuse."
  private val downloads = "j3 saves a new version of j3 here when you download it, and a command that an agent or you started may look here. You can refuse."
  private val lookKeys = listOf(
    "NSDesktopFolderUsageDescription", "NSDocumentsFolderUsageDescription", "NSDownloadsFolderUsageDescription",
    "NSNetworkVolumesUsageDescription", "NSRemovableVolumesUsageDescription",
  )
  private val otherKeys = listOf(
    "NSCameraUsageDescription", "NSMicrophoneUsageDescription", "NSLocationUsageDescription", "NSBluetoothAlwaysUsageDescription",
    "NSAppleEventsUsageDescription", "NSLocalNetworkUsageDescription",
  )

  private fun value(plist: String, key: String) = Regex("<key>$key</key>\\s*<string>([^<]*)</string>").find(plist)?.groupValues?.get(1)

  @Test
  fun `the bundle says the version of j3 in Finder, and keeps the number of the build`() {
    val plist = j3InfoPlist(platform, "0.1.3")
    assertEquals("0.1.3", value(plist, "CFBundleShortVersionString"))
    assertEquals("IC-263.7307.12", value(plist, "CFBundleVersion"))
    assertEquals("j3 0.1.3. Built on the IntelliJ Platform, Copyright JetBrains s.r.o. and contributors; see LICENSE.txt and NOTICE.txt.", value(plist, "CFBundleGetInfoString"))
    assertFalse("All documents" in plist)
  }

  @Test
  fun `a template without what is rewritten fails the build`() {
    for (gone in listOf("CFBundleShortVersionString", "CFBundleGetInfoString", "All documents")) {
      assertThrows(IllegalStateException::class.java, { j3InfoPlist(platform.replace(gone, "Other"), "0.1.3") }, gone)
    }
  }

  @Test
  fun `the questions about folders, volumes, Music and Photos say who asks and that the user can refuse`() {
    val plist = j3InfoPlist(platform, "0.1.3")
    for (key in lookKeys + "NSAppleMusicUsageDescription" + "NSPhotoLibraryUsageDescription") {
      // Downloads: Check for Updates saves a new version of j3 there (issue #18).
      val text = if (key == "NSDownloadsFolderUsageDescription") downloads else look
      assertEquals(text, value(plist, key), key)
      assertEquals(1, Regex("<key>$key</key>").findAll(plist).count(), key)
    }
    // Still one dictionary, with the added lines in it.
    assertTrue(plist.trimEnd().endsWith("</dict>"))
    assertEquals(Regex("<dict>").findAll(plist).count(), Regex("</dict>").findAll(plist).count())
  }

  @Test
  fun `the other questions keep their meaning, with j3 as the one that asks`() {
    val plist = j3InfoPlist(platform, "0.1.3")
    assertEquals("j3 requests access to the device's camera.", value(plist, "NSCameraUsageDescription"))
    assertEquals("j3 requests access to the device's microphone.", value(plist, "NSMicrophoneUsageDescription"))
    assertEquals("j3 requests the ability to send Apple events.", value(plist, "NSAppleEventsUsageDescription"))
    assertEquals("j3's features, such as SSH and database connectivity, require permissions for accessing the local network.", value(plist, "NSLocalNetworkUsageDescription"))
    assertFalse("An application in" in plist)
  }

  @Test
  fun `a question for Music that the platform has by now is written over and is there once`() {
    val with = platform.replace("<key>CFBundleVersion</key>", "<key>NSAppleMusicUsageDescription</key>\n<string>The platform's.</string>\n<key>CFBundleVersion</key>")
    val plist = j3InfoPlist(with, "0.1.3")
    assertEquals(look, value(plist, "NSAppleMusicUsageDescription"))
    assertEquals(1, Regex("NSAppleMusicUsageDescription").findAll(plist).count())
  }

  @Test
  fun `a template without a question fails the build`() {
    for (gone in lookKeys + otherKeys) {
      val error = assertThrows(IllegalStateException::class.java, { j3InfoPlist(platform.replace(gone, "Other"), "0.1.3") }, gone)
      assertTrue(gone in error.message!!)
    }
  }

  @Test
  fun `a question in other words that does not name j3 first fails the build`() {
    for (other in listOf("A program in j3 requests access to the device's camera.", "An application in J3 requests access to the device's camera.")) {
      val error = assertThrows(IllegalStateException::class.java, { j3InfoPlist(platform.replace("An application in j3 requests access to the device's camera.", other), "0.1.3") }, other)
      assertTrue("NSCameraUsageDescription" in error.message!!)
    }
  }

  @Test
  fun `no language keeps a question or the Get Info line of its own`() {
    val strings = "CFBundleGetInfoString = \"j3 263\";\n\n" + (lookKeys + otherKeys).joinToString("\n") { "$it = \"j3 のアプリケーション\";" } + "\nCFBundleName = \"j3\";\n"
    assertEquals("CFBundleName = \"j3\";\n", j3InfoPlistStrings(strings))
    // The last line of a file may have no end of line. An empty file is no file of texts for macOS: a comment makes it one.
    assertEquals("/* The texts are in Info.plist. */\n", j3InfoPlistStrings(strings.substringBefore("\nCFBundleName")))
    for (gone in lookKeys + otherKeys + "CFBundleGetInfoString") {
      assertThrows(IllegalStateException::class.java, { j3InfoPlistStrings(strings.replace(gone, "Other")) }, gone)
    }
  }

  @Test
  fun `the version is read from the file of the app, and a file without one fails the build`(@TempDir home: Path) {
    val file = home.resolve("plugins/j3/resources/j3/version.txt")
    Files.createDirectories(file.parent)
    Files.writeString(file, "0.1.3\n")
    assertEquals("0.1.3", j3Version(home))
    for (wrong in listOf("", "v0.1.3", "0.1.3 0.1.4")) {
      Files.writeString(file, wrong)
      assertTrue(assertThrows(IllegalStateException::class.java) { j3Version(home) }.message!!.contains("version.txt"))
    }
  }
}
