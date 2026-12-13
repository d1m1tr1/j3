package j3.dev

import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.util.ui.UIUtil
import j3.J3Paths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import javax.swing.JButton

/**
 * `home-project-shots`: the two questions of board `HomeProject` in J3 Light and J3 Dark, not shown, as
 * `dev-frame-home-<add|told>-<light|dark>.png`. A temporary folder stands in for the home folder: no project is added,
 * and nothing in the folder is read.
 */
internal suspend fun homeProjectShots(project: Project): String {
  val home = withContext(Dispatchers.IO) { java.nio.file.Files.createTempDirectory(J3Paths.home(), "home-shots") }
  val said = ArrayList<String>()
  try {
    inBothThemes { theme ->
      withContext(Dispatchers.EDT) {
        for ((name, existing) in listOf("add" to false, "told" to true)) {
          val dialog = j3.projects.BroadFolderDialog(project, home.toString(), j3.projects.Broad.HOME, existing, home = home.toString())
          val root = dialog.rootPane
          dialog.window.pack()
          UIUtil.uiTraverser(root).forEach { it.doLayout() }
          val image = BufferedImage(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1), BufferedImage.TYPE_INT_RGB)
          image.createGraphics().also { root.paint(it) }.dispose()
          ImageIO.write(image, "png", J3Paths.home().resolve("dev-frame-home-$name-$theme.png").toFile())
          val buttons = UIUtil.uiTraverser(root).filter(JButton::class.java).map { it.text + (if (it.isDefaultButton) "*" else "") }.toList()
          said += "$name-$theme=${image.width}x${image.height} title=${dialog.title} buttons=$buttons"
          dialog.close(DialogWrapper.CANCEL_EXIT_CODE)
        }
      }
    }
  }
  finally {
    withContext(Dispatchers.IO) { java.nio.file.Files.deleteIfExists(home) }
  }
  return said.joinToString(" ")
}
