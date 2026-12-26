package j3.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Part 20: what of the platform would go online by itself is off, and stays off. */
class QuietPlatformTest {
  private val plugin: String by lazy {
    javaClass.classLoader.getResources("META-INF/plugin.xml").asSequence().map { it.readText() }.first { "<id>j3</id>" in it }
  }

  /** A descriptor of the platform or of a bundled plugin, when this test runs with it; its comments taken out. */
  private fun descriptor(name: String): String? =
    javaClass.classLoader.getResource(name)?.readText()?.replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")

  @Test
  fun `the registry keys of what asks a server by itself have j3's values as their defaults`() {
    assertEquals("true", QUIET_REGISTRY["disable.python.cache.update"])
    assertEquals("false", QUIET_REGISTRY["csat.survey.enabled"])
    assertEquals("false", QUIET_REGISTRY["jdk.updater"])
    assertEquals("false", QUIET_REGISTRY["upgrade.feedback.survey.enabled"])
    assertEquals("false", QUIET_REGISTRY["ide.check.windows.defender.rules"])
    // Each is declared in j3's own descriptor, over the platform's: read before any project opens.
    for ((key, value) in QUIET_REGISTRY) {
      assertTrue(Regex("""<registryKey key="${Regex.escape(key)}" defaultValue="$value" overrides="true"\s+description="[^"]+"/>""").containsMatchIn(plugin), key)
    }
    assertEquals(QUIET_REGISTRY.size, Regex("<registryKey ").findAll(plugin).count())
  }

  @Test
  fun `the platform's parts that go online by themselves are taken out as the app starts`() {
    assertTrue("""<applicationInitializedListener implementation="j3.ui.NoNetworkAtStart"/>""" in plugin)
    // The list of Python packages (pypi.org, conda.anaconda.org), the JDK updates, the download of Maven libraries.
    assertFalse(staysRegistered("com.intellij.backgroundPostStartupActivity", "com.jetbrains.python.packaging.management.PythonPackagesUpdater"))
    assertFalse(staysRegistered("com.intellij.backgroundPostStartupActivity", "com.intellij.openapi.projectRoots.impl.jdkDownloader.JdkUpdaterStartup"))
    assertFalse(staysRegistered("com.intellij.postStartupActivity", "com.intellij.jarRepository.RepositoryLibrarySynchronizer"))
    // The Kotlin plugin's download of a compiler for a project whose libraries name the bundled one.
    assertFalse(staysRegistered("com.intellij.postStartupActivity", "org.jetbrains.kotlin.idea.macros.KotlinBundledUsageDetector\$MyStartupActivity"))
    // The GitHub plugin's question to the server of each saved Enterprise account, as a project opens.
    assertFalse(staysRegistered("com.intellij.backgroundPostStartupActivity", "org.jetbrains.plugins.github.pullrequest.GHServerVersionsCollector\$Initializer"))
    // The built-in server answers git's own helpers and nothing else: every other answer is taken out, whoever adds it.
    val server = "com.intellij.httpRequestHandler"
    assertEquals(
      setOf("git4idea.commands.GitAskPassExternalProcessRest", "git4idea.rebase.GitRebaseEditorExternalProcessRest", "com.intellij.externalProcessAuthHelper.NativeSshExternalProcessRest"),
      KEPT_ENDPOINTS,
    )
    for (kept in KEPT_ENDPOINTS) assertTrue(staysRegistered(server, kept), kept)
    for (gone in listOf(
      "org.jetbrains.ide.UploadLogsService", "org.jetbrains.ide.InstallPluginService", "org.jetbrains.ide.AboutHttpService", "org.jetbrains.ide.StartUpMeasurementService",
      "org.jetbrains.ide.ToolboxRestService", "org.jetbrains.builtInWebServer.liveReload.WebServerPageConnectionService\$WebServerPageRequestHandler",
      "org.jetbrains.plugins.gitlab.authentication.GitLabOAuthService\$GitLabOAuthCallbackHandler", "org.jetbrains.plugins.github.authentication.GHOAuthCallbackHandler",
      "org.jetbrains.builtInWebServer.BuiltInWebServer", "any.plugin.NewEndpoint",
    )) assertFalse(staysRegistered(server, gone), gone)
    // The helpers are still declared under those names where this test runs with their descriptors.
    descriptor("intellij.platform.externalProcessAuthHelper.xml")?.let { assertTrue("com.intellij.externalProcessAuthHelper.NativeSshExternalProcessRest" in it) }
    descriptor("intellij.vcs.git.backend.xml")?.let { git -> for (kept in KEPT_ENDPOINTS.filter { it.startsWith("git4idea.") }) assertTrue(kept in git, kept) }
    assertTrue(staysRegistered("com.intellij.postStartupActivity", "j3.J3Startup"))
    // Every survey and every recorder of statistics, whoever brings it.
    assertFalse(staysRegistered("com.intellij.feedback.idleFeedbackSurvey", "com.intellij.platform.feedback.csat.CsatFeedbackSurvey"))
    assertFalse(staysRegistered("com.intellij.feedback.idleFeedbackSurvey", "any.plugin.NewSurvey"))
    assertFalse(staysRegistered("com.intellij.statistic.eventLog.eventLoggerProvider", "com.intellij.platform.ml.impl.logs.MLEventLoggerProvider"))
    assertFalse(staysRegistered("com.intellij.statistic.eventLog.eventLoggerProvider", "any.plugin.NewRecorder"))
  }

