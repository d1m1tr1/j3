package j3.dev

import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.util.ui.UIUtil
import j3.J3Paths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.awt.Component
import java.awt.image.BufferedImage
import javax.imageio.ImageIO

private fun picture(component: Component, name: String) {
  val image = BufferedImage(component.width.coerceAtLeast(1), component.height.coerceAtLeast(1), BufferedImage.TYPE_INT_RGB)
  image.createGraphics().also { component.paint(it) }.dispose()
  ImageIO.write(image, "png", J3Paths.home().resolve(name).toFile())
}

/** Runs [draw] in J3 Light and in J3 Dark, and puts the theme back. */
private suspend fun inBothThemes(draw: suspend (String) -> Unit) {
  val laf = com.intellij.ide.ui.LafManager.getInstance()
  val before = withContext(Dispatchers.EDT) { laf.currentUIThemeLookAndFeel }
  try {
    for ((theme, name) in listOf(j3.ui.J3_LIGHT to "light", j3.ui.J3_DARK to "dark")) {
      withContext(Dispatchers.EDT) { laf.installedThemes.firstOrNull { it.id == theme }?.let { laf.setCurrentLookAndFeel(it, false); laf.updateUI() } }
      delay(3500)
      draw(name)
    }
  }
  finally {
    withContext(NonCancellable + Dispatchers.EDT) { if (before != null) { laf.setCurrentLookAndFeel(before, false); laf.updateUI() } }
  }
}

/** `about-shots`: the dialog About in J3 Light and J3 Dark, not shown, as `dev-frame-about-<light|dark>.png`. */
internal suspend fun aboutShots(project: Project): String {
  val sizes = ArrayList<String>()
  inBothThemes { theme ->
    withContext(Dispatchers.EDT) {
      val dialog = j3.settings.J3AboutDialog(project)
      val form = dialog.contentPane
      form.size = form.preferredSize
      UIUtil.uiTraverser(form).forEach { it.doLayout() }
      picture(form, "dev-frame-about-$theme.png")
      sizes += "${form.width}x${form.height}"
      dialog.close(DialogWrapper.CANCEL_EXIT_CODE)
    }
  }
  return "version=${j3.J3Version.shown} sizes=$sizes"
}
