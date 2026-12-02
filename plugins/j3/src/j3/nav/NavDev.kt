package j3.nav

import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.WindowManager
import j3.J3Paths
import j3.code.IndexPhase
import j3.code.ui.drawNavBoards
import j3.code.ui.hoverContent
import j3.code.ui.usagesMessage
import j3.projects.J3Projects
import j3.projects.RootAttacher
import j3.ui.files.Owner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO

/** The dev commands of navigation: `nav-boards`, `code-go`, `code-php`, `code-ts`, `code-rust`, `code-css`, `code-usages` and the rest below. */
internal val NAV_DEV_COMMANDS = setOf("plugin-entries", "nav-boards", "code-go", "code-php", "code-ts", "code-rust", "code-css", "code-usages", "code-moved", "code-diff", "code-symbols", "code-java", "code-kotlin", "code-python")

/** Where the Rust fixture lies in the fixture repository: the workspace and the sibling it depends on by path. */
private const val RUST_SHOP_DIR = "rust/shop"
private const val RUST_LIB_DIR = "rust/lib"

/** Where the stylesheet fixture lies in the fixture repository: [j3.code.css.CSS_WEB], a web project of its own. */
private const val CSS_DIR = "css/web"

internal fun navFixtureMarker(): Path = J3Paths.home().resolve("nav-fixture.marker")
internal fun navFixtureFolder(): Path = J3Paths.home().resolve("nav-fixture")

/** A click of the table of a dev command: in [file], on the [nth] place where [needle] stands, [into] characters in; and what it is to come to. */
private class Click(val file: String, val needle: String, val expect: String, val into: Int = 0, val nth: Int = 0)

private const val GO_STORE = "package store\n\ntype Store struct{}\n\nfunc (s *Store) Save(id string) error { return nil }\n\nfunc New() *Store { return &Store{} }\n"
private const val GO_CACHE = "package store\n\ntype Cache struct{}\n\nfunc (c *Cache) Save(id string) error { return nil }\n"
private const val GO_MAIN = "package main\n\nimport (\n\t\"fmt\"\n\n\t\"example.com/shop/store\"\n\t\"example.org/retry\"\n)\n\nfunc pick() interface{ Save(string) error } { return nil }\n\n" +
  "func main() {\n\ts := store.New()\n\tvar t store.Store\n\tt.Save(\"a\")\n\tp := pick()\n\tp.Save(\"b\")\n\tretry.Do()\n\tfmt.Println(s)\n}\n"

private val FIXTURE: Map<String, String> = mapOf(
  "go/go.mod" to "module example.com/shop\n\ngo 1.23\n",
  "go/store/store.go" to GO_STORE, "go/store/cache.go" to GO_CACHE, "go/cmd/main.go" to GO_MAIN,
  "go/vendor/example.org/retry/retry.go" to "package retry\n\n// Do runs it.\nfunc Do() {}\n",
  "php/composer.json" to "{\"autoload\":{\"psr-4\":{\"App\\\\\":\"src/\"}}}\n",
  "php/src/Store/Repo.php" to "<?php\nnamespace App\\Store;\n\nclass Repo {\n  public function save(string \$o): void {}\n}\n",
  "php/src/Store/Cache.php" to "<?php\nnamespace App\\Store;\n\nclass Cache {\n  public function save(string \$o): void {}\n}\n",
  "php/src/Orders/Service.php" to "<?php\nnamespace App\\Orders;\n\nuse App\\Store\\Repo;\n\nfinal class Service {\n  public function __construct(private Repo \$repo) {}\n" +
    "  public function place(string \$o, \$x): int { \$this->repo->save(\$o); \$x->save(\$o); return strlen(\$o) + helper(); }\n}\n\nfunction helper(): int { return 1; }\n",
  "php/public/index.php" to "<?php\nuse App\\Orders\\Service;\nuse App\\Store\\Repo;\n\n\$service = new Service(new Repo());\n",
  "ts/tsconfig.json" to "{ \"compilerOptions\": { \"baseUrl\": \".\" } }\n",
  "ts/src/repo.ts" to "export class Repo {\n  save(o: string): void {}\n}\n\nexport function makeRepo(): Repo { return new Repo() }\n",
  "ts/src/button.tsx" to "export interface ButtonProps { onSave: () => void }\n\nexport function Button(props: ButtonProps) {\n  return <button onClick={() => props.onSave()}>Save</button>\n}\n",
  "ts/src/form.tsx" to "export interface FormProps { onSave: () => void }\n",
  "ts/src/service.ts" to "import { Repo, makeRepo } from './repo'\n\nexport class Service {\n  constructor(private repo: Repo) {}\n  place(o: string) { this.repo.save(o); console.log(o) }\n}\n\nexport const service = new Service(makeRepo())\n",
  "ts/src/app.tsx" to "import { Button } from './button'\nimport { service } from './service'\n\nexport function App() {\n  return <Button onSave={() => service.place('a')} />\n}\n",
)

private val TABLES: Map<String, Pair<String, List<Click>>> = mapOf(
  "code-go" to ("go/cmd/main.go" to listOf(
    Click("go/cmd/main.go", "New()", "open line=7 in=store.go"), Click("go/cmd/main.go", "Save(\"a\")", "open line=5 in=store.go"), Click("go/cmd/main.go", "Save(\"b\")", "choose"),
    Click("go/cmd/main.go", "Println", "say"), Click("go/cmd/main.go", "pick()", "open line=10 in=main.go", nth = 1), Click("go/cmd/main.go", "Do()", "open line=4 in=retry.go"),
    Click("go/cmd/main.go", "Store\n\tt.Save", "open line=3 in=store.go"),
  )),
  "code-php" to ("php/src/Orders/Service.php" to listOf(
    Click("php/public/index.php", "Service(", "open line=6 in=Service.php"), Click("php/public/index.php", "Repo()", "open line=4 in=Repo.php"),
    Click("php/src/Orders/Service.php", "save(\$o); \$x", "open line=5 in=Repo.php"), Click("php/src/Orders/Service.php", "save(\$o); return", "choose"),
    Click("php/src/Orders/Service.php", "strlen", "say"), Click("php/src/Orders/Service.php", "helper();", "open line=11 in=Service.php"),
  )),
  "code-ts" to ("ts/src/app.tsx" to listOf(
    Click("ts/src/app.tsx", "Button onSave", "open line=3 in=button.tsx"), Click("ts/src/app.tsx", "place('a')", "open line=5 in=service.ts"), Click("ts/src/service.ts", "save(o)", "open line=2 in=repo.ts"),
    Click("ts/src/service.ts", "makeRepo())", "open line=5 in=repo.ts"), Click("ts/src/service.ts", "log(o)", "say"), Click("ts/src/button.tsx", "onSave()}", "open line=1 in=button.tsx"),
  )),
)