  @Test
  fun `each part that is taken out is still declared under that name by the platform this j3 is built on`() {
    // A descriptor that is not on this test's path is not asked; the platform's own are.
    val where = mapOf(
      "com.jetbrains.python.packaging.management.PythonPackagesUpdater" to "intellij.python.community.impl.xml",
      "com.intellij.openapi.projectRoots.impl.jdkDownloader.JdkUpdaterStartup" to "intellij.platform.lang.impl.backend.xml",
      "com.intellij.jarRepository.RepositoryLibrarySynchronizer" to "META-INF/JavaPlugin.xml",
      "org.jetbrains.kotlin.idea.macros.KotlinBundledUsageDetector\$MyStartupActivity" to "intellij.kotlin.base.projectStructure.xml",
      "org.jetbrains.plugins.github.pullrequest.GHServerVersionsCollector\$Initializer" to "intellij.vcs.github.xml",
    )
    assertEquals(QUIET_EXTENSIONS.values.flatten().toSet(), where.keys)
    var asked = 0
    for ((name, file) in where) {
      val text = descriptor(file) ?: continue
      asked++
      assertTrue(name in text, "$name is not in $file any more: what j3 takes out has another name now")
    }
    assertTrue(asked >= 1, "the platform's own descriptor is on this test's path")
  }

