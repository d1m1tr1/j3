package j3.dev

import j3.ui.kit.KitSwing
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.sun.net.httpserver.HttpServer
import j3.J3Paths
import j3.update.Asset
import j3.update.J3UpdateDev
import j3.update.J3UpdatesService
import j3.update.Look
import j3.update.Os
import j3.update.Proof
import j3.update.ProofResult
import j3.update.Release
import j3.update.UpdateState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.image.BufferedImage
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

// Frame 5 captures just the two update switches.
private const val SWITCHES_WIDTH = 600
private const val SWITCHES_HEIGHT = 190

/*
 * The dev command of part 44 (issue #18), `p44 j3-update`: dev home only. A release server of the run on 127.0.0.1
 * stands in for GitHub; the downloads go to a folder of the run under /tmp; the proofs' programs are a fake runner. No
 * request leaves this machine, nothing is written to ~/Downloads, no image is mounted and nothing is opened.
 */

/** The size of the image the server of the run serves. */
private const val P44_SIZE = 8 * 1024 * 1024

/** The notes of the release: those of the drawing, then enough lines to be cut at 20,000 characters. */
private val P44_NOTES = buildString {
  append("**New**\n\n- A message that you send with Enter while only subagents run goes to the agent at once.\n")
  append("- Check for Updates finds new versions of j3 and checks them before you get them.\n")
  append("- Remove from j3 takes a project out of j3, and keeps its folder and threads.\n\n")
  append("**Changed**\n\n- Stop asks first when it would also stop a running subagent.\n- Settings › Agents shows where j3 found the newest version of each agent.\n\n")
  append("**Fixed**\n\n- Send now stopped a running subagent.\n- A long command line no longer hid the Send button.\n\n")
  append("![a picture](https://example.invalid/p.png) <b>no tags</b> [a plain link](http://example.invalid)\n\n")
  repeat(400) { append("- Line $it of the long notes of this release, to fill the box.\n") }
}

/** The fake `codesign` and `spctl` of the run: a whole signature of team [team], notarized. */
private fun p44Runner(team: String) = j3.update.Runner { command, _ ->
  when {
    command[0] == j3.update.CODESIGN && command[1] == "--verify" -> 0 to "valid on disk"
    command[0] == j3.update.CODESIGN -> 0 to "Authority=Developer ID Application: The developer ($team)\nTeamIdentifier=$team"
    else -> 0 to "accepted\nsource=Notarized Developer ID"
  }
}

/**
 * `p44 j3-update` (issue #18, drawing `J3Update.png`): in J3 Light and J3 Dark, presses Check for Updates through the
 * action id (as the macOS app menu does) and draws the window of the release that the server of the run offers (frame
 * 1), the download half way (2), the proven file (3, a team of its own), the same with a j3 built by hand (8), the window
 * with the switch off (6); and from made-up states the frames that the server cannot make: up to date, no answer (4),
 * the switch row (5), the failures (7) and Windows (8). `p44-<frame>-<light|dark>.png` in the dev home. Says the hosts
 * the run asked, and that its folder under /tmp is gone with no `.part` in it.
 */
