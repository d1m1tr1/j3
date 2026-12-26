package j3.ui.windows

import j3.ui.right.ChangeScope

/** The side of the j3 window a tool window is docked to. */
enum class Anchor { LEFT, RIGHT, BOTTOM }

/**
 * Where a tool window goes. A window at the bottom has its button in the bottom group of the left stripe, and in the
 * bottom group of the right stripe when it is [secondary]. [weight] is its share of the window's width or height.
 */
data class Placement(val anchor: Anchor, val secondary: Boolean, val order: Int, val visible: Boolean, val weight: Float)

/** Share of a 1440 px window that the boards give the Threads and Files windows (270 px). */
private const val LEFT_WEIGHT = 0.19f

/** Share of a 1440 px window that the boards give the Changes and Details windows (360 px). */
private const val RIGHT_WEIGHT = 0.25f

/** The platform's own share for a docked window. */
private const val BOTTOM_WEIGHT = 0.33f

/** The tool windows of the j3 window, as the boards draw them. [id] is the platform's id; [title] is what the stripe says. */
enum class J3Window(val id: String, val title: String, val anchor: Anchor, val secondary: Boolean, val order: Int, val visible: Boolean = false) {
  THREADS("Threads", "Threads", Anchor.LEFT, false, 0, visible = true),
  FILES("Files", "Files", Anchor.LEFT, false, 1),

  /** What the agents made, in one place (board `Artifacts`): after Files. */
  ARTIFACTS("Artifacts", "Artifacts", Anchor.LEFT, false, 2),

  /** The pull requests of the project in front, through the user's own `gh` (board `Pulls`): after Artifacts, off until opened. */
  PULLS("j3.Pulls", "Pull requests", Anchor.LEFT, false, 3),
  TERMINAL("j3.Terminal", "Terminal", Anchor.BOTTOM, false, 0),

  /** The platform's Version Control window. */
  GIT_LOG("Version Control", "Git log", Anchor.BOTTOM, false, 1),

  /** The usages of a name (board `Usages`): beside Terminal and Git log. On its stripe once there is a result to show. */
  USAGES("j3.Usages", "Usages", Anchor.BOTTOM, false, 2),
  CHANGES("Changes", "Changes", Anchor.RIGHT, false, 0, visible = true),

  /** The plan of the thread in front. On its stripe only while that thread has a plan, and never opened by j3. */
  PLAN("Plan", "Plan", Anchor.RIGHT, false, 1),
  DETAILS("Details", "Details", Anchor.RIGHT, false, 2),

  /** The platform's Notifications window. */
  NOTIFICATIONS("Notifications", "Notifications", Anchor.BOTTOM, true, 0);

  val placement: Placement
    get() = Placement(anchor, secondary, order, visible, when (anchor) {
      Anchor.LEFT -> LEFT_WEIGHT
      Anchor.RIGHT -> RIGHT_WEIGHT
      Anchor.BOTTOM -> BOTTOM_WEIGHT
    })

  /** The window the boards draw right before this one on its stripe; null for the first, and in a bottom group, which the platform counts the other way. */
  val drawnAfter: J3Window?
    get() = if (anchor == Anchor.BOTTOM) null else entries.firstOrNull { it.anchor == anchor && it.secondary == secondary && it.order == order - 1 }

  companion object {
    fun of(id: String): J3Window? = entries.firstOrNull { it.id == id }
  }
}

/**
 * The order number the platform has for [window]. The platform counts the buttons of the bottom group of a stripe
 * from the bottom up; [J3Window.order] counts every group from the top down, as the boards are read.
 */
fun platformOrder(window: J3Window): Int {
  if (window.anchor != Anchor.BOTTOM) return window.order
  return J3Window.entries.count { it.anchor == Anchor.BOTTOM && it.secondary == window.secondary } - 1 - window.order
}

/** The place of each of [windows], which are tool window ids. Null for a window that the j3 window does not show. */
fun layoutFor(windows: List<String>): Map<String, Placement?> = windows.associateWith { J3Window.of(it)?.placement }

/** What the j3 window does with a tool window. */
enum class WindowRule {
  /** One of the windows of the boards. */
  PLACED,

  /** It stays reachable from j3's own buttons and from "More tool windows", and has no button on a stripe. */
  OFF_STRIPE,

  /** The j3 window does not have it. */
  UNAVAILABLE,
}

/** The platform's commit window. The Commit… button of Changes opens it until j3 commits itself. */
const val COMMIT_WINDOW = "Commit"

fun windowRule(id: String): WindowRule = when {
  J3Window.of(id) != null -> WindowRule.PLACED
  id == COMMIT_WINDOW -> WindowRule.OFF_STRIPE
  else -> WindowRule.UNAVAILABLE
}

