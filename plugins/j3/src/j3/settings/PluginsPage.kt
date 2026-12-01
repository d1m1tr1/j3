package j3.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.ide.plugins.moduleDependencies
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.project.Project
import j3.ui.J3Palette
import j3.ui.Shade
import j3.ui.shadeColor
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.jewel.ui.component.Text
import java.nio.file.Path
import javax.swing.JComponent

private val LOG = logger<J3PluginsConfigurable>()

/** The ground of the strip that asks for a restart (board `Plugins`: `#26282B`). */
private val STRIP_GROUND = Shade(0xF2F3F5, 0x26282B)

/** The plugins the user installed or removed in this run: they change at the next start, and the page says so until then. */
@Service(Service.Level.APP)
internal class PluginChanges {
  val installing = MutableStateFlow<List<PluginFacts>>(emptyList())
  val removing = MutableStateFlow<Set<String>>(emptySet())

  companion object {
    fun getInstance(): PluginChanges = service()
  }
}

/** What the platform says of the plugins, as the page needs it. Reads nothing from the network. */
internal object PlatformPlugins {
  /** The ids a descriptor requires: its plugins and the modules of its own required parts that it does not bring. */
  fun requires(descriptor: IdeaPluginDescriptor): List<String> {
    val out = ArrayList<String>()
    for (dependency in descriptor.dependencies) if (!dependency.isOptional) out += dependency.pluginId.idString
    val main = descriptor.moduleDependencies
    out += main.pluginIds
    out += main.moduleIds
    val content = (descriptor as? com.intellij.ide.plugins.PluginMainDescriptor)?.contentModules.orEmpty()
    val own = content.map { it.moduleId.name }.toSet()
    for (module in content) {
      if (!module.moduleLoadingRule.required) continue
      out += module.moduleDependencies.plugins.map { it.idString }
      out += module.moduleDependencies.modules.map { it.name }.filter { it !in own }
    }
    return out.distinct()
  }

  fun facts(descriptor: IdeaPluginDescriptor, failure: String? = null): PluginFacts = PluginFacts(
    descriptor.pluginId.idString, descriptor.name.orEmpty(), descriptor.version.orEmpty(), descriptor.vendor.orEmpty(),
    descriptor.sinceBuild, descriptor.untilBuild, requires(descriptor), failure,
  )

  /** What j3 is built on: its build, the modules it has and the plugins it brings, with their other names. */
  fun platform(): PlatformFacts {
    val set = PluginManagerCore.getPluginSet()
    val modules = HashSet<String>()
    val plugins = HashSet<String>()
    for (module in set.getEnabledModules()) {
      (module as? com.intellij.ide.plugins.ContentModuleDescriptor)?.let { modules += it.moduleId.name }
      module.pluginAliases.forEach { modules += it.idString }
    }
    for (plugin in set.enabledPlugins) {
      plugins += plugin.pluginId.idString
      plugin.pluginAliases.forEach { modules += it.idString }
    }
    return PlatformFacts(com.intellij.openapi.application.ApplicationInfo.getInstance().build.asStringWithoutProductCode(), modules, plugins)
  }

  /** Why an added plugin did not start, in j3's words; null when it started or the user turned it off. */
  private fun failure(descriptor: IdeaPluginDescriptor, loaded: Set<String>): String? {
    val id = descriptor.pluginId.idString
    if (id in loaded || PluginManagerCore.isDisabled(descriptor.pluginId)) return null
    val set = PluginManagerCore.getPluginSet()
    val reason = runCatching { set.resolvedPluginSet.getExclusionReason(descriptor as com.intellij.ide.plugins.IdeaPluginDescriptorImpl) }.getOrNull()
                 ?: set.excludedFromCandidateSubset[descriptor]
    return pluginFailure(reason?.javaClass?.simpleName)
  }

  fun bundled(): List<PluginFacts> = shownBundled(PluginManagerCore.getPluginSet().enabledPlugins.filter { it.isBundled }.map { facts(it) })

  fun loaded(): Set<String> = PluginManagerCore.getPluginSet().enabledPlugins.map { it.pluginId.idString }.toSet()

  fun added(): List<PluginFacts> {
    val loaded = loaded()
    return PluginManagerCore.getPluginSet().allPlugins.filter { !it.isBundled }.map { facts(it, failure(it, loaded)) }
  }

  fun disabled(): Set<String> = added().map { it.id }.filter { PluginManagerCore.isDisabled(com.intellij.openapi.extensions.PluginId.getId(it)) }.toSet()