@OptIn(ExperimentalPathApi::class)
internal suspend fun p44J3Update(project: Project): String {
  // A download or a proven file of this app's own is left alone: the run needs the service to itself.
  val start = J3UpdatesService.getInstance().updates.state.value
  if (start is UpdateState.Downloading || start is UpdateState.Proving || start is UpdateState.Ready) return "the updates are busy (${start.javaClass.simpleName}), nothing was done"
  val said = ArrayList<String>()
  val bytes = ByteArray(P44_SIZE) { (it * 131 + 7).toByte() }
  val hex = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
  val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
  val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
  server.executor = java.util.concurrent.Executors.newCachedThreadPool()
  val base = "http://127.0.0.1:${server.address.port}"
  val download = "$base/d1m1tr1/j3/releases/download/v0.1.3"
  val answer = kotlinx.serialization.json.buildJsonObject {
    put("html_url", kotlinx.serialization.json.JsonPrimitive("https://github.com/d1m1tr1/j3/releases/tag/v0.1.3"))
    put("tag_name", kotlinx.serialization.json.JsonPrimitive("v0.1.3"))
    put("draft", kotlinx.serialization.json.JsonPrimitive(false))
    put("prerelease", kotlinx.serialization.json.JsonPrimitive(false))
    put("body", kotlinx.serialization.json.JsonPrimitive(P44_NOTES))
    put("assets", kotlinx.serialization.json.buildJsonArray {
      add(kotlinx.serialization.json.buildJsonObject {
        put("name", kotlinx.serialization.json.JsonPrimitive("j3-aarch64.dmg")); put("size", kotlinx.serialization.json.JsonPrimitive(P44_SIZE))
        put("browser_download_url", kotlinx.serialization.json.JsonPrimitive("$download/j3-aarch64.dmg")); put("digest", kotlinx.serialization.json.JsonPrimitive("sha256:$hex"))
      })
      val line = "$hex *j3-aarch64.dmg\n"
      add(kotlinx.serialization.json.buildJsonObject {
        put("name", kotlinx.serialization.json.JsonPrimitive("j3-aarch64.dmg.sha256")); put("size", kotlinx.serialization.json.JsonPrimitive(line.length))
        put("browser_download_url", kotlinx.serialization.json.JsonPrimitive("$download/j3-aarch64.dmg.sha256"))
      })
    })
  }.toString()
  server.createContext("/") { exchange ->
    asked += exchange.requestURI.path
    try {
      val path = exchange.requestURI.path
      val body = when {
        path == "/repos/d1m1tr1/j3/releases/latest" -> answer.toByteArray()
        path.endsWith("/j3-aarch64.dmg.sha256") -> "$hex *j3-aarch64.dmg\n".toByteArray()
        path.endsWith("/j3-aarch64.dmg") -> null
        else -> ByteArray(0)
      }
      if (body != null) {
        exchange.sendResponseHeaders(if (path.endsWith("/latest") || path.endsWith(".sha256")) 200 else 404, body.size.toLong())
        exchange.responseBody.use { it.write(body) }
      }
      else {
        // The image, slowly: 8 MB in about 6 s, so that the window can be drawn half way.
        exchange.sendResponseHeaders(200, bytes.size.toLong())
        exchange.responseBody.use { out ->
          var at = 0
          while (at < bytes.size) {
            val n = minOf(256 * 1024, bytes.size - at)
            out.write(bytes, at, n)
            out.flush()
            at += n
            Thread.sleep(180)
          }
        }
      }
    }
    catch (_: Exception) {
    }
    finally {
      exchange.close()
    }
  }
  server.start()
  val folder = Files.createTempDirectory(Path.of("/tmp"), "j3-p44-")
  val settings = j3.settings.J3SettingsService.getInstance()
  val lookBefore = settings.values.value.j3VersionLook
  val updates = J3UpdatesService.getInstance().updates
  HostsAsked.install()
  J3UpdateDev.address = "$base/repos/d1m1tr1/j3/releases/latest"
  J3UpdateDev.downloads = folder
  J3UpdateDev.own = "0.1.2"
  J3UpdateDev.requireHttps = false
  J3UpdateDev.runner = p44Runner("ABCDE12345")
  J3UpdateDev.team = "ABCDE12345"
  suspend fun <T> ui(block: suspend () -> T): T = withContext(Dispatchers.EDT) { block() }
  suspend fun waitFor(ms: Long, what: (UpdateState) -> Boolean): UpdateState? = withTimeoutOrNull(ms) { updates.state.first(what) }
  try {
    settings.change { it.copy(j3VersionLook = true) }
    inBothThemes { theme ->
      // The press of the macOS app menu: the action of this id, whoever it is now.
      val action = com.intellij.openapi.actionSystem.ActionManager.getInstance().getAction(j3.update.CHECK_FOR_UPDATE_ID)
      if (theme == "light") said += "action=${action?.javaClass?.name}"
      ui {
        val frame = com.intellij.openapi.wm.WindowManager.getInstance().getFrame(project)
        com.intellij.openapi.actionSystem.ActionManager.getInstance().tryToExecute(action!!, java.awt.event.MouseEvent(frame, java.awt.event.MouseEvent.MOUSE_CLICKED, System.currentTimeMillis(), 0, 0, 0, 1, false), frame, null, true)
      }
      val found = waitFor(20_000) { it is UpdateState.Answer }
      if (theme == "light") said += "look=${(found as? UpdateState.Answer)?.look?.javaClass?.simpleName}"
      delay(1500)
      said += "1-$theme=" + drawOpen("p44-1-available-$theme")
      // Download, as its button does: the window is open.
      ui { updates.download(); j3.update.showProgressWhileDownloading(project) }
      waitFor(20_000) { it is UpdateState.Downloading && it.done > P44_SIZE / 3 }
      said += "2-$theme=" + drawOpen("p44-2-downloading-$theme")
      val ready = waitFor(60_000) { it is UpdateState.Ready || it is UpdateState.Failed }
      delay(1200)
      said += "3-$theme=" + drawOpen("p44-3-ready-$theme")
      if (theme == "light") said += "ready=${(ready as? UpdateState.Ready)?.let { "${it.file.fileName} ${it.proofs.map { p -> p.javaClass.simpleName }}" } ?: ready}"
      // Built by hand: the file goes, the next press looks again, and the proofs have no team of their own.
      // Only a file of the run's own folder is deleted.
      (ready as? UpdateState.Ready)?.file?.takeIf { it.startsWith(folder) }?.let { withContext(Dispatchers.IO) { Files.deleteIfExists(it) } }
      J3UpdateDev.team = null
      ui { j3.update.showUpdateWindow(project) }
      waitFor(20_000) { it is UpdateState.Answer }
      ui { updates.download() }
      val byHand = waitFor(60_000) { it is UpdateState.Ready || it is UpdateState.Failed }
      delay(1200)
      said += "8-$theme=" + drawOpen("p44-8-byhand-$theme")
      if (theme == "light") said += "byHand=${(byHand as? UpdateState.Ready)?.proofs?.map { it.javaClass.simpleName }}"
      (byHand as? UpdateState.Ready)?.file?.takeIf { it.startsWith(folder) }?.let { withContext(Dispatchers.IO) { Files.deleteIfExists(it) } }
      J3UpdateDev.team = "ABCDE12345"
      // The switch off: nothing is asked.
      settings.change { it.copy(j3VersionLook = false) }
      val before = asked.size
      ui { j3.update.showUpdateWindow(project) }
      waitFor(10_000) { it == UpdateState.Off }
      delay(1200)
      said += "6-$theme=" + drawOpen("p44-6-off-$theme")
      if (theme == "light") said += "offAsked=${asked.size - before}"
      settings.change { it.copy(j3VersionLook = true) }
      ui { closeOpen() }
      // The frames from made-up states.
      val release = (found as? UpdateState.Answer)?.look?.let { (it as? Look.Newer)?.release }
      if (release != null) for ((name, state, os) in madeUp(release)) said += "$name-$theme=" + drawPreview(project, state, os, "p44-$name-$theme")
      said += "5-$theme=" + drawSwitch("p44-5-switch-$theme")
    }
    val parts = withContext(Dispatchers.IO) { Files.list(folder).use { list -> list.map { it.fileName.toString() }.toList() } }
    said += "left=$parts"
    said += "serverAsked=${asked.map { it.substringAfterLast('/') }.distinct()}"
  }
  finally {
    withContext(NonCancellable) {
      runCatching { updates.cancel() }
      ui { closeOpen() }
      J3UpdateDev.address = null
      J3UpdateDev.downloads = null
      J3UpdateDev.own = null
      J3UpdateDev.requireHttps = true
      J3UpdateDev.runner = null
      J3UpdateDev.team = null
      settings.change { it.copy(j3VersionLook = lookBefore) }
      server.stop(0)
      (server.executor as? java.util.concurrent.ExecutorService)?.shutdownNow()
      withContext(Dispatchers.IO) { runCatching { folder.deleteRecursively() } }
    }
  }
  said += "folderGone=${!Files.exists(folder)} hostsAsked=${HostsAsked.asked()}"
  return said.joinToString(" ")
}