private fun git(folder: Path, vararg args: String): Boolean = try {
  val command = listOf("git", "-c", "user.name=j3 dev", "-c", "user.email=j3-dev@example.invalid", "-c", "commit.gpgsign=false") + args
  // What git says is not read: nothing here waits for a git that hangs longer than its time.
  val process = ProcessBuilder(command).directory(folder.toFile()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
  if (process.waitFor(30, TimeUnit.SECONDS)) process.exitValue() == 0 else { process.destroyForcibly(); false }
}
catch (_: Exception) { false }

/** The fixture repository of the dev home, made once: a few files of each language, a vendored package, and a file over the size cap. Null outside the dev home, or when it cannot be made. */
private fun fixture(): Path? {
  if (j3.dev.devHomeProblem(System.getProperty("j3.home"), System.getProperty("user.home")) != null) return null
  val folder = navFixtureFolder()
  if (Files.exists(navFixtureMarker())) return folder.takeIf { Files.isDirectory(it) && !Files.isSymbolicLink(it) }
  // Never a folder that is already there: it is deleted later as the folder of a dev command.
  if (Files.exists(folder)) return null
  Files.writeString(navFixtureMarker(), "made by j3 dev commands\n")
  for ((path, text) in FIXTURE) {
    Files.createDirectories(folder.resolve(path).parent)
    Files.writeString(folder.resolve(path), text)
  }
  Files.writeString(folder.resolve("go/store/big.go"), "package store\n\n// " + "x".repeat(1_100_000) + "\n")
  return folder.takeIf { git(it, "init", "-q", "-b", "main") && git(it, "add", "-A", "-f") && git(it, "commit", "-q", "-m", "fixture") }
}

/**
 * The Rust fixture of `code-rust` in the fixture repository [folder] (N10): [j3.code.rust.RUST_SHOP] under `rust/shop`
 * and [j3.code.rust.RUST_LIB] beside it under `rust/lib`, committed. Written once: a repository made before Rust was
 * wired gets it on the first run. False when it could not be written.
 */
private fun rustFixture(folder: Path): Boolean {
  if (Files.isDirectory(folder.resolve(RUST_SHOP_DIR)) && Files.isDirectory(folder.resolve(RUST_LIB_DIR))) return true
  if (Files.exists(folder.resolve("rust"))) return false
  for ((base, files) in listOf(RUST_SHOP_DIR to j3.code.rust.RUST_SHOP, RUST_LIB_DIR to j3.code.rust.RUST_LIB)) {
    for ((path, text) in files) {
      val file = folder.resolve(base).resolve(path)
      Files.createDirectories(file.parent)
      Files.writeString(file, text)
    }
  }
  return git(folder, "add", "-A", "-f", "rust") && git(folder, "commit", "-q", "-m", "rust fixture")
}

/**
 * The stylesheet fixture of `code-css` in the fixture repository [folder]: [j3.code.css.CSS_WEB] under `css/web`,
 * committed. Written once, as the Rust fixture is. False when it could not be written.
 */
private fun cssFixture(folder: Path): Boolean {
  if (Files.isDirectory(folder.resolve(CSS_DIR))) return true
  if (Files.exists(folder.resolve("css"))) return false
  for ((path, text) in j3.code.css.CSS_WEB) {
    val file = folder.resolve(CSS_DIR).resolve(path)
    Files.createDirectories(file.parent)
    Files.writeString(file, text)
  }
  return git(folder, "add", "-A", "-f", "css") && git(folder, "commit", "-q", "-m", "css fixture")
}

/** What a click table gave through the app's own service: the counts, the wrong rows and how long it took. */
private class Weighed(val exact: Int, val lists: Int, val outside: Int, val nothing: Int, val itself: Int, val wrong: List<String>, val took: Long) {
  override fun toString() = "$exact exact, $lists lists, $outside outside, $nothing nothing, " +
                            "${if (itself == 0) "" else "$itself on the declaration itself, "}${wrong.size} wrong${if (wrong.isEmpty()) "" else " (rows $wrong)"}"
}

/**
 * Each click of [rows] asked of the app's own service as a click asks it ([NavEngine.definition]), in the file of
 * [texts] under [home], and weighed as the tests weigh it: an [j3.code.E] in the root [baseOf] names, its head, and
 * its line where the table gives one (a file's target is its line 1).
 */
private suspend fun weigh(nav: CodeNav, rows: List<j3.code.Click>, texts: Map<String, String>, home: String, baseOf: (String?) -> String): Weighed {
  var exact = 0; var lists = 0; var outside = 0; var nothing = 0; var itself = 0
  val wrong = ArrayList<String>()
  val started = System.currentTimeMillis()
  for ((index, click) in rows.withIndex()) {
    val text = texts.getValue(click.file)
    val answer = withContext(Dispatchers.Default) { nav.engine.definition("$home/${click.file}", text, j3.code.offsetOf(text, click.at, click.on)) }
    val want = click.want
    val verdict = when {
      answer is NavAnswer.Open && want is j3.code.E -> {
        val target = answer.target
        "exact".takeIf { "${target.root.trimEnd('/')}/${target.relative}" == "${baseOf(want.root)}/${want.file}" && target.decl.head.startsWith(want.head) && (want.line == null || want.line == target.decl.line) }
      }
      answer is NavAnswer.Choose && want is j3.code.C ->
        "list".takeIf { answer.found.total == want.count && answer.found.targets.first().let { "${it.root.trimEnd('/')}/${it.relative}" } == "$home/${want.first}" }
      answer is NavAnswer.Say && want is j3.code.O -> "outside".takeIf { answer.parts == j3.code.ui.outsideParts(want.what) }
      answer is NavAnswer.Say && want is j3.code.N -> "nothing".takeIf { answer.parts == j3.code.ui.notFoundParts() }
      // No name to follow there (a string, a comment): a click does nothing, as the table wants.
      answer == null && want is j3.code.N -> "nothing"
      // A click on a declaration itself follows nothing in the app (the table's own resolve gives the declaration back).
      answer == null && want is j3.code.E && want.root == null && want.file == click.file -> "itself".takeIf {
        val offset = j3.code.offsetOf(text, click.at, click.on)
        j3.code.parserFor(click.file)?.parse(text, click.file)?.let { j3.code.declAt(it, offset) }?.let { it.head.startsWith(want.head) && (want.line == null || want.line == it.line) } == true
      }
      else -> null
    }
    when (verdict) {
      "exact" -> exact++
      "itself" -> itself++
      "list" -> lists++
      "outside" -> outside++
      "nothing" -> nothing++
      else -> wrong += "${index + 1}:${answer?.javaClass?.simpleName}"
    }
  }
  return Weighed(exact, lists, outside, nothing, itself, wrong, System.currentTimeMillis() - started)
}

/**
 * `code-rust` (N10): the click table of Rust ([j3.code.rust.RUST_CLICKS]) through the app's own service, as a click
 * asks it ([NavEngine.definition]), each answer weighed as the test weighs it; then one click in a tab of `main.rs`
 * for the picture of its list. The line says the four counts, the wrong ones, the files read and whether every
 * fixture file parses clean.
 */
private suspend fun codeRust(project: Project, nav: CodeNav, root: String, files: String): String {
  val shop = "$root/$RUST_SHOP_DIR"
  val lib = "$root/$RUST_LIB_DIR"
  val weighed = weigh(nav, j3.code.rust.RUST_CLICKS, j3.code.rust.RUST_SHOP, shop) { if (it == j3.code.rust.LIB) lib else shop }
  val parsed = j3.code.rust.RUST_SHOP.filterKeys { it.endsWith(".rs") }
  val clean = parsed.count { !j3.code.rust.RustParser.parse(it.value, it.key).broken }
  // A real click in a tab of main.rs: `repo.save(order)` is a list of two, drawn over the tab.
  var picture = "none"
  open(project, root, "$RUST_SHOP_DIR/app/src/main.rs")?.let { (editor, file) ->
    val offset = withContext(Dispatchers.EDT) { editor.document.immutableCharSequence.let { it.indexOf("repo.save(order);") + "repo.".length } }
    withContext(Dispatchers.EDT) { goToDefinition(project, editor, file, offset, null) }.join()
    delay(700)
    picture = picture(project, "rust-list") + " (click: ${NavShown.last.substringBefore(' ')})"
    closePopup()
  }
  return "$weighed of ${j3.code.rust.RUST_CLICKS.size} in ${weighed.took} ms; $files; clean $clean of ${parsed.size}; picture $picture"
}

/**
 * `code-css`: the click table of stylesheets ([j3.code.css.CSS_CLICKS]) through the app's own service, weighed as the
 * test weighs it; then two real clicks in tabs: `card` in `App.tsx`, a list of five drawn over the tab, and the path
 * of an `@import` in `theme.scss`, which opens `_mixins.scss` with the caret on line 1. The line says the four counts,
 * the wrong ones, whether every stylesheet parses clean and where the import's click landed.
 */
private suspend fun codeCss(project: Project, nav: CodeNav, root: String, files: String): String {
  val web = "$root/$CSS_DIR"
  val weighed = weigh(nav, j3.code.css.CSS_CLICKS, j3.code.css.CSS_WEB, web) { web }
  val sheets = j3.code.css.CSS_WEB.filterKeys { j3.code.langOf(it) == j3.code.Lang.CSS }
  val clean = sheets.count { !j3.code.css.CssParser.parse(it.value, it.key).broken }
  var list = "none"
  open(project, root, "$CSS_DIR/${j3.code.css.CSS_APP}")?.let { (editor, file) ->
    val offset = withContext(Dispatchers.EDT) { editor.document.immutableCharSequence.indexOf("className=\"card active\"") + "className=\"".length }
    withContext(Dispatchers.EDT) { goToDefinition(project, editor, file, offset, null) }.join()
    delay(700)
    list = picture(project, "css-list") + " (click: ${NavShown.last.substringBefore(' ')})"
    closePopup()
  }
  var import = "none"
  open(project, root, "$CSS_DIR/${j3.code.css.CSS_THEME}")?.let { (editor, file) ->
    val offset = withContext(Dispatchers.EDT) { editor.document.immutableCharSequence.indexOf("@import \"mixins\"") + "@import \"".length }
    withContext(Dispatchers.EDT) { goToDefinition(project, editor, file, offset, null) }.join()
    var landed = "nowhere"
    repeat(30) {
      landed = withContext(Dispatchers.EDT) {
        FileEditorManager.getInstance(project).selectedTextEditor?.let { now ->
          val path = FileDocumentManager.getInstance().getFile(now.document)?.path ?: return@let null
          "${path.removePrefix("$web/")}:${now.caretModel.logicalPosition.line + 1}"
        } ?: "nowhere"
      }
      if (landed.startsWith(j3.code.css.CSS_MIXINS)) return@repeat
      delay(100)
    }
    import = "$landed, picture " + picture(project, "css-import")
  }
  return "$weighed of ${j3.code.css.CSS_CLICKS.size} in ${weighed.took} ms; $files; clean $clean of ${sheets.size}; picture $list; import opened $import"
}

/** The window with what navigation shows over it (a popup is a window of its own, and is drawn where it stands). */
private suspend fun picture(project: Project, name: String): String {
  val image = withContext(Dispatchers.EDT) { painted(project) } ?: return "none"
  // Painted on the UI thread, written off it.
  return withContext(Dispatchers.IO) {
    val file = J3Paths.home().resolve("nav-app-$name.png")
    ImageIO.write(image, "png", file.toFile())
    file.fileName.toString()
  }
}

private fun painted(project: Project): BufferedImage? {
  val frame = WindowManager.getInstance().getFrame(project) ?: return null
  val image = BufferedImage(frame.width.coerceAtLeast(1), frame.height.coerceAtLeast(1), BufferedImage.TYPE_INT_RGB)
  val g = image.createGraphics()
  frame.paint(g)
  NavShown.content?.takeIf { it.isShowing }?.let { content ->
    val at = content.locationOnScreen
    val origin = frame.locationOnScreen
    g.translate(at.x - origin.x, at.y - origin.y)
    content.paint(g)
  }
  g.dispose()
  return image
}

private suspend fun open(project: Project, root: String, relative: String): Pair<Editor, NavWhere>? {
  withContext(Dispatchers.EDT) { j3.ui.right.openInEditor(project, root, relative, owner = Owner(null, root, root)) }
  repeat(40) {
    val found = withContext(Dispatchers.EDT) {
      FileEditorManager.getInstance(project).selectedTextEditor?.let { editor ->
        FileDocumentManager.getInstance().getFile(editor.document)?.takeIf { it.path == "$root/$relative" }?.let { editor to NavWhere(it.path, it.name, j3.ui.files.ownerNow(it)) }
      }
    }
    if (found != null) return found
    delay(100)
  }
  return null
}

private suspend fun closePopup() = withContext(Dispatchers.EDT) {
  NavShown.popup?.cancel()
  NavShown.popup = null
  NavShown.content = null
}

/**
 * Runs the dev command [command] of navigation and gives its one line. The click tables press what the mouse
 * presses ([goToDefinition], [findUsages], [showStructure]) in the fixture repository of the dev home, which is made
 * a project of the window; nothing of a file is in the line, only counts. [remember] notes a thread as made by a dev
 * command.
 */
internal suspend fun navDev(project: Project, command: String, remember: (String) -> Unit): String {
  if (command == "nav-boards") {
    if (j3.dev.devHomeProblem(System.getProperty("j3.home"), System.getProperty("user.home")) != null) return "not run: this is not the dev home"
    val drawn = withContext(Dispatchers.IO) { drawNavBoards(Files.createDirectories(J3Paths.home().resolve("nav-boards"))) }
    return "drew ${drawn.size} parts into nav-boards/"
  }
  if (command == "plugin-entries") return pluginEntries(project)
  val folder = withContext(Dispatchers.IO) { fixture() } ?: return "not run: this is not the dev home, or its folder nav-fixture could not be made"
  if (!withContext(Dispatchers.IO) { rustFixture(folder) }) return "not run: the Rust fixture could not be written"
  if (!withContext(Dispatchers.IO) { cssFixture(folder) }) return "not run: the stylesheet fixture could not be written"
  val root = J3Projects.normalise(folder.toString())
  val nav = CodeNav.of(project)
  withContext(Dispatchers.IO) {
    J3Projects().add(root)
    j3.repos.RepoService.getInstance().ensure(J3Projects().list())
  }
  // Attached by the window, as any project: only then is it a root that is read.
  repeat(60) {
    if (nav.roots().any { it.root == root }) return@repeat
    withContext(Dispatchers.IO) { runCatching { project.service<RootAttacher>().sync() } }
    delay(250)
  }
  if (nav.roots().none { it.root == root }) return "not run: the fixture was not attached to the window"
  val began = System.currentTimeMillis()
  val read = withContext(Dispatchers.IO) { runCatching { nav.index.ready(root).get(60, TimeUnit.SECONDS) }.isSuccess }
  repeat(100) { if (nav.index.status(root).phase == IndexPhase.READY) return@repeat; delay(100) }
  val status = nav.index.status(root)
  val took = System.currentTimeMillis() - began
  if (!read) return "not run: the fixture was not read"
  val files = "${status.counts.values.sum()} files, ${status.skipped} skipped, read in ${took} ms${if (status.failed) ", FAILED" else ""}"

  if (command == "code-usages") {
    val thread = j3.sessions.ThreadSessions.getInstance().store.create(root, j3.agents.AgentDefinitions.replay.id, null, "New thread")
    remember(thread.id)
    val asks = listOf(
      Click("go/store/store.go", "Save(id", ""), Click("php/src/Store/Repo.php", "save(", ""), Click("ts/src/repo.ts", "save(o", ""),
      // Rust (N10): a type, a method of an impl, a function of util.rs.
      Click("$RUST_SHOP_DIR/crates/store/src/model.rs", "Order {", ""), Click("$RUST_SHOP_DIR/crates/store/src/repo/mod.rs", "save(&mut self", ""),
      Click("$RUST_SHOP_DIR/crates/store/src/util.rs", "first(s:", ""),
      // CSS: a class (used in markup and a CSS module), an id, a custom property, keyframes, a SCSS variable and mixin, a Less variable.
      Click("$CSS_DIR/${j3.code.css.CSS_BASE}", ".card {", "", into = 1), Click("$CSS_DIR/${j3.code.css.CSS_MODULE}", ".badge {", "", into = 1), Click("$CSS_DIR/${j3.code.css.CSS_BASE}", "#main", "", into = 1),
      Click("$CSS_DIR/${j3.code.css.CSS_BASE}", "--gap:", ""), Click("$CSS_DIR/${j3.code.css.CSS_BASE}", "@keyframes spin", "", into = "@keyframes ".length),
      Click("$CSS_DIR/${j3.code.css.CSS_THEME}", "\$radius: 4px", ""), Click("$CSS_DIR/${j3.code.css.CSS_MIXINS}", "@mixin rounded", "", into = "@mixin ".length),
      Click("$CSS_DIR/${j3.code.css.CSS_LESS}", "@accent: #f60", ""),
    )
    // The Terminal window is up before anything is searched: Usages is a window of its own beside it, and takes nothing of it.
    val windows = com.intellij.openapi.wm.ToolWindowManager.getInstance(project)
    fun terminal() = windows.getToolWindow(j3.ui.windows.J3Window.TERMINAL.id)
    withContext(Dispatchers.EDT) { terminal()?.show() }
    delay(1500)
    val terminalBefore = withContext(Dispatchers.EDT) { terminal()?.let { "${it.isAvailable}/${it.contentManager.contentCount}" } }
    val said = ArrayList<String>()
    for (ask in asks) {
      val (editor, file) = open(project, root, ask.file) ?: return "not run: ${ask.file.substringBefore('/')} file did not open"
      val offset = withContext(Dispatchers.EDT) { editor.document.immutableCharSequence.indexOf(ask.needle) + ask.into }
      withContext(Dispatchers.EDT) { findUsages(project, editor, file, offset) }.join()
      delay(600)
      said += ask.file.substringBefore('/') + "[" + NavShown.last + "]"
    }
    val shown = project.service<UsagesShown>()
    val name = picture(project, "usages")
    val beside = withContext(Dispatchers.EDT) {
      val usages = windows.getToolWindow(USAGES_WINDOW)
      val stripe = j3.ui.windows.J3Window.entries.filter { it.anchor == j3.ui.windows.Anchor.BOTTOM && !it.secondary }.map { it.title + "=" + (windows.getToolWindow(it.id)?.let { w -> w.isAvailable && w.isShowStripeButton } == true) }
      "usages[visible=${usages?.isVisible} anchor=${usages?.anchor} tabs=${usages?.contentManager?.contentCount}] terminal[before=$terminalBefore now=${terminal()?.let { "${it.isAvailable}/${it.contentManager.contentCount}" }}] stripe=$stripe"
    }
    // Back to the Terminal and to Usages again: each is as it was left.
    withContext(Dispatchers.EDT) { terminal()?.show() }
    delay(900)
    val terminalAgain = withContext(Dispatchers.EDT) { terminal()?.isVisible == true && windows.getToolWindow(USAGES_WINDOW)?.isAvailable == true }
    withContext(Dispatchers.EDT) { windows.getToolWindow(USAGES_WINDOW)?.show() }
    delay(900)
    val usagesAgain = withContext(Dispatchers.EDT) { windows.getToolWindow(USAGES_WINDOW)?.isVisible == true && shown.result != null }
    // `Add to message`, as its button does: into the box of the thread in front or of the file's thread, and nothing is sent.
    val before = j3.sessions.ThreadSessions.getInstance().store.transcript(thread.id).size
    withContext(Dispatchers.EDT) {
      FileEditorManager.getInstance(project).openFile(project.service<j3.ui.chat.ThreadFiles>().file(thread.id), true)
    }
    delay(1200)
    withContext(Dispatchers.EDT) { shown.result?.let { shown.addToMessage(usagesMessage(it, root)) } }
    delay(1200)
    val added = shown.added
    val sent = j3.sessions.ThreadSessions.getInstance().store.transcript(thread.id).size - before
    val box = picture(project, "usages-added")
    // The block in the box: headed with what was searched and the project, and of that project.
    val blocks = j3.sessions.ThreadQuotes.shared.of(thread.id)
    val block = blocks.lastOrNull()
    val headed = block != null && block.plain && j3.sessions.quoteHead(block.title, block.turn, block.plain).let { it.startsWith("Usages of ") && it.endsWith(" · " + usagesProjectName(root)) }
    // A thread of another project in front: the button is off and says which project's thread it needs, and a press adds nothing.
    val other = j3.sessions.ThreadSessions.getInstance().store.create(J3Paths.workspace().toString(), j3.agents.AgentDefinitions.replay.id, null, "New thread")
    remember(other.id)
    withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).openFile(project.service<j3.ui.chat.ThreadFiles>().file(other.id), true) }
    delay(1500)
    val off = shown.off
    withContext(Dispatchers.EDT) { shown.result?.let { shown.addToMessage(usagesMessage(it, root)) } }
    delay(400)
    val elsewhere = j3.sessions.ThreadQuotes.shared.of(other.id).size
    val offPicture = picture(project, "usages-off")
    withContext(Dispatchers.EDT) { com.intellij.openapi.ui.popup.JBPopupFactory.getInstance().getChildPopups(WindowManager.getInstance().getFrame(project) ?: return@withContext).forEach { it.cancel() } }
    j3.sessions.ThreadQuotes.shared.of(thread.id).forEach { j3.sessions.ThreadQuotes.shared.remove(thread.id, it.id) }
    return "${said.joinToString(" ")}; add to message: thread=${added?.first == thread.id} chars=${added?.second} sent=$sent blocks=${blocks.size} headed=$headed ofProject=${block?.fromProject == root}; " +
           "other project in front: off='$off' added=$elsewhere; $beside terminalAgain=$terminalAgain usagesAgain=$usagesAgain; $files; pictures $name $box $offPicture"
  }

  if (command == "code-rust") return codeRust(project, nav, root, files)
  if (command == "code-css") return codeCss(project, nav, root, files)
  if (command in PLUGIN_DEV_COMMANDS) {
    if (!withContext(Dispatchers.IO) { pluginFixture(folder) }) return "not run: the Java, Kotlin and Python fixture could not be written"
    return codePlugin(project, root, command)
  }
  if (command == "code-moved") return codeMoved(project, nav, folder, root) + "; $files"
  if (command == "code-diff") return codeDiff(project, nav, root, remember) + "; $files"
  if (command == "code-symbols") return codeSymbols(project, root, remember) + "; $files"

  val (first, table) = TABLES[command] ?: return "not run: no such command"
  var exact = 0; var lists = 0; var says = 0; var nothing = 0; var wrong = 0
  val wrongRows = ArrayList<Int>()
  var listed: Pair<Editor, Pair<NavWhere, Int>>? = null
  for ((index, click) in table.withIndex()) {
    val (editor, file) = open(project, root, click.file) ?: return "not run: a file of the fixture did not open"
    val offset = withContext(Dispatchers.EDT) {
      val text = editor.document.immutableCharSequence
      var at = text.indexOf(click.needle)
      repeat(click.nth) { at = text.indexOf(click.needle, at + 1) }
      at + click.into
    }
    withContext(Dispatchers.EDT) { goToDefinition(project, editor, file, offset, null) }.join()
    delay(400)
    val got = NavShown.last
    when {
      !got.startsWith(click.expect) -> { wrong++; wrongRows += index + 1 }
      got.startsWith("open") -> exact++
      got.startsWith("choose") -> { lists++; listed = editor to (file to offset) }
      got.startsWith("say") -> says++
      else -> nothing++
    }
    closePopup()
  }
  // The pictures: the tab of the first file with the list open over it; then what the language's command adds.
  val pictures = ArrayList<String>()
  listed?.let { (_, where) ->
    val (editor, file) = open(project, root, where.first.path.removePrefix("$root/")) ?: return@let
    withContext(Dispatchers.EDT) { goToDefinition(project, editor, file, where.second, null) }.join()
    delay(700)
    pictures += picture(project, command.removePrefix("code-") + "-list")
    closePopup()
  }
  var extra = ""
  when (command) {
    "code-go" -> {
      // The one-line answer, the hover line, the tab of a vendored file, and the tab of a file that is not indexed.
      open(project, root, first)?.let { (editor, file) ->
        val text = withContext(Dispatchers.EDT) { editor.document.immutableCharSequence.toString() }
        withContext(Dispatchers.EDT) { goToDefinition(project, editor, file, text.indexOf("Println"), null) }.join()
        delay(500)
        pictures += picture(project, "go-answer")
        closePopup()
        val parts = withContext(Dispatchers.Default) { nav.engine.hover(file.path, text, text.indexOf("New()")) }
        if (parts != null) {
          withContext(Dispatchers.EDT) { showNavPopup(editor, hoverContent(parts, appLook()), null, focus = false) }
          delay(400)
          pictures += picture(project, "go-hover")
          closePopup()
        }
        withContext(Dispatchers.EDT) { goToDefinition(project, editor, file, text.indexOf("Do()"), null) }.join()
        delay(900)
        // The mark is a chip in the tab, and the tab is called by the file's name alone.
        val tab = withContext(Dispatchers.EDT) {
          FileEditorManager.getInstance(project).selectedFiles.firstOrNull()?.let {
            "chip=${vendoredTabMarked(project, it)} title=${com.intellij.openapi.fileEditor.impl.EditorTabPresentationUtil.getEditorTabTitle(project, it) == it.name} of=${it.name}"
          }
        }
        pictures += picture(project, "go-vendored")
        val plain = withContext(Dispatchers.EDT) { open(project, root, first)?.let { vendoredTabMarked(project, FileDocumentManager.getInstance().getFile(it.first.document) ?: return@let null) } }
        extra += " vendoredTab[$tab] plainTabChip=$plain"
      }
      open(project, root, "go/store/big.go")
      // Longer than the looks for the platform's strip about long lines last.
      delay(6500)
      val strip = withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).selectedTextEditor?.headerComponent != null }
      val banners = withContext(Dispatchers.EDT) {
        val editor = FileEditorManager.getInstance(project).selectedTextEditor
        val area = com.intellij.openapi.fileEditor.ex.FileEditorManagerEx.getInstanceEx(project).component
        val shown = if (area == null) -1 else com.intellij.util.ui.UIUtil.findComponentsOfType(area, com.intellij.ui.EditorNotificationPanel::class.java).count { it.isShowing }
        "platformStrips=$shown wrapped=${editor?.settings?.isUseSoftWraps}"
      }
      pictures += picture(project, "go-not-indexed")
      extra += " strip=$strip $banners bar='${IndexLineShown.last}' capNotices=${IndexLineShown.notices}"
    }
    "code-ts" -> open(project, root, "ts/src/repo.ts")?.let { (editor, file) ->
      withContext(Dispatchers.EDT) { showStructure(project, editor, file) }.join()
      delay(700)
      extra += " " + NavShown.last.replace(' ', '=')
      pictures += picture(project, "ts-structure")
      closePopup()
    }
  }
  return "$exact exact, $lists lists, $says said, $nothing nothing, $wrong wrong${if (wrongRows.isEmpty()) "" else " (rows $wrongRows)"};$extra $files; pictures ${pictures.joinToString(" ")}"
}