/** Goes up when the places of the windows change. The layout of a version is applied once to a saved layout. */
const val LAYOUT_VERSION = 2

/** Whether the layout was not applied yet to a window layout saved under the version [saved]. */
/**
 * Whether the window of the workspace [workspaceId] keeps its own record of the windows placed: every workspace but
 * Default, whose record stays the app's, as it was before workspaces.
 */
fun layoutPerWindow(workspaceId: String?): Boolean = workspaceId != null && workspaceId != j3.workspaces.DEFAULT_ID

fun needsLayout(saved: Int?): Boolean = saved == null || saved < LAYOUT_VERSION

/**
 * The windows among [registered] that get their place now. Each window is placed once per layout version: [placed]
 * are the ones that had theirs under [saved]. A window that the platform registers later is placed when it comes.
 */
fun toPlace(saved: Int?, placed: Set<String>, registered: List<String>): List<String> {
  val done = if (needsLayout(saved)) emptySet() else placed
  return registered.filter { J3Window.of(it) != null && it !in done }
}

/**
 * The numbers in the row of a stripe after the window [new] came to it later than the others, whose numbers are
 * [actual] as the user has them. It goes right behind [after], the window the boards draw before it; where that one
 * is not on the stripe, to [fallback], its number on the boards. What stands there or behind moves one on. Only the
 * numbers that change are given: the order the user gave the others among themselves is kept.
 */
fun insertedOrders(actual: Map<String, Int>, new: String, after: String?, fallback: Int): Map<String, Int> {
  val at = after?.let { actual[it] }?.plus(1) ?: fallback
  return mapOf(new to at) + actual.filter { it.key != new && it.value >= at }.mapValues { it.value + 1 }
}

/** Where a window stands: its stripe, and its number in the row as the platform counts it. */
data class Standing(val anchor: Anchor, val secondary: Boolean, val order: Int)

/** The place of a window that came after the layout was applied: its stripe, and the numbers in the row of that stripe that change, its own among them. */
data class LaterPlace(val anchor: Anchor, val secondary: Boolean, val orders: Map<String, Int>)

/**
 * Where [window] goes when it comes after the layout was applied. [standing] is where the windows that were placed
 * before it stand now, as the user has them. It stands beside the window the boards draw before it
 * ([J3Window.drawnAfter]), on whatever stripe the user put that one: right behind it, and what stands behind moves
 * one on ([insertedOrders]). In a bottom group the platform counts from the bottom up, so there it takes the number
 * of that window, which moves on with the rest. With no such window standing anywhere, it goes to its own stripe
 * and its number of the boards. A window of a bottom group of its own has its number of the boards, and moves nothing.
 */
fun laterPlace(window: J3Window, standing: Map<String, Standing>): LaterPlace {
  val beside = window.drawnAfter?.id?.takeIf { it != window.id }
  val its = beside?.let { standing[it] }
  val anchor = its?.anchor ?: window.anchor
  val secondary = its?.secondary ?: window.secondary
  if (its == null && window.anchor == Anchor.BOTTOM) return LaterPlace(anchor, secondary, mapOf(window.id to platformOrder(window)))
  val row = standing.filter { it.key != window.id && it.value.anchor == anchor && it.value.secondary == secondary }.mapValues { it.value.order }
  if (its != null && anchor == Anchor.BOTTOM) {
    return LaterPlace(anchor, secondary, mapOf(window.id to its.order) + row.filter { it.value >= its.order }.mapValues { it.value + 1 })
  }
  return LaterPlace(anchor, secondary, insertedOrders(row, window.id, beside.takeIf { its != null }, window.order))
}

/**
 * Whether placing windows says how wide the windows of a stripe are: when the layout saved under [saved] is applied
 * for the first time, or anew. A window that comes later is placed alone and leaves the width the user set.
 */
fun setsStripeWidth(saved: Int?): Boolean = needsLayout(saved)

/** What is read from git and the disk about the folder of the thread in front. */
data class FolderReads(
  /** The changes since the thread started. */
  val sinceStart: Boolean,
  val uncommitted: Boolean,
  val thisTurn: Boolean,
  /** What the branch has that its base lacks: the list of the scope Branch. */
  val branchScope: Boolean,
  /** Which branch the scope Branch compares with, and the commit the folder is at. */
  val branchBase: Boolean,
  /** How the folder's branch stands against the thread's base. */
  val branch: Boolean,
  /** The scripts of `j3.json`, and what the worktree holds that is not saved. */
  val scripts: Boolean,
  val snapshots: Boolean,
  /** The files that are marked as viewed are read, to see whether each is still what it was. */
  val viewed: Boolean = false,
)