/** The made-up states of the frames that the server of the run does not make: name, state, system. */
private fun madeUp(release: Release): List<Triple<String, UpdateState, Os>> {
  val asset = j3.update.assetFor(release, Os.MAC, "aarch64")
  val now = System.currentTimeMillis()
  val file = Path.of("/tmp/j3-p44-made-up/j3-0.1.3.exe")
  return listOf(
    Triple("4-uptodate", UpdateState.Answer(Look.UpToDate("0.1.3", now)), Os.MAC),
    Triple("4-noanswer", UpdateState.Answer(Look.Failed("github.com")), Os.MAC),
    Triple("7-proof", UpdateState.Failed(release, j3.update.proofFailedWords(Proof.SIGNATURE), listOf(ProofResult.Passed(Proof.CHECKSUM), ProofResult.Failed(Proof.SIGNATURE, "Another developer signed it."))), Os.MAC),
    Triple("7-nofile", UpdateState.Answer(Look.Newer(release, null, now)), Os.MAC),
    Triple("7-room", UpdateState.Failed(release, j3.update.noRoomWords(release.version, 588_995_614), asset = asset), Os.MAC),
    Triple("7-wait", UpdateState.Answer(Look.Wait(14)), Os.MAC),
    Triple("7-stopped", UpdateState.Failed(release, j3.update.DOWNLOAD_STOPPED, asset = asset), Os.MAC),
    Triple("8-windows", UpdateState.Ready(release, file, listOf(ProofResult.Passed(Proof.CHECKSUM))), Os.WINDOWS),
  )
}

