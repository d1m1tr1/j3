package j3.dev

import j3.setup.SetupGroup
import j3.setup.SetupGroupView
import j3.setup.SetupRow
import j3.threads.DocState
import j3.ui.details.AgentRow
import j3.ui.details.CommandRow
import j3.ui.details.DetailsFacts
import j3.ui.details.DocumentRow
import j3.ui.details.FactRow
import j3.ui.details.FactStyle
import j3.ui.details.NeedsYou
import j3.ui.details.Now
import j3.ui.details.ProjectFacts
import j3.ui.details.RepoRow
import j3.ui.details.Setup
import j3.ui.details.SnapRow
import j3.ui.details.Snapshots
import j3.ui.details.TaskProgress
import j3.ui.details.Tone
import j3.ui.details.UsageFacts
import j3.ui.details.Workspace

/** One state of the Details window for the states sheet: what it is called, what it shows, and the blocks that are folded. */
internal class DetailsSample(val name: String, val facts: DetailsFacts, val folded: Set<String>, val height: Int)

/**
 * The four states of the Details boards, with the words of the boards, and one with long words in every place. No
 * thread, file or agent stands behind them: the sheet draws them as they are.
 */
internal fun detailsSamples(): List<DetailsSample> {
  fun group(group: SetupGroup, rows: List<SetupRow>, count: Int = rows.size, note: String? = null) = SetupGroupView(group, group.title, count, rows, collapsed = false, note = note)
  val file = java.nio.file.Path.of("/dev/null/SKILL.md")
  val groups = listOf(
    group(SetupGroup.INSTRUCTIONS, listOf(SetupRow("CLAUDE.md", source = "Project", file = file), SetupRow("AGENTS.md", source = "Project", file = file), SetupRow("CLAUDE.md", source = "User", file = file))),
    group(SetupGroup.SKILLS, listOf(
      SetupRow("brainstorming", "Before any creative work: find out what is wanted", "Plugin superpowers", file),
      SetupRow("test-driven-development", "Write the test first, watch it fail", "Plugin superpowers", file),
      SetupRow("release-notes", "Draft notes from the commits since the last tag", "Project", file),
      SetupRow("clean-code-comments", "Find comments that say nothing or mislead", "User", file),
      SetupRow("systematic-debugging", "Find the cause before proposing a fix", "Plugin superpowers", file),
    ) + (1..7).map { SetupRow("skill-$it", "One more skill", "User", file) }),
    group(SetupGroup.COMMANDS, (1..9).map { SetupRow("/command-$it") }),
    group(SetupGroup.PLUGINS, listOf(SetupRow("superpowers", "7.0.2", "8 skills · 3 subagents"), SetupRow("codex", "1.4.0", "1 subagent · 2 commands"))),
    group(SetupGroup.MCP, listOf(SetupRow("github", source = "Project"), SetupRow("postgres", source = "Project")), note = j3.setup.MCP_NOTE),
    group(SetupGroup.HOOKS, listOf(SetupRow("PreToolUse", source = "User settings"), SetupRow("Stop", source = "Plugin codex"))),
    group(SetupGroup.SUBAGENTS, listOf(SetupRow("reviewer", "Reviews a change against the plan", "Project", file), SetupRow("codex-rescue", "Hands a check or a fix to Codex", "Plugin codex", file),
                                       SetupRow("planner", "Writes the plan", "Project", file), SetupRow("explorer", "Reads the code", "Project", file))),
  )
  val setup = Setup("Claude", groups, setOf("superpowers:brainstorming", "superpowers:test-driven-development"), listOf(".claude/settings.local.json", "CLAUDE.local.md"),
                    j3.ui.details.setupSummary(groups), cli = "claude", folder = java.nio.file.Path.of("/dev/null"))
  val thread = listOf(FactRow("Agent", "Claude"), FactRow("Model", "Opus"), FactRow("Mode", "Supervised", "· Normal"), FactRow("Started", "today 18:02"), FactRow("Turns", "3"), FactRow("Label", "none", style = FactStyle.DIM))
  val main = DetailsFacts(
    title = "Fix paste into the composer", threadId = "sample",
    needsYou = NeedsYou("p", "Run", "./gradlew test", "in the worktree", "2m", "allow", "reject"),
    workspace = Workspace(
      listOf(FactRow("Project", "j3", dot = 1), FactRow("Place", "Worktree", "of j3"), FactRow("Branch", "j3/paste-fix", "from main · 2 ahead", FactStyle.MONO),
             FactRow("Folder", "~/.j3/worktrees/j3/paste-fix", style = FactStyle.PATH)),
      "/w", listOf(CommandRow("dev", "npm run dev · :5173", 1), CommandRow("test", "./gradlew test", null)), summary = "worktree · j3/paste-fix",
    ),
    now = Now("turn 3 · 6m", TaskProgress("Task 3 of 7 · Write the failing test", "Task 3 of 7", 36), listOf(
      AgentRow("a", "Codex check", "the paste handler", "2m", Tone.RUNNING, null, check = true),
      AgentRow("b", "Superpowers", "code reviewer", "", Tone.QUIET, null),
      AgentRow("c", "Codex check", "3 findings", "turn 2", Tone.QUIET, "findings", check = true),
    ), 0, listOf("brainstorming", "test-driven-development"), "Task 3 of 7 · 1 check running", skillsCaption = "Used this turn"),
    documents = listOf(DocumentRow("Paste images from the clipboard: plan", "docs/plans/2026-11-29-paste.md", 2, DocState.THERE),
                       DocumentRow("Paste images: design", "docs/specs/2026-11-29-paste.md", 1, DocState.THERE)),
    setup = setup,
    usage = UsageFacts(42, "84k", "of 200k", emptyList(), "/usage", "context 84k of 200k",
                       listOf(FactRow("This turn", "not reported", style = FactStyle.DIM), FactRow("Thread", "$0.42", "· 3 turns"))),
    snapshots = Snapshots(listOf(SnapRow(3, "Turn 3", "before “add the test”", "6m"), SnapRow(2, "Turn 2", "before “write the plan”", "31m"), SnapRow(1, "Start", "the worktree as made", "1h")), 0, null, null),
    thread = thread, started = true,
  )
  val quiet = DetailsFacts(
    title = "New thread", threadId = "sample",
    workspace = Workspace(listOf(FactRow("Project", "j3", dot = 1), FactRow("Place", "This checkout", "· main"), FactRow("Folder", "~/XcodeProjects/j3", style = FactStyle.PATH)),
                          "/p", emptyList(), commandsNote = j3.ui.details.NO_COMMANDS, canSetUp = true, summary = "this checkout · main"),
    setup = setup.copy(missing = emptyList(), used = emptySet()),
    thread = thread.take(3) + FactRow("Started", "not yet", style = FactStyle.DIM) + thread.last(), footer = j3.ui.details.QUIET_FOOTER,
  )
  val none = DetailsFacts(
    title = "j3 · 3 repositories", footer = j3.ui.details.NONE_FOOTER,
    project = ProjectFacts("sintick", "/p", "~/GolandProjects/sintick", "2 working", "· 1 needs you · 5 done", listOf(
      RepoRow("backend", "main", indent = false, dim = false), RepoRow("libs/proto", "detached at 3f2a9c1", indent = true, dim = false),
      RepoRow("libs/later", "not initialised", indent = true, dim = true), RepoRow("web", "feat/demo", indent = false, dim = false),
    ), listOf(CommandRow("dev", "make dev", null)), canEdit = true),
  )
  val longWords = "a-very-long-name-that-does-not-end-before-the-edge-of-the-window-and-then-goes-on-for-a-while-longer"
  val long = main.copy(
    title = longWords,
    needsYou = NeedsYou("p", "Run", "./gradlew :plugins:j3:test --tests j3.ui.details.DetailsStateTest --info --stacktrace --no-daemon", "in the worktree", "1h 12m", "allow", "reject"),
    workspace = main.workspace!!.copy(
      rows = listOf(FactRow("Project", longWords, dot = 2), FactRow("Place", "Worktree", "of $longWords"), FactRow("Branch", "j3/$longWords", "from release/2026.3 · 12 ahead · 3 behind", FactStyle.MONO),
                    FactRow("Folder", "~/.j3/worktrees/$longWords/$longWords", style = FactStyle.PATH)),
      commands = listOf(CommandRow(longWords, "npm run $longWords -- --watch", 1), CommandRow("t", "x", null)), note = "12 uncommitted files · 3 commits not saved elsewhere",
    ),
    now = main.now!!.copy(
      progress = TaskProgress("Task 3 of 70 · $longWords", "Task 3 of 70", 4),
      rows = listOf(AgentRow("a", longWords, longWords, "needs you", Tone.ASK, null), AgentRow("b", "Codex check", "12 findings", "turn 2", Tone.QUIET, "f", check = true),
                    AgentRow("c", "Explore", "", "failed", Tone.FAILED, null)),
      more = 22, earlier = "22 checks earlier in the thread", skills = listOf(longWords, "tdd", "brainstorming", "writing-plans", "verification-before-completion"),
    ),
    documents = listOf(DocumentRow(longWords, "docs/$longWords/$longWords.md", 12, DocState.REMOVED), DocumentRow("Plan", "docs/plan.md", 1, DocState.UNKNOWN)),
    snapshots = Snapshots(listOf(SnapRow(3, "Turn 30", "before “$longWords”", "12d")), 4, "Not while a turn runs.", "Not while a turn runs."),
    usage = UsageFacts(97, "194k", "of 200k", listOf("Weekly limit reached · resets in 3d 4h"), "/usage", "context 194k of 200k",
                       listOf(FactRow("This turn", "not reported", style = FactStyle.DIM), FactRow("Thread", "$12.42", "· 9 turns"))),
  )
  val all = setOf("WORKSPACE", "NOW", "USAGE", "SNAPSHOTS")
  // The heights of the boards: a foot stands at the bottom of its window.
  return listOf(DetailsSample("main", main, setOf("SETUP"), 1240), DetailsSample("setup", main.copy(needsYou = null, documents = emptyList(), thread = emptyList()), all, 1240),
                DetailsSample("quiet", quiet, setOf("SETUP"), 560), DetailsSample("none", none, emptySet(), 560), DetailsSample("long words", long, setOf("SETUP"), 1500))
}