  /** The names of the plugins j3 has, by id: what a plugin needs is said by them. */
  fun names(): Map<String, String> = PluginManagerCore.getPluginSet().enabledPlugins.associate { it.pluginId.idString to it.name.orEmpty() }

  fun descriptor(id: String): IdeaPluginDescriptor? = PluginManagerCore.getPluginSet().allPlugins.firstOrNull { it.pluginId.idString == id }
}

/** A button of the page as the board draws it: a thin outline, corners of 6, 2 by 10 around its words; [accent] filled. */
@Composable
private fun PageButton(words: String, accent: Boolean = false, enabled: Boolean = true, press: () -> Unit) {
  val shape = RoundedCornerShape(6.dp)
  val ground = if (accent) Modifier.background(shadeColor(J3Palette.accent), shape) else Modifier.border(1.dp, shadeColor(J3Palette.strongLine), shape)
  Text(
    words, color = shadeColor(if (!enabled) J3Palette.disabledText else if (accent) J3Palette.onAccent else J3Palette.text), maxLines = 1, softWrap = false,
    modifier = Modifier.clip(shape).then(ground).clickable(enabled = enabled, role = Role.Button, onClick = press).padding(horizontal = 10.dp, vertical = 2.dp),
  )
}

/** The switch of the board: 28 by 16, the knob of 12 at the right and the ground in the accent when on. */
@Composable
internal fun PageSwitch(on: Boolean, label: String, enabled: Boolean = true, flip: () -> Unit) {
  val shape = RoundedCornerShape(8.dp)
  Box(
    Modifier.size(28.dp, 16.dp).clip(shape).background(shadeColor(if (on) J3Palette.accent else J3Palette.strongLine), shape)
      .clickable(enabled = enabled, role = Role.Switch, onClick = flip)
      .semantics { contentDescription = label; stateDescription = if (on) "On" else "Off" },
  ) {
    Box(Modifier.offset(x = if (on) 14.dp else 2.dp, y = 2.dp).size(12.dp).background(shadeColor(if (on) J3Palette.onAccent else J3Palette.text), RoundedCornerShape(6.dp)))
  }
}

/** For the dev command that draws the page: shown scrolled to its end, where the marketplace switch is. */
internal object PluginsPageDev {
  @Volatile var atEnd: Boolean = false
}

/** What the page can do. */
internal class PluginsPageActions(
  val install: () -> Unit, val flip: (PluginRow) -> Unit, val remove: (PluginRow) -> Unit, val why: (PluginRow) -> Unit,
  val restart: () -> Unit, val marketplace: () -> Unit, val browse: () -> Unit,
)

@Composable
private fun PluginRowView(row: PluginRow, editable: Boolean, actions: PluginsPageActions) {
  val line = shadeColor(J3Palette.hover)
  Column {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f)) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
          Text(row.name, color = shadeColor(if (row.added) J3Palette.text else J3Palette.dim), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
          if (row.added && row.version.isNotEmpty()) Text(row.version, color = shadeColor(J3Palette.dim), maxLines = 1, softWrap = false)
        }
        // The vendor as the plugin names itself: the plugin's own words, not j3's.
        val under = if (row.added) row.vendor else row.version
        if (under.isNotEmpty()) Text(under, color = shadeColor(J3Palette.dim), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
      when {
        !row.added -> row.note?.let { Text(it, color = shadeColor(J3Palette.disabledText), fontSize = 12.sp, maxLines = 1, softWrap = false) }
        row.pending -> row.note?.let { Text(it, color = shadeColor(J3Palette.dim), fontSize = 12.sp, maxLines = 1, softWrap = false) }
        row.why != null -> {
          Text(row.note.orEmpty(), color = shadeColor(J3Palette.warnMark), fontSize = 12.sp, maxLines = 1, softWrap = false)
          PageButton("Why?") { actions.why(row) }
        }
        row.note == "off: j3 has its own" -> Text(row.note, color = shadeColor(J3Palette.warnMark), fontSize = 12.sp, maxLines = 1, softWrap = false)
        else -> PageSwitch(row.on, "${row.name} on", enabled = editable) { actions.flip(row) }
      }
      if (row.added && !row.pending) PageButton("Remove") { actions.remove(row) }
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(line))
  }
}

/**
 * Settings › Plugins as the board `Plugins` draws it: in one frame the head with `Install from disk…`, the plugins
 * the user added, j3's own, and while a change waits for one, the strip that asks for a restart; under the frame the
 * marketplace switch with its sentence. The page's title is the window's.
 */
