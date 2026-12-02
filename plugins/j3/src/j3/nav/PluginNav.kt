package j3.nav

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.module.ModuleTypeManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.projectRoots.SdkType
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiNameIdentifierOwner
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.PsiQualifiedNamedElement
import com.intellij.psi.PsiReference
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import j3.code.CodeRoot
import j3.code.Lang
import j3.code.OutlineRow
import j3.code.PluginModulePlan
import j3.code.SymbolKind
import j3.code.Target
import j3.code.UsageHit
import j3.code.contentRoots
import j3.code.idleFolders
import j3.code.jdkFeature
import j3.code.langOf
import j3.code.moduleChange
import j3.code.packageOf
import j3.code.pluginLanguage
import j3.code.pluginModules
import j3.code.pythonRoots
import j3.code.rootOf
import j3.code.sourceRoots
import j3.code.ui.Part
import j3.code.ui.hoverParts
import j3.code.ui.notFoundParts
import j3.code.vendoredPath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

private val LOG = logger<PluginNav>()

/** What is known of a JDK for the Java and Kotlin modules: not looked for yet, the one found, or none on the machine. */
internal sealed interface JdkState {
  data object Unknown : JdkState
  data class Found(val name: String, val feature: Int?) : JdkState
  data object None : JdkState
}

/** The source roots of one root, as whole paths, and the module's content: each content root with the folders under it that are left out. */
internal class RootSources(val sourceRoots: List<String>, val content: List<Pair<String, List<String>>>, val jvm: Boolean)

/**
 * Navigation in files of Java, Kotlin and Python through the IDE's own plugins (plan Task 2 and its Kotlin and
 * Python siblings). The j3 window holds one module of its own for each root in which a tab of these languages was
 * opened: its content is the source roots found from the files' packages ([sourceRoots], [pythonRoots]), never the
 * whole repository, and the module is not saved. Java and Kotlin modules get a JDK the platform finds on the
 * machine; none is downloaded. The click, the hover line, the usages and the structure come from the plugins'
 * PSI and are shown in j3's own shapes ([pluginAnswer]). Everything here reads files or PSI: none of it is for the
 * UI thread, but for [apply].
 */
@Service(Service.Level.PROJECT)
internal class PluginNav(private val project: Project, private val scope: CoroutineScope) {
  private val withTab: MutableSet<String> = ConcurrentHashMap.newKeySet()
  private val sources = ConcurrentHashMap<String, RootSources>()
  private val plans = ConcurrentHashMap<String, PluginModulePlan>()
  private val syncing = AtomicBoolean()
  private val again = AtomicBoolean()

  @Volatile var jdk: JdkState = JdkState.Unknown
    private set

  /** What the last sync made, in counts: for the dev commands. */
  @Volatile var lastSync: String = ""
    private set

  private fun roots(): List<CodeRoot> = CodeNav.of(project).roots()

  /** A tab of a file came in front: when it is of a plugin language, its root gets its module, made off this thread. */
  fun tabShown(path: String) {
    if (!pluginLanguage(path)) return
    val root = rootOf(path, roots()) ?: return
    if (withTab.add(root.root)) return sync()
    // A file in no source root found so far (a folder an agent made since, or a root read when it had none): read again.
    val found = sources[root.root] ?: return
    if (found.sourceRoots.none { path.startsWith("$it/") } && rescanned.add(path)) {
      sources.remove(root.root)
      sync()
    }
  }

  /** The files that made their root be read again once: each file asks once, so a file no rule places does not read its root at every look. */
  private val rescanned: MutableSet<String> = ConcurrentHashMap.newKeySet()

  /** The roots of the window changed: modules of roots that are gone are taken away. */
  fun rootsChanged() {
    if (withTab.retainAll(roots().mapTo(HashSet()) { it.root }) || plans.values.any { plan -> roots().none { it.root == plan.root } }) sync()
  }