/** A thread with a shared document, a picture and a related conversation for the compact panel preview. */
internal fun threadDetailsSample(): DetailsFacts {
  val base = detailsSamples().first().facts
  val docs = listOf(
    DocumentRow("0.1.6.md", ".github/release-notes/0.1.6.md", 38, DocState.THERE),
    DocumentRow("Tools for agents working in j3", "docs/tools.md", 34, DocState.THERE),
    DocumentRow("PLATFORM_EDITS.md", "plugins/j3/PLATFORM_EDITS.md", 15, DocState.THERE),
    DocumentRow("Packaged browser checks", "docs/browser.md", 14, DocState.THERE),
  )
  return base.copy(
    needsYou = null,
    activity = j3.ui.details.ActivityHeader("Working", j3.ui.kit.DotState.Working, "turn 39", "Checking the packaged browser in j3"),
    now = Now("turn 39 · 8m", null, emptyList(), 0, emptyList(), "Checking the browser",
              talked = j3.threads.Talked("other", "#48 · Coordinate Changes, tools and dialogs", received = 2)),
    workspace = Workspace(
      listOf(FactRow("Workspace", "Default"), FactRow("Project", "j3", dot = 1), FactRow("Place", "This checkout"),
             FactRow("Folder", "~/XcodeProjects/j3", style = FactStyle.PATH)),
      "/dev/null/j3", listOf(CommandRow("Test", "./bazel.cmd test //plugins/j3:j3-tests_test", null),
                             CommandRow("Build", "./bazel.cmd build //plugins/j3:j3", null)), checkoutBranch = "main",
    ),
    setup = base.setup?.copy(agent = "Codex", missing = emptyList()),
    notes = j3.ui.details.NotesRow("6 decisions · 1 open", "6 decisions · 1 open", true, listOf("Test the signed build before release.")),
    documents = docs,
    artifacts = j3.ui.details.detailsArtifacts(j3.artifacts.artifactsOf(listOf(j3.artifacts.ArtifactFacts(
      "sample", "Details", documents = docs.take(2).map { j3.artifacts.FileFacts(it.path, it.title, it.turn) },
      pictures = listOf(j3.artifacts.FileFacts("docs/design/Bars.png", "", 32)), folder = "/dev/null/j3",
    )))),
  )
}
