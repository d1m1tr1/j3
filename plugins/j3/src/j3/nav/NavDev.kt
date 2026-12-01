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

/** The dev commands of navigation: `nav-boards`, `code-go`, `code-php`, `code-ts`, `code-usages`. */
internal val NAV_DEV_COMMANDS = setOf("nav-boards", "code-go", "code-php", "code-ts", "code-usages", "code-moved")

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
  val folder = withContext(Dispatchers.IO) { fixture() } ?: return "not run: this is not the dev home, or its folder nav-fixture could not be made"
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
    val asks = listOf(Click("go/store/store.go", "Save(id", ""), Click("php/src/Store/Repo.php", "save(", ""), Click("ts/src/repo.ts", "save(o", ""))
    val said = ArrayList<String>()
    for (ask in asks) {
      val (editor, file) = open(project, root, ask.file) ?: return "not run: ${ask.file.substringBefore('/')} file did not open"
      val offset = withContext(Dispatchers.EDT) { editor.document.immutableCharSequence.indexOf(ask.needle) }
      withContext(Dispatchers.EDT) { findUsages(project, editor, file, offset) }.join()
      delay(600)
      said += ask.file.substringBefore('/') + "[" + NavShown.last + "]"
    }
    val shown = project.service<UsagesShown>()
    val name = picture(project, "usages")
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
           "other project in front: off='$off' added=$elsewhere; $files; pictures $name $box $offPicture"
  }

  if (command == "code-moved") return codeMoved(project, nav, folder, root) + "; $files"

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
        val title = withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).selectedFiles.firstOrNull()?.let { vendoredTitle(it.name, nav.engine.place(it.path)?.second) != null } }
        pictures += picture(project, "go-vendored")
        extra += " vendoredTab=$title"
      }
      open(project, root, "go/store/big.go")
      delay(1500)
      val strip = withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).selectedTextEditor?.headerComponent != null }
      pictures += picture(project, "go-not-indexed")
      extra += " strip=$strip bar='${IndexLineShown.last}' capNotices=${IndexLineShown.notices}"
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