/**
 * `code-symbols` (A.7): a Replay thread of the fixture is in front and the palette is asked `sav` in All: the names
 * of the code are a section of their own after the threads and before the files (`p9b-palette-symbols.png`). Enter
 * on the first of them opens its file at the line of the declaration. The line says each in a word and a number.
 */
private suspend fun codeSymbols(project: Project, root: String, remember: (String) -> Unit): String {
  val sessions = j3.sessions.ThreadSessions.getInstance()
  val thread = sessions.store.create(root, j3.agents.AgentDefinitions.replay.id, null, "Save and load")
  remember(thread.id)
  withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).openFile(project.service<j3.ui.chat.ThreadFiles>().file(thread.id), true) }
  delay(1500)
  val ask = j3.palette.PaletteAsk("sav")
  val model = withContext(Dispatchers.EDT) { j3.palette.PalettePopup.show(project, ask.query) }
  kotlinx.coroutines.withTimeoutOrNull(15_000) { while (model.shown.value.asked != ask || model.shown.value.results.symbols.isEmpty()) delay(150) }
  delay(1200)
  val results = model.shown.value.results
  val order = results.all.map { it.key.substringBefore(':') }.distinct()
  val picture = withContext(Dispatchers.EDT) {
    val panel = j3.palette.PalettePopup.lastPanel?.takeIf { it.width > 0 && it.height > 0 } ?: return@withContext null
    BufferedImage(panel.width * 2, panel.height * 2, BufferedImage.TYPE_INT_RGB).also { image ->
      val g = image.createGraphics()
      g.scale(2.0, 2.0)
      panel.paint(g)
      g.dispose()
    }
  }
  if (picture != null) withContext(Dispatchers.IO) { ImageIO.write(picture, "png", J3Paths.home().resolve("p9b-palette-symbols.png").toFile()) }
  // To the first symbol, and Enter.
  val first = results.symbols.firstOrNull()
  repeat(results.all.size) { if (model.shown.value.current !is j3.palette.PaletteItem.SymbolItem) model.move(true) }
  val pressed = withContext(Dispatchers.EDT) { j3.palette.PalettePopup.lastPress?.invoke(j3.palette.PaletteKey.OPEN) }
  delay(2500)
  val at = withContext(Dispatchers.EDT) {
    val editor = FileEditorManager.getInstance(project).selectedTextEditor
    val file = editor?.let { FileDocumentManager.getInstance().getFile(it.document) }
    "${file?.path == first?.let { it.target.root.trimEnd('/') + "/" + it.target.relative }} caretLine=${editor?.caretModel?.logicalPosition?.line?.plus(1)}"
  }
  val closed = withContext(Dispatchers.EDT) { j3.palette.PalettePopup.lastPopup?.isDisposed != false }
  return "symbols=${results.symbols.size} kinds=${results.symbols.map { it.kind }.distinct()} sections=$order pressed=$pressed opened[file=$at declLine=${first?.target?.decl?.line}] paletteClosed=$closed; picture ${if (picture != null) "p9b-palette-symbols.png" else "none"}"
}