@Composable
internal fun PluginsPageContent(
  rows: List<PluginRow>, pending: Boolean, marketplace: Boolean, marketplaceStored: Boolean, actions: PluginsPageActions,
  editable: Boolean = true, measured: (Int) -> Unit = {},
) {
  val frameLine = shadeColor(J3Palette.line)
  val density = androidx.compose.ui.platform.LocalDensity.current.density
  val scroll = rememberScrollState()
  if (PluginsPageDev.atEnd) androidx.compose.runtime.LaunchedEffect(scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
  Column(
    Modifier.fillMaxWidth().verticalScroll(scroll).onSizeChanged { measured(kotlin.math.ceil(it.height / density).toInt()) }.padding(bottom = 4.dp),
    verticalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    val frame = RoundedCornerShape(8.dp)
    Column(Modifier.fillMaxWidth().clip(frame).border(1.dp, frameLine, frame)) {
      Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Plugins", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        PageButton(PLUGINS_INSTALL, enabled = editable) { actions.install() }
      }
      Box(Modifier.fillMaxWidth().height(1.dp).background(frameLine))
      for ((head, count) in pluginSections(rows)) {
        Text(head, color = shadeColor(J3Palette.dim), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 2.dp))
        val part = rows.filter { it.added == (head == PLUGINS_ADDED) }
        for (row in part.take(count)) PluginRowView(row, editable, actions)
      }
      if (pending) {
        Row(Modifier.fillMaxWidth().background(shadeColor(STRIP_GROUND)).padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
          Text(PLUGINS_RESTART_NOTE, color = shadeColor(J3Palette.dim), modifier = Modifier.weight(1f))
          PageButton(PLUGINS_RESTART, accent = true) { actions.restart() }
        }
      }
    }
    Row(
      Modifier.fillMaxWidth().clip(frame).border(1.dp, frameLine, frame).padding(horizontal = 12.dp, vertical = 10.dp),
      horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top,
    ) {
      PageSwitch(marketplace, MARKETPLACE_SWITCH, enabled = editable) { actions.marketplace() }
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(MARKETPLACE_SWITCH)
        Text(MARKETPLACE_NOTE, color = shadeColor(J3Palette.dim), fontSize = 12.sp)
        // Only with the switch stored on: a switch that is only held asks nobody yet.
        if (marketplaceStored) Row { PageButton(MARKETPLACE_BROWSE) { actions.browse() } }
      }
    }
  }
}

/** What the page holds until it is applied: the added plugins that are off, and the marketplace switch. */
internal data class PluginsEdited(val disabled: Set<String>, val marketplace: Boolean)

/**
 * The page "Plugins". The switches of the added plugins and the marketplace switch wait for Apply; what is no
 * setting acts at once: Install from disk…, Remove, Restart j3. j3 asks no plugin server here: the platform's own
 * plugin browser is opened only by a press, and only with the marketplace switch stored on.
 */
internal class J3PluginsConfigurable(private val project: Project? = null) : SearchableConfigurable, com.intellij.openapi.options.Configurable.NoScroll {
  private val service = J3SettingsService.getInstance()
  private val changes = PluginChanges.getInstance()
  private val model = PageModel({ PluginsEdited(PlatformPlugins.disabled(), service.values.value.pluginMarketplace) }, { service.isLoaded }) { held ->
    val added = PlatformPlugins.added().map { it.id }.toSet()
    // The list of plugins that are off is a file: written off the UI thread.
    offUiThread("Saving which plugins are on") {
      for (id in added) {
        val plugin = com.intellij.openapi.extensions.PluginId.getId(id)
        val off = id in held.disabled
        if (off != PluginManagerCore.isDisabled(plugin)) if (off) PluginManagerCore.disablePlugin(plugin) else PluginManagerCore.enablePlugin(plugin)
      }
    }
    if (held.marketplace != service.values.value.pluginMarketplace) service.change { it.copy(pluginMarketplace = held.marketplace) }
    bump()
  }
  private val edited = mutableStateOf(model.edited)
  private val loaded = mutableStateOf(service.isLoaded)
  private val revision = MutableStateFlow(0)
  private var open = false
  private var component: JComponent? = null

  override fun getId(): String = SettingsPage.PLUGINS.id

  override fun getDisplayName(): String = SettingsPage.PLUGINS.title

  private fun bump() {
    revision.value++
  }

  private fun set(held: PluginsEdited) {
    model.edited = held
    edited.value = model.edited
  }

  private fun refuse(title: String, why: String) {
    com.intellij.openapi.ui.Messages.showErrorDialog(component, why, title)
  }

