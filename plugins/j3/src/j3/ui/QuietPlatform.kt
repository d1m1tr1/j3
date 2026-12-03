package j3.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.ComponentManagerEx
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/*
 * Part 20: nothing leaves j3 without the user's action. What of the platform and of the bundled plugins would go
 * online by itself is turned off here, before a window opens.
 */

private val LOG = logger<NoNetworkAtStart>()

/**
 * The registry keys whose defaults j3 changes, each declared in j3's `plugin.xml` with `overrides="true"`: read
 * before any project opens. Python's list of packages (pypi.org, conda.anaconda.org, at each open of a project and
 * then every hour), the survey about the product and the one after an update, and the check for updates of a JDK.
 */
val QUIET_REGISTRY: Map<String, String> = linkedMapOf(
  "disable.python.cache.update" to "true",
  "csat.survey.enabled" to "false",
  "upgrade.feedback.survey.enabled" to "false",
  "jdk.updater" to "false",
)

/**
 * What j3 takes out of the platform by name, per extension point: the two activities behind the keys above, should
 * a key be set back; the GitHub plugin's question to the servers of saved accounts; and the download of a project's
 * Maven libraries as it opens, which j3 never builds with. The built-in server has a list of what stays instead
 * ([KEPT_ENDPOINTS]).
 */
val QUIET_EXTENSIONS: Map<String, Set<String>> = mapOf(
  "com.intellij.backgroundPostStartupActivity" to setOf(
    "com.jetbrains.python.packaging.management.PythonPackagesUpdater",
    "com.intellij.openapi.projectRoots.impl.jdkDownloader.JdkUpdaterStartup",
    // Asks the server of each GitHub Enterprise account the platform has saved what version it is, as a project opens.
    "org.jetbrains.plugins.github.pullrequest.GHServerVersionsCollector\$Initializer",
  ),
  "com.intellij.postStartupActivity" to setOf("com.intellij.jarRepository.RepositoryLibrarySynchronizer"),
)

/**
 * The extension points j3 empties, whoever adds to them: the surveys shown when the app is idle, each of which
 * sends its answers to JetBrains, and the recorders of usage statistics. Rebased took the second point out of the
 * platform: it is named here for the day a merge brings it back.
 */
val QUIET_POINTS: Set<String> = setOf("com.intellij.feedback.idleFeedbackSurvey", "com.intellij.statistic.eventLog.eventLoggerProvider")

/** Whether the extension [implementation] of [point] stays in j3 ([QUIET_EXTENSIONS], [QUIET_POINTS]). */
private const val SERVER_POINT = "com.intellij.httpRequestHandler"

/**
 * What still answers on the platform's built-in server (127.0.0.1 only): git's own helpers, which a git that j3 or
 * the user started calls back for a password, for the text of a rebase and for an SSH question. Each call names a
 * handler by a random id made for that one git command, and is refused without it. Every other answer is taken
 * out, whoever adds it: the page of the app's name and build, the start-up measurements, Toolbox, live reload, the
 * serving of a project's files, the sign-in callbacks of the GitHub and GitLab plugins (j3 signs in through `gh`),
 * the upload of the logs and the install of a plugin.
 */
val KEPT_ENDPOINTS: Set<String> = setOf(
  "git4idea.commands.GitAskPassExternalProcessRest", "git4idea.rebase.GitRebaseEditorExternalProcessRest",
  "com.intellij.externalProcessAuthHelper.NativeSshExternalProcessRest",
)

fun staysRegistered(point: String, implementation: String): Boolean =
  if (point == SERVER_POINT) implementation in KEPT_ENDPOINTS else point !in QUIET_POINTS && implementation !in QUIET_EXTENSIONS[point].orEmpty()

/** What [NoNetworkAtStart] took out in this run, by name. For a dev command. */
@Volatile internal var quietTaken: Set<String> = emptySet()

/**
 * Takes [QUIET_EXTENSIONS] and [QUIET_POINTS] out as the app starts, before a project opens: what is not registered
 * does not run. A point or a name that this build does not have is passed over.
 */
internal class NoNetworkAtStart : com.intellij.ide.ApplicationInitializedListener {
  override suspend fun execute() {
    val area = ApplicationManager.getApplication().extensionArea
    val taken = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    for (point in QUIET_EXTENSIONS.keys + QUIET_POINTS + SERVER_POINT) {
      try {
        if (!area.hasExtensionPoint(point)) continue
        area.getExtensionPoint<Any>(point).unregisterExtensions({ name, _ -> staysRegistered(point, name).also { stays -> if (!stays) taken += name } }, false)
      }
      catch (e: Exception) {
        LOG.warn("j3: $point was not cleared", e)
      }
    }
    quietTaken = taken
  }
}

