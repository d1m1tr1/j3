package j3.update

/*
 * The words of the window of Check for Updates in each state (issue #18, drawing J3Update.png, frames 1 to 8). Pure.
 */

/** How a line of the window is drawn: plain, dim, a tick, a cross, or amber. */
enum class Tone { TEXT, DIM, PASSED, FAILED, AMBER }

/** A fact of the window: its label, its value, the address its value opens (null: none), and the start of the value drawn as code (null: none). */
data class Fact(val label: String, val value: String, val link: String? = null, val code: String? = null)

/**
 * The window in one state: its title, the notes and whether they were cut, its bar (0 to 1), its lines, the link to the
 * switch, its facts, the link at the left of its foot, and its buttons left to right with the blue one.
 */
data class UpdateView(
  val title: String, val facts: List<Fact> = emptyList(), val lines: List<Pair<String, Tone>> = emptyList(), val left: String? = null,
  val buttons: List<String> = emptyList(), val primary: String? = null, val notes: Pair<String, Boolean>? = null, val bar: Float? = null,
  val settingsLink: String? = null,
  /** Over the bar: the release and how far, `j3 0.1.3` and `42%`. */
  val meter: Pair<String, String>? = null,
)

const val CHECK_FOR_UPDATES: String = "Check for Updates"
const val OPEN_ON_GITHUB: String = "Open on GitHub"
const val LATER: String = "Later"
const val DOWNLOAD: String = "Download"
const val CANCEL: String = "Cancel"
const val HIDE: String = "Hide"
const val CLOSE: String = "Close"
const val TRY_AGAIN: String = "Try again"
const val OPEN_INSTALLER: String = "Open installer"
const val SHOW_ALL: String = "Show all"
const val NOTES_CUT: String = "the notes were cut at 20,000 characters"
const val TURN_IT_ON: String = "Turn it on in Settings › Agents"
const val BUILT_BY_HAND: String = "This j3 was built by hand: there is no developer to compare."
const val COULD_NOT_LOOK: String = "j3 could not look for a new version"

/** A size as the drawing writes it: `588 MB`. */
fun sizeWords(bytes: Long): String = "${megabytes(bytes)} MB"

/** The line of the threads at work: null with none. */
fun workingLine(working: Int): String? = when {
  working <= 0 -> null
  working == 1 -> "1 thread is working. Quitting j3 stops it."
  else -> "$working threads are working. Quitting j3 stops them."
}

/** What a screen reader says of a line: whether its proof passed. */
fun lineSaid(line: Pair<String, Tone>): String = when (line.second) {
  Tone.PASSED -> "Passed: ${line.first}"
  Tone.FAILED -> "Failed: ${line.first}"
  else -> line.first
}

/** The button that shows the file in the system's file window. */
fun showButton(os: Os): String = when (os) {
  Os.WINDOWS -> "Show in Explorer"
  Os.LINUX, Os.OTHER -> "Show in Files"
  Os.MAC -> "Show in Finder"
}

/** The reasons of a failed proof that are a read that failed, not a no: the window says them under the proof. */
val FAILED_READS: Set<String> = setOf(MACOS_DID_NOT_ANSWER, OWN_TEAM_UNREAD)

private fun proofLines(proofs: List<ProofResult>): List<Pair<String, Tone>> = proofs.flatMap {
  when (it) {
    is ProofResult.Passed -> listOf(it.proof.line to Tone.PASSED)
    is ProofResult.Failed -> listOfNotNull(it.proof.line to Tone.FAILED, (it.why to Tone.DIM).takeIf { _ -> it.why in FAILED_READS })
    ProofResult.NoTeamOfOwn -> listOf(BUILT_BY_HAND to Tone.AMBER)
  }
}