  /** Install from disk…: the user's own file; nothing is asked of any server. */
  private fun install() {
    val descriptor = com.intellij.openapi.fileChooser.FileChooserDescriptorFactory.createSingleFileNoJarsDescriptor()
      .withExtensionFilter("Plugin", "zip", "jar").withTitle("Install Plugin from Disk")
    val chosen = com.intellij.openapi.fileChooser.FileChooser.chooseFile(descriptor, component, project, null) ?: return
    val file = Path.of(chosen.path)
    val read = com.intellij.openapi.progress.ProgressManager.getInstance().runProcessWithProgressSynchronously<Pair<IdeaPluginDescriptor?, String?>, Exception>({
      readPlugin(file)
    }, "Reading the plugin", true, project)
    val (plugin, problem) = read
    if (plugin == null) return refuse(refusalTitle(file.fileName.toString()), problem ?: NOT_A_PLUGIN)
    val facts = PlatformPlugins.facts(plugin)
    installRefusal(facts, PlatformPlugins.platform())?.let { return refuse(refusalTitle(facts.name.ifBlank { facts.id }), it) }
    val question = InstallPluginDialog(component, facts, shortPath(file.toString(), System.getProperty("user.home")), needsLine(facts.requires, PlatformPlugins.names()))
    if (!question.showAndGet()) return
    try {
      val existing = PlatformPlugins.descriptor(facts.id)?.pluginPath
      offUiThread("Installing the plugin") {
        com.intellij.ide.plugins.PluginInstaller.installAfterRestart(plugin, file, existing, false)
        // A plugin installed again over one that was turned off is on after the restart, as its row says.
        val id = com.intellij.openapi.extensions.PluginId.getId(facts.id)
        if (PluginManagerCore.isDisabled(id)) PluginManagerCore.enablePlugin(id)
      }
      changes.installing.value = changes.installing.value.filter { it.id != facts.id } + facts
      // Held as on too: an Apply of the page must not turn it off again.
      set(model.edited.copy(disabled = model.edited.disabled - facts.id))
      LOG.info("j3 plugins: one plugin is installed at the next start")
    }
    catch (e: java.io.IOException) {
      refuse(refusalTitle(facts.name), "It could not be made ready: ${e.message ?: e.javaClass.simpleName}")
    }
    bump()
  }

  private fun remove(row: PluginRow) {
    val descriptor = PlatformPlugins.descriptor(row.id) ?: return
    val answer = com.intellij.openapi.ui.Messages.showYesNoDialog(project, "Remove ${row.name}? It goes when j3 restarts.", "Remove Plugin", "Remove", "Cancel", null)
    if (answer != com.intellij.openapi.ui.Messages.YES) return
    try {
      offUiThread("Removing the plugin") { com.intellij.ide.plugins.PluginInstaller.uninstallAfterRestart(descriptor) }
      changes.removing.value = changes.removing.value + row.id
      LOG.info("j3 plugins: one plugin is removed at the next start")
    }
    catch (e: java.io.IOException) {
      refuse("${row.name} was not removed", e.message ?: e.javaClass.simpleName)
    }
    bump()
  }

  /** Runs [work], which reads or writes files, off the UI thread under a modal progress; its I/O error comes back here. */
  private fun offUiThread(title: String, work: () -> Unit) {
    com.intellij.openapi.progress.ProgressManager.getInstance().runProcessWithProgressSynchronously<Unit, java.io.IOException>({ work() }, title, false, project)
  }

  private fun browse() {
    if (!service.values.value.pluginMarketplace) return
    com.intellij.openapi.options.ShowSettingsUtil.getInstance().editConfigurable(component, com.intellij.ide.plugins.PluginManagerConfigurable())
  }

  override fun createComponent(): JComponent {
    if (!open) {
      open = true
      service.whenLoaded {
        loaded.value = true
        if (open && model.follow()) edited.value = model.edited
      }
    }
    val actions = PluginsPageActions(
      install = ::install,
      flip = { row -> set(model.edited.let { it.copy(disabled = if (row.id in it.disabled) it.disabled - row.id else it.disabled + row.id) }) },
      remove = ::remove,
      why = { row -> com.intellij.openapi.ui.Messages.showInfoMessage(component, row.why.orEmpty(), "Why ${row.name} Is Off") },
      restart = { com.intellij.openapi.application.ex.ApplicationManagerEx.getApplicationEx().restart(true) },
      marketplace = { set(model.edited.copy(marketplace = !model.edited.marketplace)) },
      browse = ::browse,
    )
    org.jetbrains.jewel.foundation.enableNewSwingCompositing()
    return j3.ui.j3ComposePanel {
      val turn by revision.collectAsState()
      val installing by changes.installing.collectAsState()
      val removing by changes.removing.collectAsState()
      val stored by service.values.collectAsState()
      val held = edited.value
      // Read again after each change the page made; all of it is the platform's memory.
      val added = remember(turn) { PlatformPlugins.added() }
      val bundled = remember(turn) { PlatformPlugins.bundled() }
      val loadedIds = remember(turn) { PlatformPlugins.loaded() }
      val rows = pluginRows(bundled, added, held.disabled, installing, removing)
      val pending = pluginsPending(added, loadedIds, PlatformPlugins.disabled(), installing, removing)
      PluginsPageContent(rows, pending, held.marketplace, stored.pluginMarketplace, actions, editable = loaded.value)
    }.also {
      // The page fills the section and scrolls inside: the list of j3's own plugins is longer than the window.
      component = it
    }
  }

