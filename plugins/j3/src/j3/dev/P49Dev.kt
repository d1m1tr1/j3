package j3.dev

import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path

/** A side of a commit, with its bytes, as the Git log hands it to the diff. */
private class P49Revision(private val path: com.intellij.openapi.vcs.FilePath, private val bytes: ByteArray, private val hash: String) :
  com.intellij.openapi.vcs.changes.ByteBackedContentRevision {
  override fun getContentAsBytes(): ByteArray = bytes
  override fun getContent(): String = bytes.decodeToString()
  override fun getFile(): com.intellij.openapi.vcs.FilePath = path
  override fun getRevisionNumber(): com.intellij.openapi.vcs.history.VcsRevisionNumber = object : com.intellij.openapi.vcs.history.VcsRevisionNumber {
    override fun asString(): String = hash
    override fun compareTo(other: com.intellij.openapi.vcs.history.VcsRevisionNumber?): Int = hash.compareTo(other?.asString().orEmpty())
  }
  override fun equals(other: Any?): Boolean = other is P49Revision && other.path == path && other.hash == hash
  override fun hashCode(): Int = path.hashCode() * 31 + hash.hashCode()
}

/** A dark-on-transparent SVG: a circle and a bar in [colour]. */
private fun p49Svg(colour: String, head: String = ""): String =
  "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n$head<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"240\" height=\"160\" viewBox=\"0 0 240 160\">" +
  "<circle cx=\"60\" cy=\"80\" r=\"44\" fill=\"$colour\"/><rect x=\"120\" y=\"56\" width=\"96\" height=\"48\" rx=\"8\" fill=\"#1f2328\"/></svg>\n"

/** A licence comment of more than 1024 bytes, as some SVGs carry before `<svg`. */
private val P49_LICENCE = "<!--\n" + (1..30).joinToString("") { "  Licensed under the terms of the licence, line $it of the notice.\n" } + "-->\n"

private fun p49Png(colour: java.awt.Color): ByteArray {
  val image = java.awt.image.BufferedImage(160, 120, java.awt.image.BufferedImage.TYPE_INT_ARGB)
  val graphics = image.createGraphics()
  graphics.color = colour
  graphics.fillOval(20, 10, 100, 100)
  graphics.dispose()
  return java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(image, "png", it) }.toByteArray()
}

/**
 * `p49 log-picture` (issue #49, dev home only): in the dev repository an SVG, an SVG with a licence comment of more
 * than 1 KiB before `<svg`, and a PNG are added, changed and removed in three commits, so that no file of theirs is on
 * disk. For each, the diff of the middle commit is made as the Git log makes it (the platform's producer from the bytes
 * of a commit) and opened in a tab, and its newer side is opened as Open Repository Version opens it. Each line says the
 * class of the file of a side, the platform's editors for it in order, the viewer of the diff and what the tab shows:
 * j3's picture panels and their words, or text editors. An SVG's diff is also opened in the diff's binary viewer.
 * Frames: `dev-frame-p49-<diff|binary|version>-<svg|long|png>-<light|dark>.png`.
 */
