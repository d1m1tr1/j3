package j3.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.intellij.ui.RoundedLineBorder
import java.awt.BorderLayout
import javax.swing.BorderFactory
import javax.swing.JComponent
import javax.swing.JPanel

/** A group of related settings. The caller supplies the space between rows. */
@Composable
fun SettingsCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
  val shape = RoundedCornerShape(KitRadius.dp.card)
  Column(
    modifier.fillMaxWidth().background(Kit.colors.surfaceIsland, shape)
      .border(KitSpace.stroke, Kit.colors.borderStrong, shape).padding(KitSpace.dp.s4),
    content = content,
  )
}

@Composable
fun SettingsDivider() {
  Box(Modifier.fillMaxWidth().padding(vertical = KitSpace.dp.s4).height(KitSpace.stroke).background(Kit.colors.border))
}

/** Put a related control below its explanation when there is little space. */
@Composable
fun SettingsRow(title: String, note: String, control: @Composable () -> Unit) {
  val words: @Composable (Modifier) -> Unit = { modifier ->
    Column(modifier, verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s0_5)) {
      BasicText(title, style = Kit.type.body.copy(color = Kit.colors.ink))
      if (note.isNotEmpty()) BasicText(note, style = Kit.type.secondary.copy(color = Kit.colors.inkMuted))
    }
  }
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    if (maxWidth < (Kit.size.controlH * 16).dp) {
      Column(verticalArrangement = Arrangement.spacedBy(KitSpace.dp.s2)) {
        words(Modifier.fillMaxWidth())
        control()
      }
    }
    else {
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(KitSpace.dp.s4), verticalAlignment = Alignment.CenterVertically) {
        words(Modifier.weight(1f))
        Box { control() }
      }
    }
  }
}

/** Use the same outline and inset around native controls. */
internal fun settingsCard(content: JComponent): JPanel = JPanel(BorderLayout()).apply {
  val pad = KitSwing.space(KitSpace.s4)
  background = KitSwing.color(KitColor.SurfaceIsland)
  border = BorderFactory.createCompoundBorder(
    RoundedLineBorder(KitSwing.color(KitColor.BorderStrong), KitSwing.space(KitRadius.card * 2), KitSwing.space(1)),
    BorderFactory.createEmptyBorder(pad, pad, pad, pad),
  )
  add(content, BorderLayout.CENTER)
}