  /** Makes the modules the window is to hold, once at a time: a call while one runs makes it run once more. */
  fun sync() {
    again.set(true)
    if (!syncing.compareAndSet(false, true)) return
    scope.launch(Dispatchers.IO) {
      try {
        while (again.getAndSet(false)) syncOnce()
      }
      catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        LOG.warn("j3 plugin modules: sync failed: ${e.javaClass.simpleName}")
      }
      finally {
        syncing.set(false)
        // Asked for after the last look and before the flag went down: not lost.
        if (again.get()) sync()
      }
    }
  }

  private suspend fun syncOnce() {
    val all = roots()
    withTab.retainAll(all.mapTo(HashSet()) { it.root })
    sources.keys.retainAll(withTab)
    for (root in withTab) if (!sources.containsKey(root)) sources[root] = scan(root)
    val wanted = pluginModules(all, withTab.toSet(), sources.mapValues { it.value.sourceRoots })
    val sdk = if (wanted.any { sources[it.root]?.jvm == true }) findJdk() else null
    withContext(Dispatchers.EDT) { apply(wanted, sdk) }
    lastSync = "modules=${plans.size} roots=${wanted.sumOf { it.sourceRoots.size }} jdk=${(jdk as? JdkState.Found)?.feature ?: jdk.javaClass.simpleName.lowercase()}"
  }

  /** Lists the root's files, reads the heads of its Java and Kotlin files and finds its source roots. Reads the disk. */
  private fun scan(root: String): RootSources {
    val listing = j3.code.GitFiles().list(root)
    val files = listing.files.filter { !it.link && !vendoredPath(it.relative) }.map { it.relative }
    val jvm = files.filter { langOf(it) == Lang.JAVA || langOf(it) == Lang.KOTLIN }.take(HEADS_READ)
    val heads = jvm.associateWith { head(Path.of(root, it)) }
    val java = sourceRoots(jvm.filter { langOf(it) == Lang.JAVA }, strict = true) { packageOf(heads[it].orEmpty()) }
    val kotlin = sourceRoots(jvm.filter { langOf(it) == Lang.KOTLIN }, strict = false) { packageOf(heads[it].orEmpty()) }
    val python = pythonRoots(files.filter { it.endsWith(".py") || it.substringAfterLast('/') in setOf("pyproject.toml", "setup.py", "setup.cfg") })
    val relative = (java + kotlin + python).distinct()
    val langFiles = files.filter(::pluginLanguage)
    // Links the repository holds: the platform would read what they point to, which may be outside the root.
    val links = listing.files.filter { it.link }.map { it.relative }
    fun whole(path: String) = if (path.isEmpty()) root else "$root/$path"
    val content = contentRoots(relative).map { top ->
      // Every folder on the way from the content root to a file of these languages stays; every other folder under
      // one of those is left out, also one that git does not list (dependencies, build output), and every link.
      val kept = sortedSetOf(top)
      for (file in langFiles) {
        if (top.isNotEmpty() && !file.startsWith("$top/")) continue
        var folder = file.substringBeforeLast('/', "")
        while (folder.length > top.length && kept.size < KEPT_FOLDERS) {
          kept += folder
          folder = folder.substringBeforeLast('/', "")
        }
      }
      val left = ArrayList<String>()
      for (folder in kept) {
        val (dirs, linked) = folders(Path.of(whole(folder)))
        left += idleFolders(folder, dirs, langFiles).map { if (folder.isEmpty()) it else "$folder/$it" }
        left += linked.map { if (folder.isEmpty()) it else "$folder/$it" }
      }
      left += links.filter { top.isEmpty() || it.startsWith("$top/") }
      whole(top) to left.distinct().map(::whole)
    }
    return RootSources(relative.map(::whole).sorted(), content, jvm.isNotEmpty())
  }

  /** The names of the folders right under [folder], and of the links there, not following a link. */
  private fun folders(folder: Path): Pair<List<String>, List<String>> = try {
    Files.newDirectoryStream(folder).use { stream ->
      val all = stream.toList()
      all.filter { Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }.map { it.fileName.toString() } to all.filter { Files.isSymbolicLink(it) }.map { it.fileName.toString() }
    }
  }
  catch (_: Exception) { emptyList<String>() to emptyList() }

  /** The first bytes of a file, not following a link; empty for one that cannot be read. */
  private fun head(file: Path): String = try {
    if (Files.isSymbolicLink(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) "" else Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { String(it.readNBytes(HEAD_BYTES), Charsets.UTF_8) }
  }
  catch (_: Exception) { "" }

  /**
   * A JDK for the Java and Kotlin modules: one the platform already knows, else the newest the platform's finder
   * finds on the machine, added to the platform's list. Nothing is downloaded. Null, and [jdk] says so, when none is there.
   */
  private suspend fun findJdk(): Sdk? {
    val type = SdkType.findByName("JavaSDK") ?: return null.also { jdk = JdkState.None }
    val table = ProjectJdkTable.getInstance()
    (jdk as? JdkState.Found)?.let { found -> table.findJdk(found.name)?.let { return it } }
    val known = table.getSdksOfType(type).filter { sdk -> sdk.homePath?.let { Files.isDirectory(Path.of(it)) } == true }.maxByOrNull { jdkFeature(it.versionString) ?: 0 }
    val sdk = known ?: run {
      val homes = com.intellij.openapi.projectRoots.impl.JavaHomeFinder.suggestHomePaths(false).filter { type.isValidSdkHome(it) }
      val home = homes.maxByOrNull { jdkFeature(type.getVersionString(it)) ?: 0 } ?: return null.also { jdk = JdkState.None }
      withContext(Dispatchers.EDT) { com.intellij.openapi.projectRoots.impl.SdkConfigurationUtil.createAndAddSDK(home, type) }
    }
    jdk = if (sdk == null) JdkState.None else JdkState.Found(sdk.name, jdkFeature(sdk.versionString))
    return sdk
  }

  /** On the UI thread: takes away j3's modules that changed or are no longer wanted and makes the new ones. */
  private fun apply(wanted: List<PluginModulePlan>, sdk: Sdk?) {
    if (project.isDisposed) return
    val manager = ModuleManager.getInstance(project)
    val present = manager.modules.associate { it.name to plans[it.name] }
    val change = moduleChange(wanted, present)
    if (change.add.isEmpty() && change.remove.isEmpty()) return
    val type = ModuleTypeManager.getInstance().findByID(JAVA_MODULE).id
    val made = WriteAction.compute<List<Pair<PluginModulePlan, com.intellij.openapi.module.Module>>, RuntimeException> {
      val model = manager.getModifiableModel()
      for (name in change.remove) model.findModuleByName(name)?.let { model.disposeModule(it) }
      val made = change.add.map { plan -> plan to model.newNonPersistentModule(plan.name, type) }
      model.commit()
      made
    }
    for (name in change.remove) plans.remove(name)
    for ((plan, module) in made) {
      val found = sources[plan.root] ?: continue
      ModuleRootModificationUtil.updateModel(module) { model ->
        for ((top, left) in found.content) {
          val entry = model.addContentEntry(VfsUtilCore.pathToUrl(top))
          for (source in plan.sourceRoots) if (source == top || source.startsWith("$top/")) entry.addSourceFolder(VfsUtilCore.pathToUrl(source), false)
          for (folder in left) entry.addExcludeFolder(VfsUtilCore.pathToUrl(folder))
        }
        if (sdk != null && found.jvm) model.sdk = sdk
      }
      plans[plan.name] = plan
    }
    for ((plan, module) in made) for (other in plan.dependsOn) manager.findModuleByName(other)?.let { ModuleRootModificationUtil.addDependency(module, it) }
    LOG.info("j3 plugin modules: made ${made.size}, took away ${change.remove.size}")
  }

  /** Whether the file at [path] can be asked now: its root has its module and the platform is not reading files. */
  private fun ready(path: String): Boolean {
    val root = rootOf(path, roots()) ?: return false
    return plans.values.any { it.root == root.root } && !DumbService.isDumb(project)
  }

  /** What the bar says while files are read for the first time, for a file of [lang]. */
  private fun reading(lang: Lang?): NavAnswer.Say = NavAnswer.Say(listOf(Part(readingLine(lang ?: Lang.JAVA, readingPercent(project)))))

  private fun psiOf(path: String): PsiFile? {
    val file = LocalFileSystem.getInstance().findFileByPath(path) ?: return null
    return PsiManager.getInstance(project).findFile(file)?.takeIf { it.language.id != "TEXT" }
  }

  /** The answer to a click at [offset] of the file at [path]; null where there is nothing to follow. */
  fun definition(path: String, offset: Int): NavAnswer? {
    tabShown(path)
    val own = rootOf(path, roots()) ?: return null
    if (!ready(path)) return reading(langOf(path))
    return asked {
      val psi = psiOf(path) ?: return@asked null
      val reference = psi.findReferenceAt(offset) ?: return@asked null
      val found = resolved(reference).mapNotNull(::found)
      val name = reference.canonicalText.substringAfterLast('.')
      pluginAnswer(name, found, own, roots())
    } ?: NavAnswer.Say(notFoundParts())
  }

  /** The characters of the name at [offset] that a click would follow; null where there is none. Resolves nothing. */
  fun nameAt(path: String, offset: Int): IntRange? = asked {
    val reference = psiOf(path)?.findReferenceAt(offset) ?: return@asked null
    val range = reference.rangeInElement.shiftRight(reference.element.textRange.startOffset)
    if (range.isEmpty) null else range.startOffset until range.endOffset
  }

  /** The hover line: only for a name with one place in the project. */
  fun hover(path: String, offset: Int): List<Part>? {
    if (!ready(path)) return null
    val answer = definition(path, offset) as? NavAnswer.Open ?: return null
    val own = rootOf(path, roots()) ?: return null
    return hoverParts(answer.target, own.root)
  }

  /** The usages of the name at [offset], or of the declaration that stands there. */
  fun usagesAt(path: String, offset: Int): UsagesAnswer? {
    tabShown(path)
    val own = rootOf(path, roots()) ?: return null
    if (!ready(path)) return UsagesAnswer.Say(reading(langOf(path)).parts)
    return asked {
      val psi = psiOf(path) ?: return@asked null
      val declared = psi.findElementAt(offset)?.let { leaf -> generateSequence(leaf) { it.parent }.take(4).filterIsInstance<PsiNameIdentifierOwner>().firstOrNull { it.nameIdentifier?.textRange?.containsOffset(offset) == true } }
      val element = declared ?: psi.findReferenceAt(offset)?.let { reference ->
        val all = resolved(reference)
        if (all.size > 1) {
          return@asked when (val answer = pluginAnswer(reference.canonicalText.substringAfterLast('.'), all.mapNotNull(::found), own, roots())) {
            is NavAnswer.Choose -> UsagesAnswer.Choose(answer.found, own.root)
            is NavAnswer.Say -> UsagesAnswer.Say(answer.parts)
            is NavAnswer.Open -> null
          } ?: usagesOfElement(all.first(), own)
        }
        all.firstOrNull()
      } ?: return@asked null
      usagesOfElement(element, own)
    }
  }

  /** The usages of [target], a place the list of a click offered, searched from the root [ownRoot]. */
  fun usagesOf(target: Target, ownRoot: String): UsagesAnswer {
    val own = roots().firstOrNull { it.root == ownRoot } ?: return UsagesAnswer.Say(notFoundParts())
    if (!ready("${target.root}/${target.relative}")) return UsagesAnswer.Say(reading(langOf(target.relative)).parts)
    return asked {
      val psi = psiOf("${target.root.trimEnd('/')}/${target.relative}") ?: return@asked null
      val element = psi.findElementAt(target.decl.start)?.let { leaf -> generateSequence(leaf) { it.parent }.take(4).filterIsInstance<PsiNamedElement>().firstOrNull { it.name == target.decl.name } } ?: return@asked null
      usagesOfElement(element, own)
    } ?: UsagesAnswer.Say(notFoundParts())
  }

  private fun usagesOfElement(element: PsiElement, own: CodeRoot): UsagesAnswer {
    val all = roots()
    val name = (element as? PsiNamedElement)?.name ?: return UsagesAnswer.Say(notFoundParts())
    val hits = ArrayList<UsageHit>()
    ReferencesSearch.search(element, GlobalSearchScope.projectScope(project)).forEach(com.intellij.util.Processor { reference ->
      val file = reference.element.containingFile?.virtualFile ?: return@Processor true
      val root = rootOf(file.path, all) ?: return@Processor true
      val text = reference.element.containingFile.viewProvider.contents.toString()
      val range = reference.rangeInElement.shiftRight(reference.element.textRange.startOffset)
      hits += pluginHit(root.root, file.path.removePrefix(root.root.trimEnd('/') + "/"), text, range.startOffset, range.length)
      hits.size < j3.code.USAGES_EXAMINED
    })
    val owner = generateSequence(element.parent) { it.parent }.filterIsInstance<PsiNamedElement>().firstOrNull { it !is com.intellij.psi.PsiFileSystemItem }?.name
    return UsagesAnswer.Found(pluginUsages(name, owner, hits, own, all), own.root, own.project)
  }

  /** The structure of the file at [path] from the plugin's own structure view; null where it has none. */
  fun structure(path: String): List<OutlineRow>? = asked {
    val psi = psiOf(path) ?: return@asked null
    val builder = com.intellij.lang.LanguageStructureViewBuilder.getInstance().getStructureViewBuilder(psi) as? com.intellij.ide.structureView.TreeBasedStructureViewBuilder ?: return@asked null
    val model = builder.createStructureViewModel(null)
    try {
      val rows = ArrayList<OutlineRow>()
      val text = psi.viewProvider.contents
      fun walk(element: com.intellij.ide.util.treeView.smartTree.TreeElement, depth: Int) {
        for (child in element.children) {
          if (rows.size >= OUTLINE_MAX) return
          val value = (child as? com.intellij.ide.structureView.StructureViewTreeElement)?.value as? PsiElement
          val name = child.presentation.presentableText
          if (value != null && name != null && value.isValid) {
            val start = (value as? PsiNameIdentifierOwner)?.nameIdentifier?.textOffset ?: value.textOffset
            val kind = kindOf(value)
            // As j3's own structure shows a row: the kind as a word, and the name as the plugin writes it, with its parameters.
            rows += OutlineRow(name.substringBefore('(').trim(), kind, depth, StringUtil.offsetToLineNumber(text, start) + 1, j3.code.kindWord(kind), name.trim(), start)
          }
          walk(child, depth + 1)
        }
      }
      walk(model.root, 0)
      rows
    }
    finally {
      com.intellij.openapi.util.Disposer.dispose(model)
    }
  }

  /**
   * Runs [read] under a read lock that gives way to a write; null when the platform turned out to be reading files,
   * or a plugin failed on the file (logged, without a name or a line of the file).
   */
  private fun <T> asked(read: () -> T?): T? = try {
    ReadAction.nonBlocking<T?>(java.util.concurrent.Callable { read() }).executeSynchronously()
  }
  catch (_: IndexNotReadyException) { null }
  catch (e: Exception) {
    if (e is com.intellij.openapi.progress.ProcessCanceledException || e is kotlinx.coroutines.CancellationException) throw e
    // The kind of failure only: a plugin's message may name a file or a line of it.
    LOG.warn("j3 plugin navigation: ${e.javaClass.simpleName}")
    null
  }

  private fun resolved(reference: PsiReference): List<PsiElement> {
    val many = (reference as? PsiPolyVariantReference)?.multiResolve(false)?.mapNotNull { it.element }
    return if (!many.isNullOrEmpty()) many.distinct() else listOfNotNull(reference.resolve())
  }

  /** A place a plugin resolved to, as j3 shows one; null for one with no file or no name. */
  private fun found(element: PsiElement): PluginFound? {
    val target = element.navigationElement ?: element
    val file = target.containingFile ?: return null
    val path = (file.virtualFile ?: file.originalFile.virtualFile)?.path ?: return null
    val name = (target as? PsiNamedElement)?.name ?: (element as? PsiNamedElement)?.name ?: return null
    val start = (target as? PsiNameIdentifierOwner)?.nameIdentifier?.textOffset ?: target.textOffset
    val text = file.viewProvider.contents
    val lineStart = StringUtil.lastIndexOf(text, '\n', 0, start.coerceIn(0, text.length)) + 1
    val lineEnd = StringUtil.indexOf(text, '\n', start.coerceIn(0, text.length)).let { if (it < 0) text.length else it }
    val container = generateSequence(target) { it.parent }.filterIsInstance<PsiQualifiedNamedElement>().firstOrNull()?.qualifiedName
    val owner = generateSequence(target.parent) { it.parent }.filterIsInstance<PsiNamedElement>().firstOrNull { it !is com.intellij.psi.PsiFileSystemItem }?.name
    return PluginFound(path, StringUtil.offsetToLineNumber(text, start) + 1, name, kindOf(target), owner, start, text.subSequence(lineStart, lineEnd).toString(), container)
  }

  private fun kindOf(element: PsiElement): SymbolKind {
    val kind = element.javaClass.simpleName
    return when {
      kind.contains("Parameter") -> SymbolKind.PARAMETER
      kind.contains("Class") || kind.contains("Object") || kind.contains("TypeAlias") -> SymbolKind.TYPE
      kind.contains("Method") || kind.contains("Constructor") -> SymbolKind.METHOD
      kind.contains("Function") -> SymbolKind.FUNCTION
      kind.contains("Field") || kind.contains("Property") -> SymbolKind.FIELD
      else -> SymbolKind.VARIABLE
    }
  }

  companion object {
    private const val JAVA_MODULE = "JAVA_MODULE"
    private const val HEADS_READ = 2_000
    private const val HEAD_BYTES = 4_096
    private const val OUTLINE_MAX = 2_000
    private const val KEPT_FOLDERS = 5_000
    fun of(project: Project): PluginNav = project.service()
  }
}

/** How far the platform's reading of files is, in percent, from its task in the bottom bar; null when that is not known. On any thread. */
internal fun readingPercent(project: Project): Int? = try {
  val bar = com.intellij.openapi.wm.WindowManager.getInstance().getStatusBar(project) as? com.intellij.openapi.wm.ex.StatusBarEx
  bar?.backgroundProcessModels?.firstOrNull()?.second?.let { (it.getFraction() * 100).toInt() }
}
catch (_: Exception) { null }
