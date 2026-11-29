package j3.ui.panel

/** What the windows of a thread can do for it. Each is the user's click. */
class ThreadPanelActions(
  val openTerminal: () -> Unit = {},
  /** Opens the dialog "Project commands" for the thread. */
  val projectCommands: () -> Unit = {},
  val commit: () -> Unit = {},
  val gitLog: () -> Unit = {},
  val askUsage: () -> Unit = {},
  /** Shows what differs between the snapshot with this number and the folder now. */
  val compareSnapshot: (Int) -> Unit = {},
  /** Asks, and then puts the files back to the snapshot with this number. */
  val restoreSnapshot: (Int) -> Unit = {},
  /** Opens a prose file of the agent's setup as a tab, to be read. Calls the second argument when the file may not be opened any more. */
  val openSetupFile: (j3.setup.SetupFile, () -> Unit) -> Unit = { _, _ -> },
)