const val GIT_SETTINGS: String = "git4idea.config.GitVcsSettings"
const val GIT_STRATEGY: String = "git4idea.config.GitIncomingRemoteCheckStrategy"
const val JSON_CATALOG_SETTINGS: String = "com.jetbrains.jsonSchema.JsonSchemaCatalogProjectConfiguration"

/** An extension point the JSON plugin's own module declares: its classes are found through it. */
const val JSON_POINT: String = "com.intellij.json.jsonSchemaEnabler"

/**
 * The platform's switch that j3 has off (PLATFORM_EDITS.md), by its class and its field: whether the GitHub and
 * GitLab plugins ask the host of a repository's remote what kind of server it is.
 */
val HOST_DISCOVERY_SWITCH: Pair<String, String> = "git4idea.remote.hosting.GitAsyncExtensionsKt" to "J3_DISCOVERS_HOSTING_SERVERS"

private const val GIT_POINT = "Git4Idea.gitFetchHandler"

/** That switch as the running app has it; null where git's module is not found. */
internal fun hostDiscoveryOf(): Boolean? = try {
  // As git's own module loads it: found through an extension point that module declares.
  val area = ApplicationManager.getApplication().extensionArea
  val loader = if (!area.hasExtensionPoint(GIT_POINT)) null
  else (area.getExtensionPoint<Any>(GIT_POINT) as com.intellij.openapi.extensions.impl.ExtensionPointImpl<Any>).getPluginDescriptor().pluginClassLoader
  loader?.loadClass(HOST_DISCOVERY_SWITCH.first)?.getField(HOST_DISCOVERY_SWITCH.second)?.get(null) as? Boolean
}
catch (_: Throwable) {
  null
}

/**
 * How git looks for incoming commits in a window, for j3's setting `Fetch from remotes in the background`: `FETCH`
 * (the platform fetches every remote, every 20 minutes) when it is [on], else `NONE`: nothing asks a remote by itself.
 */
fun fetchStrategy(on: Boolean): String = if (on) "FETCH" else "NONE"

/** A service of [project] by the name of its class: of a plugin whose classes j3 is not compiled with. Null when the plugin is not there. */
private fun serviceNamed(project: Project, name: String): Any? = (project as? ComponentManagerEx)?.getServiceByClassName<Any>(name)

/** Git's way of looking for incoming commits in [project] now; null without git. */
internal fun fetchStrategyOf(project: Project): String? = try {
  serviceNamed(project, GIT_SETTINGS)?.let { settings -> (settings.javaClass.getMethod("getIncomingCommitsCheckStrategy").invoke(settings) as? Enum<*>)?.name }
}
catch (_: Exception) {
  null
}

/** Sets git's way of looking for incoming commits in [project] by j3's setting ([fetchStrategy]). The platform's own schedule follows it at once. */
internal fun applyBackgroundFetch(project: Project, on: Boolean) {
  if (project.isDisposed || project.isDefault) return
  val settings = serviceNamed(project, GIT_SETTINGS) ?: return
  val wanted = fetchStrategy(on)
  if ((settings.javaClass.getMethod("getIncomingCommitsCheckStrategy").invoke(settings) as? Enum<*>)?.name == wanted) return
  val type = settings.javaClass.classLoader.loadClass(GIT_STRATEGY)
  settings.javaClass.getMethod("setIncomingCommitsCheckStrategy", type).invoke(settings, type.enumConstants.first { (it as Enum<*>).name == wanted })
}

/**
 * The JSON plugin's settings of [project]; null without the plugin. The service is one the platform knows by its
 * class only, and j3 is not compiled with the plugin: the class is loaded as the plugin's module loads it, found
 * through an extension point that module declares ([JSON_POINT]).
 */
private fun jsonSettings(project: Project): Any? {
  val area = ApplicationManager.getApplication().extensionArea
  if (!area.hasExtensionPoint(JSON_POINT)) return null
  val loader = (area.getExtensionPoint<Any>(JSON_POINT) as com.intellij.openapi.extensions.impl.ExtensionPointImpl<Any>).getPluginDescriptor().pluginClassLoader ?: return null
  return project.getService(Class.forName(JSON_CATALOG_SETTINGS, true, loader))
}

/** Whether the JSON plugin may fetch schemas for [project] (the catalogue of schemastore.org, and the schemas it names); null without the plugin. */
internal fun jsonRemoteOf(project: Project): Boolean? = try {
  jsonSettings(project)?.let { settings -> settings.javaClass.getMethod("isRemoteActivityEnabled").invoke(settings) as? Boolean }
}
catch (_: Exception) {
  null
}

/**
 * The JSON plugin fetches no schema for [project]: not the catalogue of schemastore.org, and not a schema a file
 * names by an address. The schemas the plugins bring stay, and so does the catalogue switch as it is.
 */