/**
 * `code-diff` (N0.7): a Replay thread with a worktree of the fixture changes a Go file, and its diff tab is opened.
 * The side that shows the file as it is now follows a name as a tab of the file does, into the thread's own
 * worktree; the side that shows a revision follows nothing. The line says each in a word and a number.
 */
private suspend fun codeDiff(project: Project, nav: CodeNav, root: String, remember: (String) -> Unit): String {
  val sessions = j3.sessions.ThreadSessions.getInstance()
  val thread = sessions.store.create(root, j3.agents.AgentDefinitions.replay.id, null, "New thread", wantsWorktree = true)
  remember(thread.id)
  // A worktree is made, and a file written in it, in the dev home only: the setting of the dev home can name any folder.
  val home = J3Paths.home().toString()
  if (!withContext(Dispatchers.IO) { j3.dev.liesIn(j3.worktrees.WorktreeRoot.current().toString(), home) }) return "not run: worktrees are not made in the dev home"
  sessions.get(thread.id).send("pwd")
  val folder = sessions.store.get(thread.id)?.worktreePath ?: return "not run: the thread got no worktree"
  if (!withContext(Dispatchers.IO) { j3.dev.liesIn(folder, home) }) return "not run: the worktree is not in the dev home"
  withContext(Dispatchers.IO) { Files.writeString(Path.of(folder, "go/cmd/main.go"), GO_MAIN + "\n// changed in the worktree\n") }
  withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).openFile(project.service<j3.ui.chat.ThreadFiles>().file(thread.id), true) }
  delay(1500)
  val controller = project.service<j3.ui.panel.ThreadPanelController>()
  controller.right.choose(thread.id) { it.copy(selected = "go/cmd/main.go", notice = null) }
  controller.refresh()
  delay(3000)
  withContext(Dispatchers.EDT) { project.service<j3.ui.diff.DiffTabs>().open(thread.id) }
  delay(4500)
  val sides = withContext(Dispatchers.EDT) { com.intellij.openapi.editor.EditorFactory.getInstance().allEditors.filter { it.project == project && it.document.getUserData(j3.ui.chat.J3_DIFF_THREAD) == thread.id } }
  val now = sides.firstOrNull { it.document.getUserData(j3.ui.files.J3_DIFF_NOW) == true } ?: return "not run: the diff tab shows no side of the file as it is now (sides=${sides.size})"
  val where = withContext(Dispatchers.EDT) { navWhere(project, now) }
  val others = withContext(Dispatchers.EDT) { sides.filter { it !== now }.count { navWhere(project, it) != null } }
  var got = "not clicked"
  var inWorktree = false
  if (where != null) {
    val offset = withContext(Dispatchers.EDT) { now.document.immutableCharSequence.indexOf("New()") }
    withContext(Dispatchers.EDT) { goToDefinition(project, now, where, offset, null) }.join()
    delay(1200)
    got = NavShown.last
    inWorktree = withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).selectedFiles.firstOrNull()?.path?.startsWith(folder.trimEnd('/') + "/") == true }
  }
  val name = picture(project, "diff")
  closePopup()
  return "sides=${sides.size} nowSideFollows=${where != null} otherSidesThatFollow=$others click[$got] openedInTheWorktree=$inWorktree; picture $name"
}

