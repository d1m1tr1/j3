package org.jetbrains.intellij.build

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class J3BrowserPackagingTest {
  @Test
  fun `the Mac arm installer uses the bundled plugin with no debug port`(@TempDir root: Path) {
    val product = RebasedProperties(root)
    val before = product.additionalIdeJvmArguments.toList()
    product.configureJ3Browser(listOf(OsFamily.MACOS), JvmArchitecture.aarch64)
    product.configureJ3Browser(listOf(OsFamily.MACOS), JvmArchitecture.aarch64)
    assertTrue(product.bundlesJ3Browser)
    assertEquals(before + listOf(
      "-Djcef.native.bundle.path=\$APP_PACKAGE/Contents/plugins/jcef-plugin/jcef",
      "-Djcef.remote.enabled=false",
      "-Dide.browser.jcef.osr.siteIsolation.disable=false",
      "-Dide.browser.jcef.debug.port=-1",
      "-Dide.browser.jcef.debug.port.random.enabled=false",
      "-Dide.browser.jcef.sandbox.enable=true",
      "-Djcef_skip_chromium_special_args=true",
      "-Dide.browser.jcef.component.update.disable=true",
      "-Dide.browser.jcef.run-under-superuser.allowed=false",
    ), product.additionalIdeJvmArguments)
  }

  @Test
  fun `the small program between an agent and j3 is a jar of its own beside that of j3`(@TempDir root: Path) {
    val layout = RebasedProperties(root).layoutOf("intellij.j3")
    assertEquals(listOf("j3-bridge.jar"), layout?.includedModules?.filter { it.moduleName == "intellij.j3.bridge" }?.map { it.relativeOutputFile })
    // The folder and the jar of the plugin keep their names.
    assertEquals("j3", layout?.directoryName)
    assertEquals(listOf("j3.jar"), layout?.includedModules?.filter { it.moduleName == "intellij.j3" }?.map { it.relativeOutputFile })
  }

  @Test
  fun `the other builds keep their plugins and launcher arguments`(@TempDir root: Path) {
    val product = RebasedProperties(root)
    val before = product.additionalIdeJvmArguments.toList()
    for (os in listOf(listOf(OsFamily.LINUX), listOf(OsFamily.WINDOWS), OsFamily.entries, emptyList())) {
      product.configureJ3Browser(os, JvmArchitecture.aarch64)
    }
    product.configureJ3Browser(listOf(OsFamily.MACOS), JvmArchitecture.x64)
    product.configureJ3Browser(listOf(OsFamily.MACOS), null)
    assertFalse(product.bundlesJ3Browser)
    assertEquals(before, product.additionalIdeJvmArguments)
  }
}
