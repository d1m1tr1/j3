package j3.ui.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.style.TextOverflow

/**
 * The mark of a part that takes what is dragged over it: the 2 px ring inside [shape], and [words] on the accent at
 * the bottom right. Null [words]: the part has a place of its own for its [KitDropTag]. It lies over the part and moves
 * nothing. The part draws it only while a drop would land there.
 */
@Composable
fun BoxScope.KitDropMark(words: String?, shape: Shape) {
  Box(Modifier.matchParentSize().kitFocusRing(true, shape).padding(KitSpace.dp.s1), contentAlignment = Alignment.BottomEnd) {
    if (words != null) KitDropTag(words)
  }
}

/** The [words] on the accent that say what a drop does. */
@Composable
fun KitDropTag(words: String) {
  BasicText(
    words,
    Modifier.background(Kit.colors.accent, RoundedCornerShape(KitRadius.dp.control)).padding(horizontal = KitSpace.dp.s1_5),
    style = Kit.type.secondary.copy(color = Kit.colors.inkOnAccent), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
  )
}