internal fun jsonRemoteOff(project: Project) {
  if (project.isDisposed || project.isDefault) return
  val settings = jsonSettings(project) ?: return
  val type = settings.javaClass
  if (type.getMethod("isRemoteActivityEnabled").invoke(settings) != true) return
  val catalog = type.getMethod("isCatalogEnabled").invoke(settings) == true
  val flag = Boolean::class.javaPrimitiveType
  type.getMethod("setState", flag, flag, flag).invoke(settings, catalog, false, false)
}

/** Both for [project], each on its own: one that fails does not keep the other from being done. */
internal fun quietProject(project: Project) {
  try {
    jsonRemoteOff(project)
  }
  catch (e: Exception) {
    LOG.warn("j3: the JSON plugin's fetching of schemas was not turned off", e)
  }
  try {
    applyBackgroundFetch(project, j3.settings.J3SettingsService.getInstance().values.value.gitBackgroundFetch)
  }
  catch (e: Exception) {
    LOG.warn("j3: git's background fetch was not set", e)
  }
}

/**
 * Every project that opens, a workspace's window or not, as early as the platform tells of it: before its startup
 * activities, and so before git or a JSON file is looked at. What is set is kept with the project, so a window that
 * opens again has it from its first moment.
 */
internal class QuietProjectOpened : com.intellij.openapi.project.ProjectManagerListener {
  @Suppress("OVERRIDE_DEPRECATION", "removal")
  override fun projectOpened(project: Project) {
    quietProject(project)
  }
}

/** The same once more among the startup activities, should the platform stop telling of an opened project the other way; and the setting is followed from here on. */
internal class QuietProject : com.intellij.openapi.startup.ProjectActivity {
  override suspend fun execute(project: Project) {
    quietProject(project)
    service<BackgroundFetchFollow>()
  }
}

/** j3's setting `Fetch from remotes in the background`, put on every open window when it changes and when the settings file was read. */
@Service(Service.Level.APP)
internal class BackgroundFetchFollow(scope: CoroutineScope) {
  init {
    scope.launch {
      j3.settings.J3SettingsService.getInstance().values.map { it.gitBackgroundFetch }.distinctUntilChanged().collect { on ->
        for (project in ProjectManager.getInstance().openProjects) {
          try {
            applyBackgroundFetch(project, on)
          }
          catch (e: Exception) {
            LOG.warn("j3: git's background fetch was not set", e)
          }
        }
      }
    }
  }
}

/**
 * For the dev command `net-watch`: what of this file holds in the running app. The registry keys that do not have
 * j3's value, the names that were to be taken out and were not found, what still answers on the built-in server,
 * whether the JSON plugin may fetch, and how git looks for incoming commits in [project].
 */
internal fun quietNotes(project: Project): List<String> {
  val wrong = QUIET_REGISTRY.filter { (key, value) -> runCatching { com.intellij.openapi.util.registry.Registry.stringValue(key) }.getOrNull() != value }.keys
  val area = ApplicationManager.getApplication().extensionArea
  val left = (QUIET_EXTENSIONS.keys + QUIET_POINTS + SERVER_POINT).filter { area.hasExtensionPoint(it) }.flatMap { point ->
    val names = ArrayList<String>()
    // Asked without making an extension: the names only.
    (area.getExtensionPoint<Any>(point) as com.intellij.openapi.extensions.impl.ExtensionPointImpl<Any>).sortedAdapters.forEach { names += it.assignableToClassName }
    names.filter { !staysRegistered(point, it) }
  }
  val missing = QUIET_EXTENSIONS.values.flatten().filter { it !in quietTaken }.map { it.substringAfterLast('.') }
  val server = if (!area.hasExtensionPoint(SERVER_POINT)) emptyList()
  else (area.getExtensionPoint<Any>(SERVER_POINT) as com.intellij.openapi.extensions.impl.ExtensionPointImpl<Any>).sortedAdapters.map { it.assignableToClassName.substringAfterLast('.') }
  val python = com.intellij.openapi.application.PathManager.getSystemDir().resolve("python_packages").resolve("packages_v3.txt")
  val started = ApplicationManager.getApplication().startTime
  val pythonWritten = runCatching { java.nio.file.Files.getLastModifiedTime(python).toMillis() >= started }.getOrDefault(false)
  return listOf(
    "registryWrong=$wrong", "taken=${quietTaken.size}", "notFound=$missing", "left=$left", "recorderPoint=${area.hasExtensionPoint("com.intellij.statistic.eventLog.eventLoggerProvider")}",
    "pythonListWritten=$pythonWritten", "jsonRemote=${jsonRemoteOf(project)}", "gitFetch=${fetchStrategyOf(project)}", "hostDiscovery=${hostDiscoveryOf()}", "server=$server",
  )
}