/**
 * `code-moved` (N0.3, N0.4, N0.5), in the fixture of the dev home. The declaration is found in the text its tab
 * holds: lines are typed above it in its tab, unsaved, and the click lands on the line as typed; it is typed away,
 * and the tab opens at its top with the line that says so. Then another folder is put at the root's path: a click
 * opens nothing and says the root moved, as the status line does; the folder put back, the root stays as it is
 * until the project is attached again, and then the click opens. The line says each in a word and a number.
 */
private suspend fun codeMoved(project: Project, nav: CodeNav, folder: Path, root: String): String {
  // With [keep] the line that was said stays up for a picture; whoever asked for that closes it.
  suspend fun click(needle: String, keep: Boolean = false): String {
    val (editor, file) = open(project, root, "go/cmd/main.go") ?: return "no tab"
    val offset = withContext(Dispatchers.EDT) { editor.document.immutableCharSequence.indexOf(needle) }
    withContext(Dispatchers.EDT) { goToDefinition(project, editor, file, offset, null) }.join()
    delay(700)
    return NavShown.last.also { if (!keep) closePopup() }
  }
  val plain = click("New()")
  // Typed in the tab of the target, not saved: the place is found in what the tab holds.
  val documents = FileDocumentManager.getInstance()
  val store = withContext(Dispatchers.EDT) {
    j3.ui.right.openInEditor(project, root, "go/store/store.go", editable = true, owner = Owner(null, root, root))
    FileEditorManager.getInstance(project).selectedFiles.firstOrNull()?.takeIf { it.path == "$root/go/store/store.go" }
  } ?: return "the target did not open"
  suspend fun text(make: (String) -> String) = withContext(Dispatchers.EDT) {
    documents.getDocument(store)?.let { document -> com.intellij.openapi.command.WriteCommandAction.runWriteCommandAction(project) { document.setText(make(document.text)) } }
  }
  val was = withContext(Dispatchers.EDT) { documents.getDocument(store)?.text }.orEmpty()
  text { it.replace("func New()", "// typed\n// above\nfunc New()") }
  val typed = click("New()")
  text { it.replace("func New()", "func Other()") }
  val gone = click("New()", keep = true)
  val top = withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).selectedTextEditor?.caretModel?.logicalPosition?.line }
  // Drawn while the one-line answer is still up.
  val answerUp = withContext(Dispatchers.EDT) { NavShown.content?.isShowing == true }
  val gonePicture = picture(project, "moved-gone")
  closePopup()
  text { was }
  withContext(Dispatchers.EDT) { documents.getDocument(store)?.let { documents.saveDocument(it) } }
  // Another folder at the root's path.
  val aside = folder.resolveSibling("nav-fixture-was")
  var moved = "not tried"
  var bar = ""
  var movedPicture = "none"
  var back = "not tried"
  var again = "not tried"
  if (withContext(Dispatchers.IO) { Files.exists(aside) }) return "not run: nav-fixture-was is in the way"
  try {
    withContext(Dispatchers.IO) {
      Files.move(folder, aside)
      Files.createDirectories(folder.resolve("go/store"))
      Files.writeString(folder.resolve("go/store/store.go"), "package store\n\nfunc New() int { return 0 }\n")
      Files.createDirectories(folder.resolve("go/cmd"))
      Files.writeString(folder.resolve("go/cmd/main.go"), GO_MAIN)
      Files.writeString(folder.resolve("go/go.mod"), "module example.com/shop\n\ngo 1.23\n")
    }
    moved = click("New()")
    delay(600)
    withContext(Dispatchers.EDT) { open(project, root, "go/cmd/main.go") }
    delay(1200)
    bar = IndexLineShown.last + " marked=" + nav.moved(root)
    movedPicture = picture(project, "moved-root")
  }
  finally {
    withContext(Dispatchers.IO) {
      if (Files.exists(aside)) {
        if (Files.exists(folder)) Files.walk(folder).use { all -> all.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        Files.move(aside, folder)
      }
    }
  }
  // Put back: the same folder again, and read again.
  nav.readAgain { it.root == root }
  delay(1500)
  back = click("New()")
  // The mark is gone, and the status line says nothing of a move any more.
  withContext(Dispatchers.EDT) { open(project, root, "go/cmd/main.go") }
  delay(1200)
  back += " bar=" + IndexLineShown.last.ifEmpty { "-" } + " marked=" + nav.moved(root)
  // Detached and attached again: whatever folder is there then is the root.
  withContext(Dispatchers.IO) {
    J3Projects().remove(root)
    runCatching { project.service<RootAttacher>().sync() }
  }
  val detached = nav.roots().none { it.root == root }
  withContext(Dispatchers.IO) {
    J3Projects().add(root)
    j3.repos.RepoService.getInstance().ensure(J3Projects().list())
  }
  repeat(60) {
    if (nav.roots().any { it.root == root }) return@repeat
    withContext(Dispatchers.IO) { runCatching { project.service<RootAttacher>().sync() } }
    delay(250)
  }
  withContext(Dispatchers.IO) { runCatching { nav.index.ready(root).get(60, TimeUnit.SECONDS) } }
  delay(500)
  again = click("New()")
  return "plain[$plain] typedAbove[$typed] typedAway[$gone caretLine=$top answerUp=$answerUp] otherFolder[$moved bar=$bar] putBack[$back] detached=$detached attachedAgain[$again]; pictures $gonePicture $movedPicture"
}