/** The window for [state]: [own] is j3's version, [working] the threads at work, [now] the time of drawing. */
fun updateView(state: UpdateState, own: String, working: Int, now: Long, os: Os = currentOs()): UpdateView = when (state) {
  UpdateState.Idle -> UpdateView(CHECK_FOR_UPDATES, lines = listOf("Nothing is downloaded now." to Tone.DIM), left = OPEN_ON_GITHUB, buttons = listOf(CLOSE), primary = CLOSE)
  UpdateState.Looking -> UpdateView(CHECK_FOR_UPDATES, lines = listOf("Looking on github.com…" to Tone.DIM), buttons = listOf(CLOSE))
  UpdateState.Off -> UpdateView(
    CHECK_FOR_UPDATES, lines = listOf("Looking for new versions of j3 is off." to Tone.TEXT), settingsLink = TURN_IT_ON, left = OPEN_ON_GITHUB,
    buttons = listOf(CLOSE), primary = CLOSE,
  )
  is UpdateState.Answer -> when (val look = state.look) {
    is Look.Newer -> {
      val v = look.release.version
      val file = look.asset?.first
      when {
        file != null -> UpdateView(
          "j3 $v is available", notes = releaseNotes(look.release.notes),
          facts = listOf(
            Fact("You have", own), Fact("Found at", FOUND_AT, RELEASES_LATEST_PAGE), Fact("File", "${file.name} · ${sizeWords(file.size)}", code = file.name),
            Fact("Checked", j3.settings.agoWords(now - look.at)),
          ),
          left = OPEN_ON_GITHUB, buttons = listOf(LATER, DOWNLOAD), primary = DOWNLOAD,
        )
        look.withoutSum -> UpdateView("j3 $v is available", lines = listOf("GitHub has no checksum of j3 $v for this computer, so j3 does not download it." to Tone.TEXT), left = OPEN_ON_GITHUB, buttons = listOf(CLOSE), primary = CLOSE)
        else -> UpdateView("j3 $v is available", lines = listOf("There is no j3 $v for this computer." to Tone.TEXT), left = OPEN_ON_GITHUB, buttons = listOf(CLOSE), primary = CLOSE)
      }
    }
    is Look.UpToDate -> UpdateView(
      "j3 is up to date",
      facts = listOf(Fact("You have", "${look.own}, the newest"), Fact("Asked", FOUND_AT, RELEASES_LATEST_PAGE), Fact("Checked", j3.settings.agoWords(now - look.at))),
      buttons = listOf(CLOSE), primary = CLOSE,
    )
    is Look.Wait -> UpdateView(COULD_NOT_LOOK, lines = listOf("GitHub asks j3 to wait. Try again in ${look.minutes}m." to Tone.TEXT), left = OPEN_ON_GITHUB, buttons = listOf(CLOSE), primary = CLOSE)
    is Look.Failed -> UpdateView(
      COULD_NOT_LOOK, lines = listOf("${look.host} did not answer. Nothing is wrong with your j3 $own." to Tone.TEXT), left = OPEN_ON_GITHUB,
      buttons = listOf(CLOSE, TRY_AGAIN), primary = TRY_AGAIN,
    )
    Look.NotAVersion -> UpdateView(COULD_NOT_LOOK, lines = listOf("j3 could not read the newest version on GitHub." to Tone.TEXT), left = OPEN_ON_GITHUB, buttons = listOf(CLOSE), primary = CLOSE)
    Look.OwnUnknown -> UpdateView(COULD_NOT_LOOK, lines = listOf("This j3 was built by hand: it has no version to compare." to Tone.TEXT), left = OPEN_ON_GITHUB, buttons = listOf(CLOSE), primary = CLOSE)
  }
  is UpdateState.Downloading -> {
    val done = if (state.size > 0) (state.done.toDouble() / state.size).toFloat().coerceIn(0f, 1f) else 0f
    UpdateView(
      "Downloading j3 ${state.release.version}", bar = done, meter = "j3 ${state.release.version}" to "${(done * 100).toInt()}%",
      lines = listOf("${megabytes(state.done)} of ${sizeWords(state.size)} · from github.com" to Tone.DIM), buttons = listOf(CANCEL, HIDE), primary = HIDE,
    )
  }
  is UpdateState.Proving -> UpdateView(
    "Checking j3 ${state.release.version}", bar = 1f, meter = "j3 ${state.release.version}" to "100%", lines = listOf("j3 checks the download…" to Tone.DIM),
    buttons = listOf(CANCEL, HIDE), primary = HIDE,
  )
  is UpdateState.Ready -> {
    val v = state.release.version
    val byHand = state.proofs.any { it == ProofResult.NoTeamOfOwn }
    val note = when (os) {
      Os.WINDOWS -> "On Windows, j3 checks only the checksum." to Tone.DIM
      Os.LINUX, Os.OTHER -> "On Linux, j3 checks only the checksum." to Tone.DIM
      Os.MAC -> null
    }
    val how = if (os == Os.MAC) "Open the installer, quit j3, and drag the new j3 onto Applications. Your threads and settings stay." to Tone.DIM else null
    UpdateView(
      if (byHand) "j3 $v is downloaded" else "j3 $v is ready to install",
      lines = proofLines(state.proofs) + listOfNotNull(note, workingLine(working)?.let { it to Tone.AMBER }, how),
      buttons = if (os == Os.MAC || os == Os.WINDOWS) listOf(showButton(os), OPEN_INSTALLER) else listOf(showButton(os)),
      primary = OPEN_INSTALLER.takeIf { os == Os.MAC || os == Os.WINDOWS },
    )
  }
  is UpdateState.Failed -> {
    val v = state.release?.version
    when {
      // A j3 built by hand is never told "ready", not even "not ready".
      state.proofs.isNotEmpty() -> UpdateView(
        if (ProofResult.NoTeamOfOwn in state.proofs) "j3 $v was not kept" else "j3 $v is not ready to install",
        lines = proofLines(state.proofs) + (state.words to Tone.TEXT), left = OPEN_ON_GITHUB, buttons = listOf(CLOSE), primary = CLOSE,
      )
      state.words == DOWNLOAD_STOPPED -> UpdateView("Downloading j3 $v", lines = listOf(state.words to Tone.TEXT), left = OPEN_ON_GITHUB, buttons = listOf(CLOSE, TRY_AGAIN), primary = TRY_AGAIN)
      v != null -> UpdateView("j3 $v is available", lines = listOf(state.words to Tone.TEXT), left = OPEN_ON_GITHUB, buttons = listOf(CLOSE), primary = CLOSE)
      else -> UpdateView(COULD_NOT_LOOK, lines = listOf(state.words to Tone.TEXT), left = OPEN_ON_GITHUB, buttons = listOf(CLOSE), primary = CLOSE)
    }
  }
}
