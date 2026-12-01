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

  @Test
  fun `an archive with a file outside its own folder, or with nothing in it, is refused before it is read`() {
    assertNull(archiveProblem(listOf("Docker/", "Docker/lib/", "Docker/lib/docker.jar")))
    assertNull(archiveProblem(listOf("tool.jar")))
    for (bad in listOf("Docker/lib/../../evil.jar", "../evil.jar", "..", "/etc/x", "Docker\\..\\x", "C:/x", "Docker/./../x")) {
      assertEquals(ARCHIVE_OUTSIDE, archiveProblem(listOf("Docker/lib/a.jar", bad)), bad)
    }
    assertEquals(ARCHIVE_EMPTY, archiveProblem(emptyList()))
    assertEquals(ARCHIVE_EMPTY, archiveProblem(listOf("Docker/", "Docker/lib/")))
    assertEquals("Nothing was installed: the archive holds a file outside its own folder.", ARCHIVE_OUTSIDE)
    assertEquals("This is not a plugin: the archive is empty.", ARCHIVE_EMPTY)
    // Many names, one long name: an answer in time.
    val began = System.nanoTime()
    archiveProblem(List(200_000) { "a/b$it" } + ("a/" + "x/".repeat(50_000) + "y"))
    assertTrue((System.nanoTime() - began) / 1_000_000 < 3_000)
  }

  @Test
  fun `what a plugin needs is said by the names j3 has for them, the platform's own modules aside`() {
    val names = mapOf("org.jetbrains.plugins.terminal" to "Terminal", "org.jetbrains.plugins.yaml" to "YAML")
    assertEquals("Needs: Terminal, YAML", needsLine(listOf("com.intellij.modules.platform", "org.jetbrains.plugins.terminal", "org.jetbrains.plugins.yaml", "org.jetbrains.plugins.yaml"), names))
    assertNull(needsLine(listOf("com.intellij.modules.platform", "com.intellij.modules.lang"), names))
    assertNull(needsLine(emptyList(), names))
    // What j3 has no name for is a part of the platform: anything j3 lacks refuses the plugin before this is said.
    assertNull(needsLine(listOf("com.example.x"), names))
    assertEquals("Needs: Terminal and 30 more", needsLine(listOf("org.jetbrains.plugins.terminal") + List(30) { "m$it" }, names + List(30) { "m$it" to "M$it" }))
    assertEquals("all present", NEEDS_PRESENT)
  }

  @Test
  fun `the marketplace switch is off by default and its words name no vendor and no host`() = j3.withTempHome {
    assertEquals("Browse the plugin marketplace", MARKETPLACE_SWITCH)
    assertEquals("Turn on to browse and install plugins from the plugin marketplace. While off, j3 contacts no plugin server.", MARKETPLACE_NOTE)
    for (text in listOf(MARKETPLACE_SWITCH, MARKETPLACE_NOTE, MARKETPLACE_BROWSE, INSTALL_WARNING, REFUSED_PAID, PLUGINS_RESTART_NOTE, PLUGINS_INSTALL, PLUGINS_RESTART)) {
      for (word in listOf("jetbrains", "intellij", ".com", "http", "www", "s.r.o")) assertTrue(!text.lowercase().contains(word), "$word in $text")
    }
    assertEquals(false, SettingsValues().pluginMarketplace)
    J3Settings().also { it.load() }.updateAll { it.copy(pluginMarketplace = true) }
    assertEquals(true, J3Settings().also { it.load() }.values.value.pluginMarketplace)
  }

  @Test
  fun `a plugin installed or removed in this run shows so until the restart`() {
    val bundled = listOf(plugin("Git4Idea", "Git", "253.2"))
    val rows = pluginRows(bundled, listOf(plugin(), plugin("Kube", "Kubernetes")), emptySet(), installing = listOf(plugin("Yaml.x", "YAML tools", "2.0")), removing = setOf("Kube"))
    assertEquals(listOf("Docker", "Kubernetes", "YAML tools", "Git"), rows.map { it.name })
    assertEquals(PluginRow("Kube", "Kubernetes", "253.1", "Vendor s.r.o.", added = true, on = false, note = "removed at restart", why = null, pending = true), rows[1])
    assertEquals(PluginRow("Yaml.x", "YAML tools", "2.0", "Vendor s.r.o.", added = true, on = true, note = "on after a restart", why = null, pending = true), rows[2])
    // An install of a plugin that is there already replaces it at restart: one row.
    assertEquals(listOf("Docker", "Git"), pluginRows(bundled, listOf(plugin()), emptySet(), installing = listOf(plugin(version = "253.2"))).map { it.name })
    assertEquals("253.2", pluginRows(bundled, listOf(plugin()), emptySet(), installing = listOf(plugin(version = "253.2")))[0].version)
  }

  @Test
  fun `a restart is asked for only while what is on differs from what was loaded`() {
    val added = listOf(plugin(), plugin("Kube", "Kubernetes", failure = "absent"), plugin("off.one", "Zed"))
    val loaded = setOf("Docker")
    assertTrue(!pluginsPending(added, loaded, disabled = setOf("off.one"), installing = emptyList(), removing = emptySet()))
    assertTrue(pluginsPending(added, loaded, disabled = setOf("off.one", "Docker"), installing = emptyList(), removing = emptySet()))
    assertTrue(pluginsPending(added, loaded, disabled = emptySet(), installing = emptyList(), removing = emptySet()))
    assertTrue(pluginsPending(added, loaded, disabled = setOf("off.one"), installing = listOf(plugin("n")), removing = emptySet()))
    assertTrue(pluginsPending(added, loaded, disabled = setOf("off.one"), installing = emptyList(), removing = setOf("Docker")))
  }

  @Test
  fun `why an added plugin did not start is said in j3's words, by the kind of reason the platform gave`() {
    for (kind in listOf("DependencyIsNotResolved", "DependencyIsExcluded", "DependencyIsNotVisible", "RequiredContentModuleIsExcluded")) {
      assertEquals("It requires a module or plugin j3 does not have.", pluginFailure(kind), kind)
    }
    assertEquals("It is built for another version of the platform.", pluginFailure("PluginIsIncompatibleWithProduct"))
    assertEquals("A newer version of it is installed.", pluginFailure("PluginVersionIsSuperseded"))
    assertEquals("j3 has a plugin with the same id.", pluginFailure("PluginDeclaresConflictingId"))
    assertNull(pluginFailure("PluginIsMarkedDisabled"), "turned off by the user: no failure")
    assertEquals("j3 could not start it.", pluginFailure("PartOfDependencyCycle"))
    assertEquals("j3 could not start it.", pluginFailure(null))
  }

  @Test
  fun `the question before an install names the vendor as the plugin names itself, on one line`() {
    assertEquals("· vendor Vendor s.r.o.", installVendor("Vendor s.r.o."))
    assertEquals("· vendor A B", installVendor("A\nB"))
    assertTrue(installVendor("v".repeat(5_000)).length < 140)
  }

  @Test
  fun `j3's own part lists the plugins a person knows, not the platform's core or a part that names another product`() {
    val bundled = listOf(plugin("com.intellij", "IDEA CORE"), plugin("com.intellij.customization", "IntelliJ IDEA Customization"), plugin("Git4Idea", "Git"), plugin("j3", "j3"))
    assertEquals(listOf("Git", "j3"), shownBundled(bundled).map { it.name })
  }

  @Test
  fun `Codex on e9c22cebc6 - an archive is one plugin folder by a plain name, and not too many entries to read`() {
    assertEquals(ARCHIVE_ROOT, archiveProblem(listOf("./Tool/lib/tool.jar")))
    assertEquals(ARCHIVE_ROOT, archiveProblem(listOf("Tool/lib/a.jar", "Other/lib/b.jar")))
    assertEquals(ARCHIVE_ROOT, archiveProblem(listOf("Tool/./lib/a.jar")))
    assertNull(archiveProblem(listOf("Tool/", "Tool/lib/a.jar")))
    assertEquals(ARCHIVE_TOO_LARGE, archiveProblem(List(ARCHIVE_ENTRIES_MAX + 1) { "Tool/f$it" }))
    assertEquals("Nothing was installed: the archive does not hold one plugin folder.", ARCHIVE_ROOT)
  }

  @Test
  fun `Codex on e9c22cebc6 - what a plugin needs never names the platform's own modules`() {
    assertNull(needsLine(listOf("intellij.platform.execution.dashboard", "com.intellij.modules.lang"), emptyMap()))
    assertEquals("Needs: YAML", needsLine(listOf("intellij.platform.execution.dashboard", "org.jetbrains.plugins.yaml"), mapOf("org.jetbrains.plugins.yaml" to "YAML")))
  }

  @Test
  fun `Codex on e9c22cebc6 - the platform's plugin browser opens only with the marketplace switch on, whoever asks`() {
    assertTrue(!pluginBrowserAllowed(isPluginBrowser = true, marketplace = false))
    assertTrue(pluginBrowserAllowed(isPluginBrowser = true, marketplace = true))
    assertTrue(pluginBrowserAllowed(isPluginBrowser = false, marketplace = false))
  }

  @Test
  fun `Codex on 359966894b - a plugin jar is not held to one folder, a zip is`() {
    assertNull(archiveProblem(listOf("META-INF/plugin.xml", "com/example/Plugin.class"), zip = false))
    assertEquals(ARCHIVE_ROOT, archiveProblem(listOf("META-INF/plugin.xml", "com/example/Plugin.class")))
    assertEquals(ARCHIVE_OUTSIDE, archiveProblem(listOf("META-INF/plugin.xml", "../x.class"), zip = false))
  }

  @Test
  fun `Codex on 359966894b - every way to open a page by its object goes past j3's check of the plugin browser`() {
    // By name: the test's compile path does not have the platform's options API.
    val configurable = Class.forName("com.intellij.openapi.options.Configurable")
    val asked = Class.forName("com.intellij.openapi.options.ShowSettingsUtil").methods
      .filter { it.name == "editConfigurable" && it.parameterTypes.any { type -> configurable.isAssignableFrom(type) } }
      .map { it.parameterTypes.toList() }
    assertEquals(8, asked.size)
    val own = Class.forName("j3.settings.J3ShowSettingsUtil").declaredMethods.filter { it.name == "editConfigurable" }.map { it.parameterTypes.toList() }
    for (types in asked) assertTrue(types in own, types.joinToString { it.simpleName })
  }

  @Test
  fun `Codex on 9fca06e7d9 - a jar is what the installer copies, by its exact ending, and a zip has no backslash in a name`() {
    assertTrue(copiedAsJar("Tool.jar"))
    assertTrue(!copiedAsJar("Tool.JAR"))
    assertTrue(!copiedAsJar("Tool.zip"))
    assertEquals(ARCHIVE_ROOT, archiveProblem(listOf("Tool\\lib/plugin.jar")))
    assertNull(archiveProblem(listOf("Tool/lib/plugin.jar")))
  }

  @Test
  fun `Codex on d1ef9a5a62 - the plugin browser asked for by its class or as a page to select goes past j3's check too`() {
    val util = Class.forName("com.intellij.openapi.options.ShowSettingsUtil")
    val asked = util.methods.filter { it.name == "showSettingsDialog" && it.parameterTypes.size >= 2 && (it.parameterTypes[1] == Class::class.java || it.parameterTypes[1].name == "com.intellij.openapi.options.Configurable") }
      .map { it.parameterTypes.toList() }
    assertEquals(3, asked.size)
    val own = Class.forName("j3.settings.J3ShowSettingsUtil").declaredMethods.filter { it.name == "showSettingsDialog" }.map { it.parameterTypes.toList() }
    for (types in asked) assertTrue(types in own, types.joinToString { it.simpleName })
  }
}
