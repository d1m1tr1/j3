package j3.ui.chat

/** How the button `Stop` is drawn: its [text], whether a press does something, and the [tip] that says why not. */
data class StopLook(val text: String, val enabled: Boolean, val tip: String?)

/**
 * The look of `Stop`. While its entries are stopping ([stopping]; at most 5 + 3 s, #79) it reads `Stopping…` and
 * takes no press. Else it takes a press only in a thread with no turn that runs ([turnRuns]) and no message in the
 * queue ([queued]): the stop asks the agent by a message of the user, and it must not wait behind another one.
 */
fun stopLook(turnRuns: Boolean, queued: Boolean, stopping: Boolean): StopLook = when {
  stopping -> StopLook("Stopping…", false, null)
  turnRuns -> StopLook("Stop", false, "Stop the turn first")
  queued -> StopLook("Stop", false, "Send or remove the queued messages first")
  else -> StopLook("Stop", true, null)
}