/** The open window of Check for Updates, drawn to `<name>.png` in the dev home: its own content, as it is now. */
private suspend fun drawOpen(name: String): String = withContext(Dispatchers.EDT) {
  val window = java.awt.Window.getWindows().filterIsInstance<javax.swing.JDialog>().firstOrNull { it.isShowing && it.title == j3.update.CHECK_FOR_UPDATES } ?: return@withContext "no window"
  drawComponent(window.rootPane, name)
}

/** Closes the window of Check for Updates when it is open. */
private fun closeOpen() {
  java.awt.Window.getWindows().filterIsInstance<javax.swing.JDialog>().filter { it.isShowing && it.title == j3.update.CHECK_FOR_UPDATES }.forEach { dialog ->
    DialogWrapper.findInstance(dialog.rootPane)?.close(DialogWrapper.CANCEL_EXIT_CODE) ?: dialog.dispose()
  }
}

private fun drawComponent(component: javax.swing.JComponent, name: String): String {
  com.intellij.util.ui.UIUtil.uiTraverser(component).forEach { it.doLayout() }
  val image = BufferedImage(component.width.coerceAtLeast(1), component.height.coerceAtLeast(1), BufferedImage.TYPE_INT_RGB)
  val graphics = image.createGraphics()
  component.paint(graphics)
  graphics.dispose()
  // A window not shown can be packed higher than its body: the empty ground under the body is cut off.
  val ground = image.getRGB(image.width - 1, image.height - 1)
  val last = (image.height - 1 downTo 0).firstOrNull { y -> (0 until image.width).any { x -> image.getRGB(x, y) != ground } } ?: (image.height - 1)
  val cut = image.getSubimage(0, 0, image.width, minOf(image.height, last + 17))
  ImageIO.write(cut, "png", J3Paths.home().resolve("$name.png").toFile())
  return "${cut.width}x${cut.height}"
}

/** The window of Check for Updates showing the made-up [state] on [os], packed and not shown; drawn to `<name>.png`. */
private suspend fun drawPreview(project: Project, state: UpdateState, os: Os, name: String): String {
  val dialog = withContext(Dispatchers.EDT) { j3.update.J3UpdateWindow(project, J3UpdatesService.getInstance().updates, state to os).also { it.window.pack() } }
  return try {
    // Compose measures itself at its first drawing; the window takes that height, and the picture is of the next.
    delay(900)
    withContext(Dispatchers.EDT) { drawComponent(dialog.rootPane, name) }
    delay(900)
    withContext(Dispatchers.EDT) { drawComponent(dialog.rootPane, name) }
  }
  finally {
    withContext(NonCancellable + Dispatchers.EDT) { dialog.close(DialogWrapper.CANCEL_EXIT_CODE) }
  }
}

/** The two switches of Settings › Agents (frame 5), drawn alone from the page's own content: nothing is asked. */
private suspend fun drawSwitch(name: String): String {
  val panel = withContext(Dispatchers.EDT) {
    j3.ui.j3ComposePanel {
      j3.settings.AgentsPageContent(
        emptyList(), 0, j3.settings.AgentsPageActions(press = { _, _ -> }, add = {}, dismiss = {}),
        look = true, j3Look = true, tab = j3.settings.AgentTab.UPDATES,
      )
    }.also { it.preferredSize = java.awt.Dimension(KitSwing.space(SWITCHES_WIDTH), KitSwing.space(SWITCHES_HEIGHT)) }
  }
  // Packed and never shown: a Compose panel draws only when it is in a window.
  val window = withContext(Dispatchers.EDT) { javax.swing.JWindow().apply { contentPane.add(panel); pack() } }
  return try {
    delay(900)
    withContext(Dispatchers.EDT) { drawComponent(panel, name) }
    delay(400)
    withContext(Dispatchers.EDT) { drawComponent(panel, name) }
  }
  finally {
    withContext(NonCancellable + Dispatchers.EDT) { window.dispose() }
  }
}
