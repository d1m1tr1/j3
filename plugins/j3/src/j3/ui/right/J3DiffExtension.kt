package j3.ui.right

import com.intellij.diff.DiffContext
import com.intellij.diff.DiffExtension
import com.intellij.diff.FrameDiffTool
import com.intellij.diff.requests.DiffRequest

/**
 * Tells a diff panel of the right side which viewer it shows, so the panel can read the lines selected in it. It
 * acts only on panels that carry [J3_RIGHT_PANEL]; every other diff of the app is left alone.
 */
internal class J3DiffExtension : DiffExtension() {
  override fun onViewerCreated(viewer: FrameDiffTool.DiffViewer, context: DiffContext, request: DiffRequest) {
    context.getUserData(J3_RIGHT_PANEL)?.invoke(viewer)
  }
}
