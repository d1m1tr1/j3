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
    </dict>
  """.trimIndent()

  private fun value(plist: String, key: String) = Regex("<key>$key</key>\\s*<string>([^<]*)</string>").find(plist)?.groupValues?.get(1)

  @Test
  fun `the bundle says the version of j3 in Finder, and keeps the number of the build`() {
    val plist = j3InfoPlist(platform, "0.1.2")
    assertEquals("0.1.2", value(plist, "CFBundleShortVersionString"))
    assertEquals("IC-263.7307.12", value(plist, "CFBundleVersion"))
    assertEquals("j3 0.1.2. Built on the IntelliJ Platform, Copyright JetBrains s.r.o. and contributors; see LICENSE.txt and NOTICE.txt.", value(plist, "CFBundleGetInfoString"))
    assertFalse("All documents" in plist)
  }

  @Test
  fun `a template without what is rewritten fails the build`() {
    for (gone in listOf("CFBundleShortVersionString", "CFBundleGetInfoString", "All documents")) {
      assertThrows(IllegalStateException::class.java, { j3InfoPlist(platform.replace(gone, "Other"), "0.1.2") }, gone)
    }
  }

  @Test
  fun `the version is read from the file of the app, and a file without one fails the build`(@TempDir home: Path) {
    val file = home.resolve("plugins/j3/resources/j3/version.txt")
    Files.createDirectories(file.parent)
    Files.writeString(file, "0.1.2\n")
    assertEquals("0.1.2", j3Version(home))
    for (wrong in listOf("", "v0.1.2", "0.1.2 0.1.3")) {
      Files.writeString(file, wrong)
      assertTrue(assertThrows(IllegalStateException::class.java) { j3Version(home) }.message!!.contains("version.txt"))
    }
  }
}