  @Test
  fun `the platform has no recorder of statistics and no job that sends them`() {
    val statistics = descriptor("intellij.platform.statistics.xml")
    assertNotNull(statistics)
    statistics!!
    assertFalse("StatisticsJobsScheduler" in statistics)
    assertFalse("StatisticsStateCollectorsScheduler" in statistics)
    assertFalse("""qualifiedName="com.intellij.statistic.eventLog.eventLoggerProvider"""" in statistics)
    // The platform says that statistics are off, with no property set (#17). So j3 sets none as the app starts.
    assertFalse("NoStatisticsAtStart" in plugin)
    // The platform's own answer, asked by name: its module is no part of what j3 is compiled with. It must be there.
    val assistant = Class.forName("com.intellij.internal.statistic.utils.StatisticsUploadAssistant")
    assertEquals(true, assistant.getMethod("isDisableCollectStatistics").invoke(null))
  }

  @Test
  fun `no schema is fetched and no remote is fetched in a window before the user's own settings say so`() {
    assertTrue("""<postStartupActivity implementation="j3.ui.QuietProject"/>""" in plugin)
    assertTrue("""<listener class="j3.ui.QuietProjectOpened" topic="com.intellij.openapi.project.ProjectManagerListener"/>""" in plugin)
    assertEquals("NONE", fetchStrategy(false))
    assertEquals("FETCH", fetchStrategy(true))
    assertEquals(false, j3.settings.SettingsValues().gitBackgroundFetch)
    // Git's settings of a window are asked by name: their module is no part of what j3 is compiled with.
    assertEquals("git4idea.config.GitVcsSettings", GIT_SETTINGS)
    // Where this test runs with git's own module, the names are checked against it; the dev command `net-watch` says what a running app has.
    descriptor("intellij.vcs.git.shared.xml")?.let { git -> assertTrue("""<projectService serviceImplementation="$GIT_SETTINGS"""" in git) }
    runCatching { Class.forName(GIT_SETTINGS) }.getOrNull()?.let { git ->
      val strategy = Class.forName(GIT_STRATEGY)
      assertEquals(strategy, git.getMethod("getIncomingCommitsCheckStrategy").returnType)
      assertNotNull(git.getMethod("setIncomingCommitsCheckStrategy", strategy))
      assertEquals(setOf("FETCH", "LS_REMOTE", "NONE"), strategy.enumConstants.map { (it as Enum<*>).name }.toSet())
    }
    // The same for the JSON plugin's settings of a window.
    assertEquals("com.jetbrains.jsonSchema.JsonSchemaCatalogProjectConfiguration", JSON_CATALOG_SETTINGS)
    descriptor("intellij.json.backend.xml")?.let { json ->
      assertTrue("""<projectSettings service="$JSON_CATALOG_SETTINGS"/>""" in json)
      assertTrue("""qualifiedName="$JSON_POINT"""" in json)
    }
    runCatching { Class.forName(JSON_CATALOG_SETTINGS) }.getOrNull()?.let { json ->
      for (asked in listOf("isRemoteActivityEnabled", "isCatalogEnabled", "isPreferRemoteSchemas")) assertEquals(Boolean::class.javaPrimitiveType, json.getMethod(asked).returnType, asked)
      assertNotNull(json.getMethod("setState", Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType))
    }
  }

  @Test
  fun `no host is asked whether it is a GitHub or a GitLab server because a repository has a remote there`() {
    // The platform's switch (PLATFORM_EDITS.md): the GitHub and GitLab plugins find servers through this one function
    // of git's own module. This suite runs without that module, so the switch is read here only where it is there;
    // what keeps it off is the dev command `net-watch`, which gives the dev repository a remote on a host that does
    // not exist and names every host that was asked, and says the switch as the running app has it.
    assertEquals("git4idea.remote.hosting.GitAsyncExtensionsKt" to "J3_DISCOVERS_HOSTING_SERVERS", HOST_DISCOVERY_SWITCH)
    runCatching { Class.forName(HOST_DISCOVERY_SWITCH.first) }.getOrNull()?.let { assertEquals(false, it.getField(HOST_DISCOVERY_SWITCH.second).get(null)) }
    assertEquals("net-watch.j3.invalid", java.net.URI(j3.dev.NET_WATCH_REMOTE_URL).host)
  }

  @Test
  fun `an error at the start is not sent to JetBrains - its window has no Report`() {
    val field = Class.forName("com.intellij.platform.ide.bootstrap.StartupErrorReporter").getDeclaredField("J3_REPORTS_TO_JETBRAINS")
    field.isAccessible = true
    assertEquals(false, field.get(null))
  }

  @Test
  fun `the built-in server takes no binary call, and listens on this machine only whatever a saved setting says`() {
    // No helper of git speaks the binary protocol: the list of what stays is empty.
    assertEquals(emptySet<String>(), KEPT_BINARY_ENDPOINTS)
    assertFalse(staysRegistered("org.jetbrains.binaryRequestHandler", "org.jetbrains.io.jsonRpc.socket.RpcBinaryRequestHandler"))
    assertFalse(staysRegistered("org.jetbrains.binaryRequestHandler", "any.plugin.NewBinary"))
    descriptor("intellij.platform.builtInServer.impl.xml")?.let { assertTrue("""qualifiedName="org.jetbrains.binaryRequestHandler"""" in it) }
    // The platform's switch (PLATFORM_EDITS.md): a listener on a port of its own is on 127.0.0.1 too.
    assertEquals(true, Class.forName("org.jetbrains.io.SubServerKt").getField("J3_SERVER_LOOPBACK_ONLY").get(null))
    // And the saved setting itself is put back as the app starts.
    assertEquals("org.jetbrains.builtInWebServer.BuiltInServerOptions" to "builtInServerAvailableExternally", SERVER_EXTERNAL_SETTING)
    runCatching { Class.forName(SERVER_EXTERNAL_SETTING.first) }.getOrNull()?.let { assertEquals(Boolean::class.javaPrimitiveType, it.getField(SERVER_EXTERNAL_SETTING.second).type) }
  }

  @Test
  fun `the GitHub and GitLab plugins have no way in - j3 signs in through gh only`() {
    assertEquals(listOf("org.jetbrains.plugins.github", "org.jetbrains.plugins.gitlab"), HOSTING_PLUGINS)
    // Their windows, their tabs of the clone dialog, their sign-in for git's password question, their share actions,
    // what they add to a push notice and to the branch widget, and their lists of repositories: each can open a sign-in.
    assertEquals(
      setOf(
        "com.intellij.toolWindow", "com.intellij.openapi.vcs.ui.cloneDialog.VcsCloneDialogExtension", "com.intellij.openapi.vcs.changes.ui.shareProjectAction",
        "Git4Idea.GitHttpAuthDataProvider", "Git4Idea.gitRepositoryHostingService", "Git4Idea.gitPushNotificationCustomizer",
        "Git4Idea.gitCurrentBranchPresenter", "Git4Idea.gitBranchReviewPresenter",
      ),
      HOSTING_POINTS,
    )
    for (point in HOSTING_POINTS) for (plugin in HOSTING_PLUGINS) assertFalse(hostingStays(point, plugin), "$point $plugin")
    assertTrue(hostingStays("com.intellij.toolWindow", "j3"))
    assertTrue(hostingStays("Git4Idea.GitHttpAuthDataProvider", "Git4Idea"))
    assertTrue(hostingStays("com.intellij.fileIconProvider", "org.jetbrains.plugins.github"))
    // Of their actions only the ones that open or copy a link stay: they ask for no account.
    assertEquals(setOf("Github.Open.In.Browser", "GitHub.Copy.Link", "GitLab.Open.In.Browser", "GitLab.Copy.Link"), KEPT_HOSTING_ACTIONS)
    for (file in listOf("intellij.vcs.github.xml", "intellij.vcs.gitlab.backend.xml")) descriptor(file)?.let { text ->
      for (id in KEPT_HOSTING_ACTIONS.filter { it.startsWith(if ("github" in file) "Git" else "GitLab") && (("github" in file) != it.startsWith("GitLab")) }) assertTrue("id=\"$id\"" in text, id)
    }
  }

  @Test
  fun `a Kotlin script that opens is not processed - nothing looks for the libraries it names`() {
    assertEquals("org.jetbrains.kotlin.kotlinScriptFilter", KOTLIN_SCRIPT_POINT)
    assertEquals("org.jetbrains.kotlin.idea.core.script.configurations.KotlinScriptProcessingFilter", KOTLIN_SCRIPT_FILTER)
    descriptor("intellij.kotlin.base.scripting.xml")?.let { assertTrue("""qualifiedName="$KOTLIN_SCRIPT_POINT"""" in it && KOTLIN_SCRIPT_FILTER in it) }
    // The answer j3 gives for every file, as the plugin's own interface asks it.
    val asked = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Asked::class.java), NoScripts) as Asked
    assertEquals(false, asked.shouldProcessScript("build.gradle.kts"))
    assertEquals(asked, asked)
    assertTrue(asked.toString().isNotEmpty() && asked.hashCode() == asked.hashCode())
    // The dev command opens such a script, with a library on a host that does not exist.
    assertTrue(j3.dev.NET_WATCH_FILES.any { (name, text) -> name.endsWith(".main.kts") && "@file:DependsOn(" in text && "kts-watch.j3.invalid" in text })
  }

  /** Stands for the plugin's interface here: one question with one argument. */
  interface Asked {
    fun shouldProcessScript(file: String): Boolean
  }

  @Test
  fun `issue 18 - Check for Updates is j3's own action, under the id that the app menu, Help and the welcome window call`() {
    assertEquals(setOf("CheckForUpdate"), J3_REPLACED_ACTIONS.keys)
    assertEquals(J3_REPLACED_CLASSES.getValue("CheckForUpdate"), J3_REPLACED_ACTIONS.getValue("CheckForUpdate")().javaClass.name)
    // The platform still declares it under that id where this test runs with its descriptor.
    descriptor("intellij.platform.ide.impl.actions.xml")?.let { assertTrue("id=\"CheckForUpdate\"" in it) }
  }
}
