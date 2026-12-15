package j3.ui.kit

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import org.jetbrains.jewel.ui.component.CheckboxRow

/** The platform's checkbox (Jewel's), with its label in `secondary` `ink` (TurnDiff's Viewed). */
@Composable
fun KitCheckbox(label: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
  CheckboxRow(label, checked, onChange, modifier, enabled = enabled, textStyle = Kit.type.secondary.copy(color = if (enabled) Kit.colors.ink else Kit.colors.inkSubtle))
}