internal suspend fun p49LogPicture(project: Project, repository: String, frame: suspend (String) -> Unit): String {
  val dir = "pics/p49"
  val files = listOf("logo.svg" to "svg", "licensed.svg" to "long", "dot.png" to "png")
  // The PNG and the unlicensed SVG represent the same two revisions of the sample image.
  fun logoColor(round: Int) = if (round == 1) "#3b6fd8" else "#d8503b"
  fun bytesOf(name: String, round: Int): ByteArray = when (name) {
    "logo.svg" -> p49Svg(logoColor(round)).toByteArray()
    "licensed.svg" -> p49Svg(if (round == 1) "#2e9e5b" else "#8a3bd8", P49_LICENCE).toByteArray()
    else -> p49Png(java.awt.Color.decode(logoColor(round)))
  }
  val (parent, commit) = withContext(Dispatchers.IO) {
    val folder = Path.of(repository)
    fun git(vararg args: String) = j3.git.runGit(repository, "-c", "user.name=j3", "-c", "user.email=j3@example.invalid", "-c", "commit.gpgsign=false", *args,
                                                extraEnvironment = mapOf("GIT_CONFIG_GLOBAL" to "/dev/null", "GIT_CONFIG_NOSYSTEM" to "1"))
    if (git("log", "--format=%H", "--grep=^p49: change$", "-n", "1").output.isEmpty()) {
      Files.createDirectories(folder.resolve(dir))
      val paths = files.map { "$dir/${it.first}" }.toTypedArray()
      for (round in 1..2) {
        for ((name, _) in files) Files.write(folder.resolve("$dir/$name"), bytesOf(name, round))
        git("add", "--", *paths); git("commit", "-q", "-m", if (round == 1) "p49: add" else "p49: change", "--", *paths)
      }
      git("rm", "-q", "--", *paths); git("commit", "-q", "-m", "p49: remove", "--", *paths)
    }
    val change = git("log", "--format=%H", "--grep=^p49: change$", "-n", "1").output
    git("rev-parse", "$change^").output to change
  }
  if (parent.length < 7 || commit.length < 7) return "the commits could not be made"

  suspend fun shows(): String = withContext(Dispatchers.EDT) {
    val component = FileEditorManager.getInstance(project).selectedEditor?.component ?: return@withContext "no tab"
    val pictures = com.intellij.util.ui.UIUtil.findComponentsOfType(component, j3.ui.files.PictureTabPanel::class.java)
    val texts = com.intellij.util.ui.UIUtil.findComponentsOfType(component, com.intellij.openapi.editor.impl.EditorComponentImpl::class.java)
      .count { it.editor.document.textLength > 0 }
    val words = pictures.map { panel ->
      com.intellij.util.ui.UIUtil.findComponentsOfType(panel, javax.swing.JLabel::class.java).mapNotNull { it.text?.takeIf { t -> t.isNotBlank() } }.joinToString("/")
    }
    "pictures=${pictures.size}$words textEditors=$texts"
  }
  fun providers(file: VirtualFile): String =
    com.intellij.openapi.fileEditor.ex.FileEditorProviderManager.getInstance().getProviderList(project, file).map { it.editorTypeId }.toString()

  val said = ArrayList<String>()
  // Each tab is opened in each theme anew: a tab drawn before a change of theme is not what the user sees.
  inBothThemes { theme -> for ((name, short) in files) {
    val path = "$dir/$name"
    val filePath = com.intellij.vcsUtil.VcsUtil.getFilePath(Path.of(repository, path), false)
    val (was, now) = withContext(Dispatchers.IO) {
      j3.git.runGit(repository, "show", "$parent:$path").stdout to j3.git.runGit(repository, "show", "$commit:$path").stdout
    }
    val before = P49Revision(filePath, was, parent)
    val after = P49Revision(filePath, now, commit)
    val change = com.intellij.openapi.vcs.changes.Change(before, after)
    val producer = com.intellij.openapi.vcs.changes.actions.diff.ChangeDiffRequestProducer.create(project, change)
    if (producer == null) { if (theme == "light") said += "$name: no diff"; continue }
    // The file of a side as the diff makes it, and the editors the platform has for it.
    val side = withContext(Dispatchers.IO) {
      val request = producer.process(com.intellij.openapi.util.UserDataHolderBase(), com.intellij.openapi.progress.EmptyProgressIndicator())
      (request as? com.intellij.diff.requests.ContentDiffRequest)?.contents?.lastOrNull()
    }
    val sideFile = (side as? com.intellij.diff.contents.FileContent)?.file
    val sideLine = if (sideFile == null) "side=${side?.javaClass?.simpleName}" else
      "side=${sideFile.javaClass.simpleName} temp=${sideFile.getUserData(com.intellij.diff.util.DiffUtil.TEMP_FILE_KEY)} providers=${providers(sideFile)}"
    val chain = com.intellij.diff.chains.SimpleDiffRequestChain.fromProducer(producer)
    val diffFile = object : com.intellij.diff.editor.ChainDiffVirtualFile(chain, "Repository Diff") {
      override fun getEditorTabName(project: Project, editors: List<com.intellij.openapi.fileEditor.FileEditor>): String = "Repository Diff: ${filePath.name}"
    }
    withContext(Dispatchers.EDT) { com.intellij.diff.editor.DiffEditorTabFilesManager.getInstance(project).showDiffFile(diffFile, true) }
    delay(3000)
    val diffShows = shows() + withContext(Dispatchers.EDT) {
      val processor = (FileEditorManager.getInstance(project).getSelectedEditor(diffFile) as? com.intellij.diff.editor.DiffEditorViewerFileEditor)?.editorViewer as? com.intellij.diff.impl.DiffRequestProcessor
      val contents = (processor?.activeRequest as? com.intellij.diff.requests.ContentDiffRequest)?.contents?.map { content ->
        content.javaClass.simpleName + ((content as? com.intellij.diff.contents.FileContent)?.file?.let { "(${it.javaClass.simpleName} providers=${providers(it)})" } ?: "")
      }
      " viewer=${processor?.activeViewer?.javaClass?.simpleName} contents=$contents"
    }
    frame("p49-diff-$short-$theme")
    withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).closeFile(diffFile) }
    // An SVG has text, so the diff shows its text first; the diff's binary viewer, picked in its toolbar, shows the sides' editors.
    val binaryShows = if (!name.endsWith(".svg")) "" else {
      val binaryChain = com.intellij.diff.chains.SimpleDiffRequestChain.fromProducer(producer)
      binaryChain.putUserData(com.intellij.diff.util.DiffUserDataKeysEx.FORCE_DIFF_TOOL, com.intellij.diff.tools.binary.BinaryDiffTool.INSTANCE)
      val binaryFile = object : com.intellij.diff.editor.ChainDiffVirtualFile(binaryChain, "Repository Diff") {
        override fun getEditorTabName(project: Project, editors: List<com.intellij.openapi.fileEditor.FileEditor>): String = "Repository Diff: ${filePath.name}"
      }
      withContext(Dispatchers.EDT) { com.intellij.diff.editor.DiffEditorTabFilesManager.getInstance(project).showDiffFile(binaryFile, true) }
      delay(3000)
      val shown = shows() + withContext(Dispatchers.EDT) {
        val processor = (FileEditorManager.getInstance(project).getSelectedEditor(binaryFile) as? com.intellij.diff.editor.DiffEditorViewerFileEditor)?.editorViewer as? com.intellij.diff.impl.DiffRequestProcessor
        " viewer=${processor?.activeViewer?.javaClass?.simpleName}"
      }
      frame("p49-binary-$short-$theme")
      withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).closeFile(binaryFile) }
      " binary[$shown]"
    }
    // Open Repository Version: the newer side as a file of its own.
    val version = com.intellij.openapi.vcs.vfs.ContentRevisionVirtualFile.create(after)
    withContext(Dispatchers.EDT) { com.intellij.openapi.fileEditor.OpenFileDescriptor(project, version).navigate(true) }
    delay(3000)
    val versionShows = shows()
    val versionEditor = withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).getSelectedEditor(version)?.javaClass?.simpleName }
    frame("p49-version-$short-$theme")
    withContext(Dispatchers.EDT) { FileEditorManager.getInstance(project).closeFile(version) }
    if (theme == "light") said += "$name: diff[$sideLine shows ${diffShows}]$binaryShows version[providers=${providers(version)} editor=$versionEditor shows $versionShows]"
  } }
  return "commit=${commit.take(7)} " + said.joinToString(" | ")
}