/**
 * What the windows that are [shown] need read, with [scope] picked in Changes. A window that is hidden costs no git
 * command and no read of the disk.
 */
fun folderReads(scope: ChangeScope, shown: Set<J3Window>): FolderReads {
  val changes = J3Window.CHANGES in shown
  val details = J3Window.DETAILS in shown
  return FolderReads(
    sinceStart = changes || J3Window.FILES in shown,
    uncommitted = changes && scope == ChangeScope.UNCOMMITTED,
    thisTurn = changes && scope == ChangeScope.THIS_TURN,
    branchScope = changes && scope == ChangeScope.BRANCH,
    branchBase = changes,
    branch = changes || details,
    scripts = details,
    snapshots = details,
    viewed = changes,
  )
}

/**
 * Whether the list since the thread started is read. Files marks its files by it. Changes shows it, and says its
 * count beside the lists of a turn and of what is uncommitted. Changes does not need it while it shows the branch
 * against [branchBase]: with no such branch the scope gives way to Since start ([j3.ui.right.scopeShown]).
 */
fun readsSinceStart(scope: ChangeScope, shown: Set<J3Window>, branchBase: String?): Boolean =
  J3Window.FILES in shown || (J3Window.CHANGES in shown && !(scope == ChangeScope.BRANCH && branchBase != null))

/** The name of the tab of a plain shell: `zsh · paste-fix`, the shell and the name of the folder it starts in. */
fun shellTabName(shell: String, folder: String): String {
  val name = folder.trimEnd('/').substringAfterLast('/')
  return if (name.isEmpty()) shell else "$shell · $name"
}

/** What Changes says in place of a list: with no [thread] in front, and for a thread with no project. Null when it has a list. */
fun changesEmptyText(thread: Boolean, scratch: Boolean, project: String? = null): String? = when {
  !thread && project != null -> "Open a thread of $project to see its changes."
  !thread -> "Open a thread of a project to see its changes."
  scratch -> "This thread has no repository."
  else -> null
}

/**
 * The thread the tool windows are about after the tab in front changed. [threadTab] is the thread of the new tab,
 * when it is a thread's. A file or a diff keeps the thread [before] it. With no tab at all there is none.
 */
fun threadAfterTabChange(before: String?, threadTab: String?, anyTab: Boolean): String? = threadTab ?: if (anyTab) before else null

/** The most characters of a thread's title that a window's header shows beside the window's name. */
private const val HEADER_WORDS = 28

/** [title] as a header shows it: one line, and cut with `…` when it has more than [max] characters. The header is as narrow as its window. */
fun headerWords(title: String, max: Int = HEADER_WORDS): String {
  val line = title.replace(Regex("\\s+"), " ").trim()
  return if (line.length <= max) line else line.take(max - 1).trimEnd() + "…"
}

/** The diff that Changes reads: [key] while the window is [showing], none while it is hidden. */
fun <K> diffWanted(showing: Boolean, key: K?): K? = key.takeIf { showing }

/**
 * The windows that the folder of a thread is read for. A diff tab of the thread that is on screen ([diffTab]) needs
 * what Changes needs: the list of the scope, the branch to compare with, and the marks of the viewed files.
 */
fun windowsRead(shown: Set<J3Window>, diffTab: Boolean): Set<J3Window> = if (diffTab) shown + J3Window.CHANGES else shown

/**
 * The name of the tab of a terminal: the shell, and the title of its [thread] in two words, `zsh · Fix paste`. A
 * terminal that belongs to a [project] and to no thread says the name of the project folder. Fixed when the
 * terminal starts.
 */
fun terminalTabName(shell: String, thread: String?, project: String?): String {
  val words = thread?.trim()?.split(Regex("\\s+"))?.filter { it.isNotEmpty() }?.take(2)?.joinToString(" ")?.takeIf { it.isNotEmpty() }
  val of = words ?: project?.takeIf { thread == null }?.trimEnd('/')?.substringAfterLast('/')?.takeIf { it.isNotEmpty() }
  return if (of == null) shell else "$shell · $of"
}

private const val PROJECT_OWNER = "project:"

/** The owner of the terminals that belong to the project folder [project] and to no thread: they end when j3 closes. */
fun projectOwner(project: String): String = PROJECT_OWNER + project

/** The project folder of an owner that is a project; null for the id of a thread. */
/** What the terminal window says with no terminal open: the folder + starts a shell in, except j3's own ([ownFolder]). */
fun noTerminalText(folder: String?, ownFolder: Boolean): String =
  if (folder == null || ownFolder) "No terminal yet. Press + to start a shell." else "No terminal yet. Press + to start a shell in ${j3.shownFullPath(folder)}."

