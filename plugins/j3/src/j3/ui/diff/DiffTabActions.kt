package j3.ui.diff

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.project.DumbAwareAction
import j3.palette.PalettePopup

/** The diff tab that the focus of the event is in, or null. */
internal fun focusedDiffTab(e: AnActionEvent): DiffTab? =
  generateSequence(e.getData(PlatformCoreDataKeys.CONTEXT_COMPONENT)) { it.parent }.firstNotNullOfOrNull { it as? DiffTab }

internal fun focusInDiffTab(e: AnActionEvent): Boolean = focusedDiffTab(e) != null

/**
 * The next changed file, or the one before, in a diff tab. The key is the key of the next and the previous thread:
 * it goes to a file only while a diff tab has the focus ([keyGoesToFile]). From the palette it reaches the diff tab
 * that is in front.
 */
internal abstract class NeighbourFileAction(private val forward: Boolean) : DumbAwareAction() {
  override fun getActionUpdateThread() = ActionUpdateThread.EDT

  private fun tab(e: AnActionEvent): DiffTab? =
    focusedDiffTab(e) ?: e.project?.takeIf { e.place == PalettePopup.PLACE }?.getService(DiffTabs::class.java)?.front()

  override fun update(e: AnActionEvent) {
    val tab = tab(e)
    e.presentation.isVisible = tab != null
    e.presentation.isEnabled = tab?.hasFile(forward) == true
  }

  override fun actionPerformed(e: AnActionEvent) {
    tab(e)?.takeIf { it.hasFile(forward) }?.goToFile(forward)
  }
}

internal class NextFileAction : NeighbourFileAction(true)
internal class PreviousFileAction : NeighbourFileAction(false)