  override fun isModified(): Boolean = model.isModified

  override fun apply() {
    model.apply()
  }

  override fun reset() {
    model.reset()
    edited.value = model.edited
  }

  override fun disposeUIResources() {
    open = false
    component = null
  }
}

/** Reads the plugin in [file] off the UI thread: its descriptor, or why it is no plugin j3 can read. */
private fun readPlugin(file: Path): Pair<IdeaPluginDescriptor?, String?> {
  val names = try {
    java.util.zip.ZipFile(file.toFile()).use { zip -> zip.entries().asSequence().take(ARCHIVE_ENTRIES_MAX + 1).map { it.name }.toList() }
  }
  catch (_: java.io.IOException) {
    return null to NOT_A_PLUGIN
  }
  archiveProblem(names, zip = !file.fileName.toString().endsWith(".jar", ignoreCase = true))?.let { return null to it }
  val descriptor = try {
    com.intellij.ide.plugins.loadDescriptorFromArtifact(file, null)
  }
  catch (e: Exception) {
    if (e is kotlinx.coroutines.CancellationException || e is com.intellij.openapi.progress.ProcessCanceledException) throw e
    null
  }
  return if (descriptor == null) null to NOT_A_PLUGIN else descriptor to null
}


/** The question before anything is installed, as the board's second part draws it. */
private class InstallPluginDialog(parent: JComponent?, private val facts: PluginFacts, private val from: String, private val needs: String?) :
  com.intellij.openapi.ui.DialogWrapper(null, parent, true, IdeModalityType.IDE) {
  init {
    title = "Install Plugin"
    setOKButtonText("Install")
    init()
  }

  override fun createCenterPanel(): JComponent = com.intellij.ui.dsl.builder.panel {
    // Labels only: what a plugin says of itself is shown as text, never read as markup.
    row { label(installTitle(facts)).bold() }
    row {
      label("From")
      label(from).applyToComponent { font = com.intellij.util.ui.JBFont.create(java.awt.Font(java.awt.Font.MONOSPACED, java.awt.Font.PLAIN, font.size - 1)) }
      if (facts.vendor.isNotBlank()) label(installVendor(facts.vendor)).applyToComponent { foreground = com.intellij.util.ui.NamedColorUtil.getInactiveTextColor() }
    }
    needs?.let { line ->
      row {
        label(line)
        label("· $NEEDS_PRESENT").applyToComponent { foreground = com.intellij.ui.JBColor(0x2E7D32, 0x5FAD65) }
      }
    }
    row { comment(INSTALL_WARNING) }
  }
}

/**
 * j3 never asks a plugin server by itself: the platform's checks for updates of the app and of plugins are off
 * before the app has started, which is when the platform schedules its first check. Turning them off when the
 * window opens ([j3.ui.removeForeignEntries]) was too late on a start whose earlier settings were not saved.
 * Found by the dev check `p10 plugins`, which saw two plugin hosts asked at start with the marketplace off.
 */
internal class NoPluginServerAtStart : com.intellij.ide.ApplicationInitializedListener {
  override suspend fun execute() {
    com.intellij.openapi.updateSettings.impl.UpdateSettings.getInstance().apply {
      isCheckNeeded = false
      isPluginsCheckNeeded = false
    }
    // The badge of the settings asks for plugin updates as the app starts, whatever the settings say: the platform's
    // background source of plugin updates is taken out, so nothing asks. The plugin browser, opened by a press with
    // the marketplace on, still lists and installs plugins; it shows no updates.
    com.intellij.openapi.extensions.ExtensionPointName.create<Any>(PLUGIN_UPDATES_POINT).point
      .unregisterExtensions({ name, _ -> name != PLATFORM_PLUGIN_UPDATES }, false)
  }
}

private const val PLUGIN_UPDATES_POINT = "com.intellij.pluginUpdatesProvider"
private const val PLATFORM_PLUGIN_UPDATES = "com.intellij.ide.plugins.newui.DefaultPluginUpdatesProvider"
