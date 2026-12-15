package j3.ui.kit

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import j3.ui.RowFact

/** The words of a show-more row: "Show 12 more". */
fun showMoreWords(count: Int): String = "Show $count more"

/** A row of a list that shows [count] more rows: a down chevron and "Show 12 more" in `inkMuted` (`ink` under the pointer). */
@Composable
fun ShowMore(count: Int, onShow: () -> Unit, modifier: Modifier = Modifier, inList: RowShown? = null) {
  val state = rememberRowShown()
  val over = state.shown().over
  val ink = if (over) Kit.colors.ink else Kit.colors.inkMuted
  KitRow(
    AnnotatedString(showMoreWords(count)), modifier, lead = { FoldChevron(true, ink) }, strong = over, factTone = RowFact.QUIET,
    inList = inList, onClick = onShow, state = state,
  )
}
