package j3.ui.kit

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Upper limits keep long output and many choices scrollable inside the chat panel. */
internal object ChatPanelSize {
  val backgroundWidth = 620.dp
  val stepsHeight = 360.dp
  val outputHeight = 240.dp
  val choicesHeight = 260.dp

  /** The questions of the agent: the most room of the questions and the picture, the picture beside them, and an answer at the end of a line. */
  val questionsHeight = 320.dp
  val questionsLeast = 96.dp

  /** What of a tab the box, the queue, and the head and foot of the card take. */
  val questionsRest = 380.dp
  val questionPicture = 232.dp
  val questionAnswer = 140.dp

  /** A change on GitHub: the most and the least room of its rows and its text, and what of a tab the rest of the card and the box take. */
  val issueText = 360.dp
  val issueLeast = 96.dp
  val issueRest = 390.dp
  val talkWidth = 520.dp
  val talkLabelWidth = 90.dp
}

/** Keep the thread visible behind the dialog that shows background work. */
internal fun chatVeil(mode: KitMode): Color = Color.Black.copy(alpha = if (mode == KitMode.Light) 0.25f else 0.45f)