/** The dev commands of navigation through the IDE's own plugins: one click table per language. */
internal val PLUGIN_DEV_COMMANDS = setOf("code-java", "code-kotlin", "code-python")

/**
 * `plugin-entries`: whether the Java, Kotlin and Python plugins are loaded, what of theirs was taken out at the start
 * ([j3.ui.removeLanguageEntries]) in counts, which windows of the platform are unavailable, what settings pages they
 * add, and the heap after a collection. The whole lists go to `plugin-entries.txt` in the dev home.
 */
private suspend fun pluginEntries(project: Project): String {
  if (j3.dev.devHomeProblem(System.getProperty("j3.home"), System.getProperty("user.home")) != null) return "not run: this is not the dev home"
  val loaded = j3.ui.LANGUAGE_PLUGINS.associateWith { id -> com.intellij.ide.plugins.PluginManagerCore.getPlugin(com.intellij.openapi.extensions.PluginId.getId(id))?.let { com.intellij.ide.plugins.PluginManagerCore.isLoaded(it.pluginId) } == true }
  val taken = j3.ui.languageEntriesTaken
  val windows = withContext(Dispatchers.EDT) {
    val manager = com.intellij.openapi.wm.ToolWindowManager.getInstance(project)
    manager.toolWindowIds.filter { j3.ui.windows.J3Window.of(it) == null }.sorted().map { "$it=${if (manager.getToolWindow(it)?.isAvailable == true) "available" else "unavailable"}" }
  }
  val pages = ArrayList<String>()
  val eps = com.intellij.openapi.options.Configurable.APPLICATION_CONFIGURABLE.extensionList + com.intellij.openapi.options.Configurable.PROJECT_CONFIGURABLE.getExtensions(project)
  for (ep in eps) {
    val plugin = ep.pluginDescriptor?.pluginId?.idString ?: continue
    if (plugin in j3.ui.LANGUAGE_PLUGINS) pages += "$plugin: ${ep.id ?: ep.instanceClass ?: ep.providerClass} (${runCatching { ep.displayName }.getOrNull()}) parent=${ep.parentId}"
  }
  System.gc()
  val heap = Runtime.getRuntime().let { (it.totalMemory() - it.freeMemory()) / (1024 * 1024) }
  withContext(Dispatchers.IO) {
    val text = StringBuilder()
    for ((plugin, lists) in taken) {
      text.append("## $plugin: ${lists.first.size} actions, ${lists.second.size} strips\n")
      for (id in lists.first) text.append("action ").append(id).append('\n')
      for (strip in lists.second) text.append("strip ").append(strip).append('\n')
    }
    text.append("## windows\n").append(windows.joinToString("\n")).append('\n')
    text.append("## settings pages\n").append(pages.joinToString("\n")).append('\n')
    Files.writeString(J3Paths.home().resolve("plugin-entries.txt"), text)
  }
  return "loaded=${loaded.filterKeys { it in setOf("com.intellij.java", "org.jetbrains.kotlin", "PythonCore") }} " +
         "taken=${taken.map { "${it.key}:${it.value.first.size}/${it.value.second.size}" }} windows=${windows.size} available=${windows.count { it.endsWith("=available") }} " +
         "settingsPages=${pages.size} heapAfterGc=${heap}MB uptime=${java.lang.management.ManagementFactory.getRuntimeMXBean().uptime / 1000}s; list in plugin-entries.txt"
}