/** The tip of + when it offers one folder: that folder, except j3's own ([ownFolder]). */
fun newTerminalTip(folder: String, ownFolder: Boolean): String = if (ownFolder) "New terminal" else "New terminal in ${j3.shownFullPath(folder)}"

/** Whether [path] is [folder] or in it, by how both are written: the disk is not asked (for the UI thread). */
fun writtenIn(path: String, folder: String): Boolean {
  val p = path.trimEnd('/')
  val f = folder.trimEnd('/')
  return f.isNotEmpty() && (p == f || p.startsWith("$f/"))
}

fun ownerProject(owner: String): String? = owner.takeIf { it.startsWith(PROJECT_OWNER) }?.removePrefix(PROJECT_OWNER)

/**
 * The owners whose terminals the window lists, among the [owners] that have one, in the order they first opened
 * one. Without [all]: the owner in [front] alone, which is the thread in front, or the project of the filter with
 * no thread in front. With [all], the switch All threads: every owner, those of one project together, the threads
 * before the project's own. [projectOf] gives the project of an owner. A terminal that is not listed is hidden: it
 * runs on, in the folder it started in.
 */
fun shownOwners(owners: List<String>, front: String?, all: Boolean, projectOf: (String) -> String?): List<String> {
  if (!all) return owners.filter { it == front }
  val projects = owners.map(projectOf).distinct()
  return owners.sortedWith(compareBy({ projects.indexOf(projectOf(it)) }, { if (ownerProject(it) != null) 1 else 0 }))
}

/** Whether the tabs carry the colour dot of their project: only when the terminals that are open are of more than one. */
fun terminalDots(projects: Collection<String?>): Boolean = projects.filterNotNull().distinct().size > 1

/** The thread in front, for a new terminal: its folder, its project, and whether it works in a worktree of its own. */
data class TerminalFront(val threadId: String, val folder: String, val project: String, val worktree: Boolean)

/** A folder that a new terminal can start in. [owner] is whose terminal it is then, and [label] what the menu of `+` says. */
data class NewTerminal(val folder: String, val owner: String, val label: String)

/**
 * Where `+` can start a terminal. With a thread in [front]: its folder, and the terminal is the thread's. With none:
 * the project of the [filter], or with no filter each of the [projects], and the terminal is the project's. In a
 * project folder of several repositories ([repos]) the folder comes first and each initialised repository after
 * it. One answer starts at once, several are a menu, and none means there is no folder to start in.
 */
fun newTerminals(front: TerminalFront?, filter: String?, projects: List<String>, repos: Map<String, List<j3.repos.Repo>>): List<NewTerminal> {
  fun name(folder: String) = folder.trimEnd('/').substringAfterLast('/').ifEmpty { folder }
  fun inProject(project: String, owner: String): List<NewTerminal> {
    val inside = repos[project].orEmpty().filter { it.initialised && it.kind != j3.repos.RepoKind.SUBMODULE && it.root != project }
    return listOf(NewTerminal(project, owner, name(project))) + inside.map { NewTerminal(it.root, owner, it.name) }
  }
  val found = when {
    front != null -> if (front.worktree || front.folder != front.project) listOf(NewTerminal(front.folder, front.threadId, name(front.folder))) else inProject(front.project, front.threadId)
    filter != null -> if (filter in projects) inProject(filter, projectOwner(filter)) else emptyList()
    else -> projects.map { NewTerminal(it, projectOwner(it), name(it)) }
  }
  // One folder is no choice: it is said by its path.
  return if (found.size == 1) found.map { it.copy(label = it.folder) } else found
}

/**
 * The terminal whose tab is brought to the front after the tabs were made to fit the [listed] terminals; null to
 * leave the tab that is in front. [wanted] is the terminal that the owner in front shows, and [selected] the
 * terminal of the tab in front. With [all], the switch All threads, a tab the user chose stays in front for as
 * long as it is listed: it may be the terminal of another owner. The one the user [asked] for by itself comes before both.
 */
fun terminalToFront(all: Boolean, selected: Int?, wanted: Int?, listed: List<Int>, asked: Int? = null): Int? = when {
  asked != null && asked in listed -> asked.takeIf { it != selected }
  wanted == null || wanted !in listed || selected == wanted -> null
  all && selected != null && selected in listed -> null
  else -> wanted
}

/**
 * Whether text selected in the terminal of [owner] goes into a message: only for a terminal of a thread, and only
 * into the message of that very thread while its conversation is in [front]. A terminal of a project has no thread.
 */
fun selectionGoesTo(owner: String?, front: String?): Boolean = owner != null && ownerProject(owner) == null && owner == front
