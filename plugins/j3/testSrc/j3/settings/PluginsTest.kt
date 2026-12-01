package j3.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PluginsTest {
  private val platform = PlatformFacts("253.2100.7", setOf("com.intellij.modules.platform", "com.intellij.modules.lang"), setOf("Git4Idea", "org.jetbrains.plugins.terminal", "org.jetbrains.plugins.yaml"))
  private fun plugin(id: String = "Docker", name: String = "Docker", version: String = "253.1", vendor: String = "Vendor s.r.o.", since: String? = "253.1", until: String? = "253.*",
                     requires: List<String> = listOf("com.intellij.modules.platform"), failure: String? = null) = PluginFacts(id, name, version, vendor, since, until, requires, failure)

  @Test
  fun installRefusal() {
    assertNull(installRefusal(plugin(), platform))
    assertNull(installRefusal(plugin(since = null, until = null, requires = emptyList()), platform))
    assertNull(installRefusal(plugin(requires = listOf("org.jetbrains.plugins.yaml", "com.intellij.modules.lang")), platform))
    assertEquals("It requires a module j3 does not have (part of a paid IDE).", installRefusal(plugin(requires = listOf("com.intellij.modules.ultimate")), platform))
    assertEquals("It requires a module j3 does not have (part of a paid IDE).", installRefusal(plugin(requires = listOf("com.intellij.modules.platform", "com.intellij.database")), platform))
    assertEquals("It requires com.example.other, which j3 does not have.", installRefusal(plugin(requires = listOf("com.example.other")), platform))
    assertEquals("It requires com.example.a and 2 more, which j3 does not have.", installRefusal(plugin(requires = listOf("com.example.a", "com.example.b", "com.example.c")), platform))
    assertEquals("It is built for another version of the platform: it needs 261.1 or newer, and j3 is built on 253.2100.7.", installRefusal(plugin(since = "261.1", until = null), platform))
    assertEquals("It is built for another version of the platform: it needs 251.* or older, and j3 is built on 253.2100.7.", installRefusal(plugin(since = "243.1", until = "251.*"), platform))
    assertNull(installRefusal(plugin(since = "253.2100.7", until = "253.2100.7"), platform))
    assertNull(installRefusal(plugin(since = "253", until = "253.2100.*"), platform))
    assertNotNull(installRefusal(plugin(since = "253.2100.8"), platform))
    assertNotNull(installRefusal(plugin(until = "253.2100.6"), platform))
    assertEquals("j3 already has a plugin with this id.", installRefusal(plugin(id = "Git4Idea"), platform))
    assertEquals("This is not a plugin: it says no id.", installRefusal(plugin(id = " "), platform))
    assertEquals("It says a version range that cannot be read.", installRefusal(plugin(since = "next year"), platform))
    assertEquals("Database Tools cannot be installed", refusalTitle("Database Tools"))
    assertEquals("Install Docker 253.1?", installTitle(plugin()))
    assertEquals(INSTALL_WARNING, "A plugin can read your files and run programs.")
  }

  @Test
  fun pluginRows() {
    val bundled = listOf(plugin("org.jetbrains.plugins.terminal", "Terminal", "253.2"), plugin("Git4Idea", "Git", "253.2"))
    val added = listOf(plugin("Kube", "Kubernetes", failure = "a module is absent"), plugin(), plugin("off.one", "Zed tools", version = "1.0"), plugin("Git4Idea", "Another Git", "9"))
    val rows = pluginRows(bundled, added, setOf("off.one", "Git4Idea"))
    assertEquals(listOf("Another Git", "Docker", "Kubernetes", "Zed tools", "Git", "Terminal"), rows.map { it.name })
    assertEquals(PluginRow("Docker", "Docker", "253.1", "Vendor s.r.o.", added = true, on = true, note = null, why = null), rows[1])
    assertEquals(PluginRow("Kube", "Kubernetes", "253.1", "Vendor s.r.o.", added = true, on = false, note = "off: failed at start", why = "a module is absent"), rows[2])
    assertEquals(PluginRow("off.one", "Zed tools", "1.0", "Vendor s.r.o.", added = true, on = false, note = "off", why = null), rows[3])
    assertEquals(PluginRow("Git4Idea", "Another Git", "9", "Vendor s.r.o.", added = true, on = false, note = "off: j3 has its own", why = null), rows[0])
    assertEquals(PluginRow("Git4Idea", "Git", "bundled", "", added = false, on = true, note = "always on", why = null), rows[4], "a bundled plugin is on whatever the list of the disabled says")
    assertEquals(listOf(PLUGINS_ADDED to 4, PLUGINS_OWN to 2), pluginSections(rows))
    assertEquals(emptyList<PluginRow>(), pluginRows(emptyList(), emptyList(), emptySet()))
    assertEquals(listOf(PLUGINS_OWN to 1), pluginSections(pluginRows(bundled.take(1), emptyList(), emptySet())))
    assertEquals("Changes take effect after a restart.", PLUGINS_RESTART_NOTE)
  }

  @Test
  fun `a descriptor of any shape gives one line per field and an answer in time`() {
    val hostile = PluginFacts("id\nx", "Name\nSecond line\u0000" + "n".repeat(5_000), "1\n2" + "v".repeat(500), "V\u2028W" + "w".repeat(5_000), "1".repeat(100_000), "*".repeat(100_000), List(100_000) { "req\n$it" }, "boom\n" + "f".repeat(100_000))
    val began = System.nanoTime()
    val refusal = installRefusal(hostile, platform)
    assertNotNull(refusal)
    assertTrue(refusal!!.none { it.isISOControl() } && refusal.length < 400, refusal.take(100))
    val row = pluginRows(emptyList(), listOf(hostile), emptySet()).single()
    for (text in listOf(row.id, row.name, row.version, row.vendor, row.note ?: "", row.why ?: "", installTitle(hostile), refusalTitle(hostile.name))) {
      assertTrue(text.none { it.isISOControl() || it == '\u2028' } && text.length <= 320, text.take(60))
    }
    installRefusal(plugin(requires = List(200_000) { "com.intellij.modules.platform" }), platform.copy(modules = List(100_000) { "m$it" }.toSet()))
    pluginRows(List(50_000) { plugin("b$it", "B$it") }, List(50_000) { plugin("a$it", "A$it") }, List(50_000) { "a$it" }.toSet())
    for (build in listOf("", ".", "253.", "253..1", "-1", "253.99999999999999999999", "253.*.1", "*", "IU-253.1", "253.1.SNAPSHOT")) installRefusal(plugin(since = build, until = build), platform.copy(build = build))
    assertTrue((System.nanoTime() - began) / 1_000_000 < 5_000)
    assertNull(installRefusal(plugin(since = "IU-253.1", until = "253.SNAPSHOT"), platform), "a product's letters before a build, and a build that is not numbered yet")
  }

  @Test
  fun `Codex on 6c87ccf - a requirement that says nothing is not passed over`() {
    for (requires in listOf(listOf(""), listOf("com.intellij.modules.platform", "  "), listOf("\n"))) {
      assertEquals("It says a requirement that cannot be read.", installRefusal(plugin(requires = requires), platform), "$requires")
    }
  }
}
