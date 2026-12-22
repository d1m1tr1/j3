package j3.ui.chat

import j3.ui.details.detailsText

/** How the button `Stop` is drawn: its [text], whether a press does something, and the [tip] that says why not. */
data class StopLook(val text: String, val enabled: Boolean, val tip: String?)

/**
 * The look of `Stop`. While its entries are stopping ([stopping]; at most 5 + 3 s, #79) it reads `Stopping…` and
 * takes no press. Else it takes a press only in a thread with no turn that runs ([turnRuns]) and no message in the
 * queue ([queued]): the stop asks the agent by a message of the user, and it must not wait behind another one. With none that anybody can stop ([cannot]) it takes no press either.
 */
fun stopLook(turnRuns: Boolean, queued: Boolean, stopping: Boolean, cannot: Boolean = false): StopLook = when {
  stopping -> StopLook(detailsText("live.state.stopping"), false, null)
  turnRuns -> StopLook(detailsText("live.stop"), false, detailsText("live.stop.turn"))
  queued -> StopLook(detailsText("live.stop"), false, detailsText("live.stop.queued"))
  cannot -> StopLook(detailsText("live.stop"), false, detailsText("live.stop.cannot"))
  else -> StopLook(detailsText("live.stop"), true, null)
}