/** The fixture of the plugin languages, beside the others in the fixture repository: an interface with two implementations and a file that uses them, per language. */
private val PLUGIN_FIXTURE: Map<String, String> = mapOf(
  "java/src/main/java/shop/store/Store.java" to "package shop.store;\n\npublic interface Store {\n  void save(String id);\n}\n",
  "java/src/main/java/shop/store/DiskStore.java" to "package shop.store;\n\npublic class DiskStore implements Store {\n  public void save(String id) {}\n}\n",
  "java/src/main/java/shop/store/MemoryStore.java" to "package shop.store;\n\npublic class MemoryStore implements Store {\n  public void save(String id) {}\n\n  public void save(int id) {}\n}\n",
  "java/src/main/java/shop/app/Main.java" to "package shop.app;\n\nimport shop.store.DiskStore;\nimport shop.store.MemoryStore;\nimport shop.store.Store;\n\npublic class Main {\n" +
    "  static int helper() { return 1; }\n\n  public static void main(String[] args) {\n    Store s = new DiskStore();\n    s.save(\"a\");\n    new MemoryStore().save(\"b\");\n    System.out.println(s);\n    helper();\n  }\n}\n",
  "kotlin/src/main/kotlin/shop/store/Store.kt" to "package shop.store\n\ninterface Store {\n  fun save(id: String)\n}\n\nclass DiskStore : Store {\n  override fun save(id: String) {}\n}\n\nfun newStore(): Store = DiskStore()\n",
  "kotlin/src/main/kotlin/shop/app/Main.kt" to "package shop.app\n\nimport shop.store.DiskStore\nimport shop.store.newStore\n\nfun helper() = 1\n\nfun main() {\n  val s = newStore()\n  s.save(\"a\")\n  DiskStore().save(\"b\")\n  println(s)\n  helper()\n}\n",
  "python/pyproject.toml" to "[project]\nname = \"shop\"\n",
  "python/src/shop/__init__.py" to "",
  "python/src/shop/store.py" to "class Store:\n    def save(self, id):\n        pass\n\n\ndef new_store():\n    return Store()\n",
  "python/src/shop/app.py" to "from shop.store import Store, new_store\n\n\ndef helper():\n    return 1\n\n\ns = new_store()\nStore().save(\"b\")\nprint(s)\nhelper()\n",
)

