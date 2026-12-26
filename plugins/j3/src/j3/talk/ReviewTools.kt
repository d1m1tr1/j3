package j3.talk

/*
 * j3's own tools in a review (#93): a review reads and never acts. What is allowed is a list, and every other tool is refused, so that a new
 * one is refused until its author puts it on the list. What is allowed still needs the settings of the project.
 */

/** What the agent of a review is told when it calls a tool that acts. */
const val REFUSED_IN_REVIEW: String = "Refused: this is a read-only review."

/**
 * The tools that a review may use: they read, or write one line in the review's own chat, which the user presses. `report_findings` is only for a
 * review that the agent of the reviewed thread asked for: any other one is not offered it, and is refused when it calls it.
 */
internal val REVIEW_ALLOWED_TOOLS: Set<String> = setOf(
  TOOL_LIST, TOOL_READ, TOOL_LIST_STARTED, TOOL_UPDATES, TOOL_CONTEXT, TOOL_HISTORY, TOOL_TURN_DIFF, TOOL_LIST_RUNS, TOOL_RUN_RESULT, TOOL_SCOPE,
  TOOL_READ_NOTES, TOOL_FIND_SYMBOL, TOOL_FIND_USAGES, TOOL_FILE_DIAGNOSTICS, TOOL_EDITOR_CONTEXT, TOOL_REVIEW_CONTEXT, TOOL_CHECK_RESULTS,
  TOOL_LIST_ARTIFACTS, TOOL_READ_ARTIFACT, TOOL_COMPARE_PREVIEWS, TOOL_LIST_DECISIONS,
  TOOL_SHOW_ARTIFACT, TOOL_SHOW_FILE, TOOL_SHOW_LOCATION, TOOL_ASK_DECISION, TOOL_ASK_QUESTIONS, TOOL_ISSUE_LIST, TOOL_ISSUE_READ,
  TOOL_REPORT_FINDINGS, "browser_list", "browser_read", "browser_screenshot", "browser_diagnostics",
)

/** The tools that act. Named only so that a test finds a new tool that is on neither list: whatever is not allowed is refused. */
internal val REVIEW_REFUSED_TOOLS: Set<String> = setOf(
  TOOL_START, TOOL_STOP, TOOL_SEND, TOOL_UPDATE_NOTES, TOOL_ADD_NOTE, TOOL_CLAIM, TOOL_REPORT, TOOL_WAIT_FOR, TOOL_STOP_WAITING, TOOL_ISSUE_CHANGE, TOOL_ASK_REVIEWER,
  "browser_open", "browser_click", "browser_type", "browser_press", "browser_scroll", "browser_navigate", "browser_resize",
)

/** Why a thread that [isReview] may not use [tool]; null when it may, as far as this rule goes. */
internal fun reviewRefusal(isReview: Boolean, tool: String): String? = if (isReview && tool !in REVIEW_ALLOWED_TOOLS) REFUSED_IN_REVIEW else null