/** Writes the fixture of the plugin languages into the fixture repository [folder] once, and commits it. False when it could not be written. */
private fun pluginFixture(folder: Path): Boolean {
  if (PLUGIN_FIXTURE.keys.all { Files.isRegularFile(folder.resolve(it)) }) return true
  if (listOf("java", "kotlin", "python").any { Files.exists(folder.resolve(it)) }) return false
  for ((path, text) in PLUGIN_FIXTURE) {
    Files.createDirectories(folder.resolve(path).parent)
    Files.writeString(folder.resolve(path), text)
  }
  return git(folder, "add", "-A", "-f", "java", "kotlin", "python") && git(folder, "commit", "-q", "-m", "plugin languages fixture")
}

/** The click tables of the plugin languages: in [Click.file], on [Click.needle], and what the click is to come to, as [NavShown.last] says it. */
private val PLUGIN_TABLES: Map<String, List<Click>> = mapOf(
  "code-java" to listOf(
    Click("java/src/main/java/shop/app/Main.java", "DiskStore();", "open line=3 in=DiskStore.java"),
    Click("java/src/main/java/shop/app/Main.java", "save(\"a\")", "open line=4 in=Store.java"),
    Click("java/src/main/java/shop/app/Main.java", "save(\"b\")", "open line=4 in=MemoryStore.java"),
    Click("java/src/main/java/shop/app/Main.java", "Store s", "open line=3 in=Store.java"),
    Click("java/src/main/java/shop/app/Main.java", "helper();", "open line=8 in=Main.java"),
    Click("java/src/main/java/shop/app/Main.java", "println", "say"),
  ),
  "code-kotlin" to listOf(
    Click("kotlin/src/main/kotlin/shop/app/Main.kt", "newStore()\n  s", "open line=11 in=Store.kt"),
    Click("kotlin/src/main/kotlin/shop/app/Main.kt", "save(\"a\")", "open line=4 in=Store.kt"),
    Click("kotlin/src/main/kotlin/shop/app/Main.kt", "DiskStore().save", "open line=7 in=Store.kt"),
    Click("kotlin/src/main/kotlin/shop/app/Main.kt", "helper()\n}", "open line=6 in=Main.kt"),
    Click("kotlin/src/main/kotlin/shop/app/Main.kt", "println", "say"),
  ),
  "code-python" to listOf(
    Click("python/src/shop/app.py", "new_store()\nStore", "open line=6 in=store.py"),
    Click("python/src/shop/app.py", "Store().save", "open line=1 in=store.py"),
    Click("python/src/shop/app.py", "save(\"b\")", "open line=2 in=store.py"),
    Click("python/src/shop/app.py", "helper()\n", "open line=4 in=app.py"),
  ),
)

/**
 * `code-java`, `code-kotlin`, `code-python`: the language's fixture file is opened in a tab, which makes the module
 * of the fixture root; when the platform has read it, each click of the table is pressed as ⌘B presses it
 * ([goToDefinition]) and weighed. Then ⌥F7 and ⌘F12 on the first file, and pictures of the tab (no red, no strip)
 * and of the usages. The line says the counts, the module and the JDK, and how long the first reading took.
 */
private suspend fun codePlugin(project: Project, root: String, command: String): String {
  val table = PLUGIN_TABLES.getValue(command)
  val first = table.first().file
  val plugins = PluginNav.of(project)
  val began = System.currentTimeMillis()
  val (firstEditor, firstFile) = open(project, root, first) ?: return "not run: ${first.substringAfterLast('/')} did not open"
  val language = withContext(Dispatchers.EDT) {
    com.intellij.psi.PsiDocumentManager.getInstance(project).getPsiFile(firstEditor.document)?.language?.id
  }
  // The module is made and the platform reads its files: at most two minutes.
  var waited = 0
  while (waited < 1200) {
    val ready = withContext(Dispatchers.Default) { plugins.lastSync.startsWith("modules=") && !com.intellij.openapi.project.DumbService.isDumb(project) }
    if (ready && waited > 10) break
    delay(100)
    waited++
  }
  val read = System.currentTimeMillis() - began
  var exact = 0; var says = 0; var lists = 0; var nothing = 0
  val wrong = ArrayList<String>()
  for ((index, click) in table.withIndex()) {
    val (editor, file) = open(project, root, click.file) ?: return "not run: a file of the fixture did not open"
    val offset = withContext(Dispatchers.EDT) {
      val text = editor.document.immutableCharSequence
      var at = text.indexOf(click.needle)
      repeat(click.nth) { at = text.indexOf(click.needle, at + 1) }
      at + click.into
    }
    withContext(Dispatchers.EDT) { goToDefinition(project, editor, file, offset, null) }.join()
    delay(500)
    val got = NavShown.last
    when {
      !got.startsWith(click.expect) -> wrong += "${index + 1}:'$got'"
      got.startsWith("open") -> exact++
      got.startsWith("choose") -> lists++
      got.startsWith("say") -> says++
      else -> nothing++
    }
    closePopup()
  }
  val pictures = ArrayList<String>()
  // The tab as it is read: no red, no strip of the plugins over it.
  open(project, root, first)
  delay(1500)
  val strips = withContext(Dispatchers.EDT) {
    val area = com.intellij.openapi.fileEditor.ex.FileEditorManagerEx.getInstanceEx(project).component
    if (area == null) -1 else com.intellij.util.ui.UIUtil.findComponentsOfType(area, com.intellij.ui.EditorNotificationPanel::class.java).count { it.isShowing }
  }
  pictures += picture(project, command.removePrefix("code-") + "-tab")
  // ⌘F12 and ⌥F7 on the first file.
  var structure = "none"
  var usages = "none"
  open(project, root, first)?.let { (editor, file) ->
    withContext(Dispatchers.EDT) { showStructure(project, editor, file) }.join()
    delay(700)
    structure = NavShown.last
    pictures += picture(project, command.removePrefix("code-") + "-structure")
    closePopup()
    val name = table[1].needle.substringBefore('(')
    val offset = withContext(Dispatchers.EDT) { editor.document.immutableCharSequence.indexOf(table[1].needle) }
    withContext(Dispatchers.EDT) { findUsages(project, editor, file, offset) }.join()
    delay(900)
    usages = "$name[${NavShown.last}]"
    pictures += picture(project, command.removePrefix("code-") + "-usages")
  }
  val jdk = when (val state = plugins.jdk) {
    is JdkState.Found -> "jdk ${state.feature}"
    JdkState.None -> "no jdk"
    JdkState.Unknown -> "jdk not asked"
  }
  val modules = withContext(Dispatchers.EDT) { com.intellij.openapi.module.ModuleManager.getInstance(project).modules.count { it.name.startsWith("j3-") } }
  return "$exact exact, $lists lists, $says said, $nothing nothing, ${wrong.size} wrong${if (wrong.isEmpty()) "" else " $wrong"} of ${table.size}; " +
         "language=$language modules=$modules [${plugins.lastSync}] $jdk; read in $read ms; strips=$strips bar='${IndexLineShown.last}'; structure[$structure] usages $usages; " +
         "pictures ${pictures.joinToString(" ")}"
}
