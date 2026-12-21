package j3.palette

import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TurnOutcome
import j3.ui.kit.kitSize
import j3.ui.kit.kitType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PaletteSearchTest {
  private val now = 1_800_000_000_000L

  private fun thread(id: String, title: String, project: String = "/x/postplan", updatedAt: Long = 0, state: ThreadState = ThreadState.IDLE) =
    J3Thread(id, title, project, "replay", null, state, null, 0, updatedAt)

  private fun ids(threads: List<J3Thread>, query: String, limit: Int = 8) = searchThreads(threads, query, limit, now).map { it.threadId }

  @Test
  fun `an empty query gives the most recently updated threads`() {
    val threads = (1..12).map { thread("T$it", "Thread $it", updatedAt = it.toLong()) }
    assertEquals(listOf("T12", "T11", "T10", "T9", "T8", "T7", "T6", "T5"), ids(threads, ""))
    assertEquals(listOf("T12", "T11"), ids(threads, "   ", limit = 2))
  }

  @Test
  fun `a title that starts with the query comes before a word that does, then anywhere in the title, then the project`() {
    val threads = listOf(
      thread("project", "Fix the login page", project = "/x/share-server", updatedAt = 50),
      thread("inside", "Unshare drafts", updatedAt = 40),
      thread("word", "Add share links", updatedAt = 30),
      thread("prefix", "Share links expire", updatedAt = 20),
      thread("none", "Rename a field", updatedAt = 60),
    )
    assertEquals(listOf("prefix", "word", "inside", "project"), ids(threads, "share"))
    // Case does not matter, and blanks around the query do not either.
    assertEquals(listOf("prefix", "word", "inside", "project"), ids(threads, "  SHARE "))
    assertEquals(emptyList<String>(), ids(threads, "nothing like this"))
  }

  @Test
  fun `among equal matches the most recently updated comes first, and the list is capped`() {
    val threads = (1..20).map { thread("T$it", "Share $it", updatedAt = it.toLong()) }
    assertEquals(listOf("T20", "T19", "T18"), ids(threads, "share", limit = 3))
    assertEquals(8, ids(threads, "share").size)
  }

  @Test
  fun `a thread row says its project and its status`() = j3.withTempHome { home ->
    val scratch = home.resolve("scratch/2026-11-27-abc").toString()
    val threads = listOf(
      thread("W", "Share one", state = ThreadState.WORKING, updatedAt = 5),
      thread("A", "Share two", state = ThreadState.WAITING, updatedAt = 4),
      thread("I", "Share three", updatedAt = 3),
      thread("F", "Share four", updatedAt = 2).copy(outcome = TurnOutcome.FAILED, finishedAt = 1),
      thread("S", "Share five", project = scratch, state = ThreadState.SETTLED, updatedAt = 1),
    )
    assertEquals(
      // The status in small letters, as the board writes it.
      listOf("postplan · working", "postplan · approval", "postplan", "postplan · failed", "Scratch · settled"),
      searchThreads(threads, "share", nowMs = now).map { it.detail },
    )
    assertEquals(PaletteItem.ThreadItem("W", "Share one", "postplan · working", j3.ui.ThreadStatus.WORKING), searchThreads(threads, "share one", nowMs = now).single())
    // The project is searched by its name, not by the folders above it.
    assertEquals(emptyList<String>(), ids(threads, "/x"))
    assertEquals(listOf("S"), ids(threads, "scratch"))
  }

  private fun command(id: String, name: String, shortcut: String = "") = PaletteItem.CommandItem(id, name, shortcut)

  @Test
  fun `commands are found by name, a name that starts with the query first`() {
    val commands = listOf(command("j3.NewThread", "New Thread", "⌘N"), command("j3.SettleThread", "Settle Thread"), command("j3.ToggleThreads", "Thread List"),
                          command("j3.FindInThread", "Find in Thread"), command("j3.ToggleTerminal", "Terminal"))
    assertEquals(listOf("j3.ToggleThreads", "j3.NewThread", "j3.SettleThread", "j3.FindInThread"), searchCommands(commands, "thread").map { it.actionId })
    assertEquals(listOf("j3.ToggleTerminal"), searchCommands(commands, "TERM").map { it.actionId })
    assertEquals(listOf("j3.NewThread", "j3.SettleThread"), searchCommands(commands, "", limit = 2).map { it.actionId })
    assertEquals(listOf("j3.ToggleThreads", "j3.NewThread"), searchCommands(commands, "thread", limit = 2).map { it.actionId })
    assertEquals(emptyList<String>(), searchCommands(commands, "delete").map { it.actionId })
  }

  @Test
  fun `only j3's own actions with a name are commands, and not the pieces of the top bar or the palette itself`() {
    assertTrue(isPaletteCommand("j3.NewThread", "New Thread"))
    assertTrue(isPaletteCommand("j3.FindInThread", "Find in Thread"))
    assertFalse(isPaletteCommand("ShowSettings", "Settings…"))
    assertFalse(isPaletteCommand("j3.NewThread", ""))
    assertFalse(isPaletteCommand("j3.NewThread", null))
    for (id in listOf("j3.Project", "j3.Branch", "j3.RunWidget", "j3.StopInBar", "j3.NewThreadInBar", "j3.SearchInBar", "j3.Palette")) assertFalse(isPaletteCommand(id, "Name"), id)
    // An action that works out off the UI thread whether it can run is not asked on the UI thread, and not listed.
    assertFalse(isPaletteCommand("j3.CommentForAgent", "Comment for Agent…", updatesOnUiThread = false))
  }

  @Test
  fun `every item has a key of its own`() {
    val items = listOf(PaletteItem.ThreadItem("A", "t", "d"), PaletteItem.MessageItem("A", "t1-u", "s", "t"), PaletteItem.MessageItem("A", "t1-a", "s", "t"),
                       PaletteItem.MessageItem("B", "t1-u", "s", "t"), PaletteItem.CommandItem("A", "n", ""),
                       PaletteItem.FileItem("A"), PaletteItem.FileItem("a/A"), PaletteItem.TextItem("A", 1, "x", 0..0), PaletteItem.TextItem("A", 2, "x", 0..0),
                       PaletteItem.SettingItem("p", "A", "n", ""), PaletteItem.SettingItem("p", "B", "n", ""))
    assertEquals(items.size, items.map { it.key }.toSet().size)
  }

  // Rewritten for phase 9 (was "the rows are the threads, then the messages, then the commands"): messages are rows
  // of the threads now, and the sections are Threads, Files, Text, Actions.
  @Test
  fun `the rows are the threads with their messages, the files, the text, then the actions, and the selection goes round`() {
    val results = PaletteResults(
      listOf(PaletteItem.ThreadItem("A", "t", "d"), PaletteItem.MessageItem("B", "k", "s", "t")), listOf(PaletteItem.FileItem("a.kt")),
      listOf(PaletteItem.TextItem("a.kt", 3, "x", 0..0)), listOf(command("j3.X", "X"), PaletteItem.SettingItem("p", "s", "Settings › P › S", "on")),
    )
    assertEquals(listOf("thread:A", "message:B:k", "file:a.kt", "text:a.kt:3", "command:j3.X", "setting:s"), results.all.map { it.key })
    assertEquals(1, moveSelection(3, 0, forward = true))
    assertEquals(0, moveSelection(3, 2, forward = true))
    assertEquals(2, moveSelection(3, 0, forward = false))
    // The list got shorter under the selection.
    assertEquals(0, moveSelection(2, 7, forward = true))
    assertEquals(0, moveSelection(0, 0, forward = true))
    assertEquals(0, PaletteResults().all.size)
  }

  // --- Phase 9, Task 1 -----------------------------------------------------------------------------------------------

  @Test
  fun `Tab goes through the scopes round and round, both ways`() {
    val forward = generateSequence(PaletteScope.ALL) { nextScope(it, forward = true) }.take(6).toList()
    assertEquals(listOf(PaletteScope.ALL, PaletteScope.THREADS, PaletteScope.FILES, PaletteScope.TEXT, PaletteScope.ACTIONS, PaletteScope.ALL), forward)
    val back = generateSequence(PaletteScope.ALL) { nextScope(it, forward = false) }.take(6).toList()
    assertEquals(listOf(PaletteScope.ALL, PaletteScope.ACTIONS, PaletteScope.TEXT, PaletteScope.FILES, PaletteScope.THREADS, PaletteScope.ALL), back)
    assertEquals(listOf("All", "Threads", "Files", "Text", "Actions"), PaletteScope.entries.map { it.title })
  }

  @Test
  fun `a thread is searched when it is of the project in front, when the box is ticked, or when nothing is in front`() {
    val here = PaletteWhere("T1", "/x/postplan", "/x/postplan")
    assertTrue(inProject(thread("T2", "same project"), here, allProjects = false))
    assertTrue(inProject(thread("T2", "same project", project = "/x/postplan/"), here, allProjects = false))
    assertFalse(inProject(thread("T3", "other project", project = "/x/other"), here, allProjects = false))
    // A folder whose name only begins the same is another project.
    assertFalse(inProject(thread("T3", "other project", project = "/x/postplan-2"), here, allProjects = false))
    assertTrue(inProject(thread("T3", "other project", project = "/x/other"), here, allProjects = true))
    // Nothing in front: nothing narrows the search.
    assertTrue(inProject(thread("T3", "other project", project = "/x/other"), PaletteWhere(null, null, null), allProjects = false))
    // A thread with no project is of its own folder alone: another one's is another.
    val scratch = PaletteWhere("S1", "/home/scratch/2026-a", "/home/scratch/2026-a")
    assertTrue(inProject(thread("S1", "scratch", project = "/home/scratch/2026-a"), scratch, allProjects = false))
    assertFalse(inProject(thread("S2", "scratch", project = "/home/scratch/2026-b"), scratch, allProjects = false))
    assertFalse(inProject(thread("T2", "project"), scratch, allProjects = false))
  }

  private fun title(id: String) = PaletteItem.ThreadItem(id, "Title $id", "p")
  private fun said(id: String, key: String = "k") = PaletteItem.MessageItem(id, key, "…words…", "Title $id", "p · just now")

  @Test
  fun `the threads found by title come first, then one row for a thread only a message found, and no thread twice`() {
    val rows = threadRows(listOf(title("A"), title("B")), listOf(said("B"), said("C", "k1"), said("C", "k2"), said("D")), limit = 10)
    assertEquals(listOf("thread:A", "thread:B", "message:C:k1", "message:D:k"), rows.map { it.key })
    assertEquals(listOf("thread:A", "thread:B", "message:C:k1"), threadRows(listOf(title("A"), title("B")), listOf(said("B"), said("C", "k1"), said("D")), limit = 3).map { it.key })
    assertEquals(listOf("thread:A"), threadRows(listOf(title("A"), title("B")), listOf(said("C")), limit = 1).map { it.key })
    assertEquals(emptyList<PaletteItem>(), threadRows(listOf(title("A")), listOf(said("C")), limit = 0))
    assertEquals(emptyList<PaletteItem>(), threadRows(emptyList(), emptyList(), limit = 5))
  }

  @Test
  fun `All shows five rows of a section and a single scope fifty, and All does not search the text`() {
    assertEquals(5, limitFor(PaletteScope.ALL))
    for (scope in PaletteScope.entries - PaletteScope.ALL) assertEquals(50, limitFor(scope), "$scope")
    assertEquals(setOf(PaletteSection.THREADS, PaletteSection.SYMBOLS, PaletteSection.FILES, PaletteSection.ACTIONS), searches(PaletteScope.ALL))
    assertEquals(setOf(PaletteSection.THREADS), searches(PaletteScope.THREADS))
    assertEquals(setOf(PaletteSection.FILES), searches(PaletteScope.FILES))
    assertEquals(setOf(PaletteSection.TEXT), searches(PaletteScope.TEXT))
    assertEquals(setOf(PaletteSection.ACTIONS), searches(PaletteScope.ACTIONS))
  }

  @Test
  fun `the match is marked where the query stands, or letter by letter for a name found by its letters in order`() {
    assertEquals(listOf(0..4), highlight("Paste clipboard", "paste"))
    assertEquals(listOf(4..8), highlight("Fix paste into composer", "paste"))
    assertEquals(listOf(8..12), highlight("ComposerPasteTest.kt", " PASTE "))
    // Only the first place.
    assertEquals(listOf(0..1), highlight("abab", "ab"))
    assertEquals(emptyList<IntRange>(), highlight("Rename a field", "paste"))
    assertEquals(emptyList<IntRange>(), highlight("Fix paste", ""))
    assertEquals(emptyList<IntRange>(), highlight("Fix paste", "   "))
    assertEquals(emptyList<IntRange>(), highlight("", "paste"))
    // Letters in order: each letter where it first fits.
    assertEquals(listOf(0..0, 3..3, 11..11), highlight("ComposerPasteTest.kt", "cpt"))
    // Not all the letters are there: nothing is marked.
    assertEquals(emptyList<IntRange>(), highlight("ComposerPasteTest.kt", "cpz"))
    // Codex on Task 1: the halves of a character that takes two places are no letters of their own.
    assertEquals(emptyList<IntRange>(), highlight("\uD83D\uDE01\uD83C\uDE00", "\uD83D\uDE00"))
    assertEquals(listOf(0..1), highlight("\uD83D\uDE00 x", "\uD83D\uDE00"))
  }

  @Test
  fun `how long ago a thread last changed`() {
    val zone = java.time.ZoneId.of("UTC")
    val at = java.time.ZonedDateTime.of(2026, 11, 21, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
    fun before(seconds: Long) = ago(at - seconds * 1000, at, zone)
    assertEquals("just now", before(30))
    assertEquals("just now", before(0))
    // A clock that went back.
    assertEquals("just now", before(-90))
    assertEquals("1 min ago", before(60))
    assertEquals("5 min ago", before(5 * 60))
    assertEquals("59 min ago", before(59 * 60 + 59))
    assertEquals("1 hour ago", before(3600))
    assertEquals("3 hours ago", before(3 * 3600))
    assertEquals("23 hours ago", before(24 * 3600 - 1))
    assertEquals("1 day ago", before(24 * 3600))
    assertEquals("2 days ago", before(2 * 24 * 3600))
    assertEquals("30 days ago", before(30 * 24 * 3600))
    // After thirty days, the day: forty days before 21 November is 12 October.
    assertEquals("12 Oct", before(40 * 24 * 3600))
  }

  private fun sources(threads: List<J3Thread>, hits: List<PaletteItem.MessageItem> = emptyList(), commands: List<PaletteItem.CommandItem> = emptyList()) =
    PaletteSources(threads, { _, limit, only -> hits.filter { it.threadId in only }.distinctBy { it.threadId }.take(limit) }, commands)

  @Test
  fun `a thread whose branch has a pull request says it in its row, as the palette board does`() {
    val withPull = thread("A", "Fix paste into composer", state = ThreadState.SETTLED).copy(pull = j3.pulls.PullRef(45, j3.pulls.PullState.OPEN, false, "u", 1))
    assertEquals("postplan · settled · PR #45", searchThreads(listOf(withPull), "paste", 8, now) { "postplan" }.single().detail)
    assertEquals("postplan · settled", searchThreads(listOf(thread("B", "Paste", state = ThreadState.SETTLED)), "paste", 8, now) { "postplan" }.single().detail)
  }

  @Test
  fun `an archived thread's title, messages and link give no row`() {
    val archived = thread("gone", "Paste: first attempt", updatedAt = now, state = ThreadState.SETTLED).copy(archivedAt = now - 1)
    val kept = thread("kept", "Paste images", updatedAt = now - 1, state = ThreadState.SETTLED)
    val hits = listOf(PaletteItem.MessageItem("gone", "t1-u", "…paste…", "Paste: first attempt"), PaletteItem.MessageItem("kept", "t1-u", "…paste…", "Paste images"))
    val found = searchPalette(PaletteAsk("paste"), PaletteWhere(null, null, null), sources(listOf(archived, kept), hits), now)
    assertEquals(listOf("kept"), found.threads.map { (it as? PaletteItem.ThreadItem)?.threadId ?: (it as PaletteItem.MessageItem).threadId }.distinct())
    assertEquals(emptyList<PaletteItem>(), searchPalette(PaletteAsk("j3://thread/gone"), PaletteWhere(null, null, null), sources(listOf(archived, kept), hits), now).threads)
    // With nothing typed, the threads updated last: not the archived one.
    assertEquals(listOf("kept"), searchPalette(PaletteAsk(""), PaletteWhere(null, null, null), sources(listOf(archived, kept)), now).threads.map { (it as PaletteItem.ThreadItem).threadId })
  }

  @Test
  fun `with a thread in front only its project's threads are found until the box is ticked, and with none in front every thread`() {
    val threads = listOf(
      thread("mine", "Fix paste into composer", updatedAt = now - 3 * 60_000), thread("near", "Paste images", updatedAt = now - 2 * 86_400_000),
      thread("far", "Paste in the other project", project = "/x/other", updatedAt = now - 60_000), thread("said", "ACP notes", updatedAt = now - 2 * 86_400_000),
      thread("farSaid", "Elsewhere", project = "/x/other", updatedAt = now),
    )
    val hits = listOf(PaletteItem.MessageItem("farSaid", "t1-u", "…paste there…", "Elsewhere"), PaletteItem.MessageItem("said", "t3-a", "…the client must paste as ContentBlock…", "ACP notes"),
                      PaletteItem.MessageItem("mine", "t1-u", "paste", "Fix paste into composer"))
    val here = PaletteWhere("mine", "/x/postplan", "/x/postplan")
    val found = searchPalette(PaletteAsk("paste"), here, sources(threads, hits), now)
    // A title that starts with the words before one that holds them; the thread only a message found after both.
    assertEquals(listOf("thread:near", "thread:mine", "message:said:t3-a"), found.threads.map { it.key })
    // A message row says the thread's project and how long ago the thread changed.
    assertEquals("postplan · 2 days ago", (found.threads[2] as PaletteItem.MessageItem).detail)
    assertEquals("postplan", (found.threads[0] as PaletteItem.ThreadItem).detail)
    // The box is ticked: the other project's threads too.
    val all = searchPalette(PaletteAsk("paste", allProjects = true), here, sources(threads, hits), now)
    assertEquals(setOf("thread:mine", "thread:near", "thread:far", "message:said:t3-a", "message:farSaid:t1-u"), all.threads.map { it.key }.toSet())
    assertEquals("other · just now", all.threads.filterIsInstance<PaletteItem.MessageItem>().first { it.threadId == "farSaid" }.detail)
    // Nothing in front: every thread, box or not.
    val nowhere = searchPalette(PaletteAsk("paste"), PaletteWhere(null, null, null), sources(threads, hits), now)
    assertEquals(all.threads.map { it.key }.toSet(), nowhere.threads.map { it.key }.toSet())
  }

  @Test
  fun `the project is chosen before the limit, so that threads of another project use up none of it`() {
    val others = (1..40).map { thread("o$it", "Paste $it", project = "/x/other", updatedAt = 1_000L + it) }
    val mine = (1..7).map { thread("m$it", "Paste mine $it", updatedAt = it.toLong()) }
    val here = PaletteWhere("m1", "/x/postplan", "/x/postplan")
    val found = searchPalette(PaletteAsk("paste"), here, sources(others + mine), now)
    assertEquals(listOf("m7", "m6", "m5", "m4", "m3"), found.threads.map { (it as PaletteItem.ThreadItem).threadId })
    assertEquals(7, searchPalette(PaletteAsk("paste", PaletteScope.THREADS), here, sources(others + mine), now).threads.size)
    // The messages are asked only for threads of the project.
    var asked: Set<String>? = null
    searchPalette(PaletteAsk("paste"), here, PaletteSources(others + mine, { _, _, only -> asked = only; emptyList() }), now)
    assertEquals(mine.map { it.id }.toSet(), asked)
  }

  @Test
  fun `each scope shows its own section, and All the threads and the actions`() {
    val threads = listOf(thread("A", "Paste one", updatedAt = 1))
    val commands = listOf(command("j3.Paste", "Paste Something"), command("j3.NewThread", "New Thread"))
    val here = PaletteWhere("A", "/x/postplan", "/x/postplan")
    fun found(scope: PaletteScope, query: String = "paste") = searchPalette(PaletteAsk(query, scope), here, sources(threads, commands = commands), now)
    assertEquals(listOf("thread:A", "command:j3.Paste"), found(PaletteScope.ALL).all.map { it.key })
    assertEquals(listOf("thread:A"), found(PaletteScope.THREADS).all.map { it.key })
    assertEquals(listOf("command:j3.Paste"), found(PaletteScope.ACTIONS).all.map { it.key })
    assertEquals(emptyList<String>(), found(PaletteScope.TEXT).all.map { it.key })
    // Nothing typed: the threads changed last and the first actions, as before.
    assertEquals(listOf("thread:A", "command:j3.Paste", "command:j3.NewThread"), found(PaletteScope.ALL, "").all.map { it.key })
  }

  // --- Phase 9, Task 2 -----------------------------------------------------------------------------------------------

  private val paths = listOf("docs/superpowers/plans/2026-11-27-j3-paste-findings.md", "src/j3/ui/chat/Composer.kt", "src/paste/Other.kt", "testSrc/j3/ui/chat/ComposerPasteTest.kt")

  @Test
  fun `files are found as the file menu finds them, and nothing typed lists none`() {
    assertEquals(emptyList<PaletteItem.FileItem>(), fileItems(paths, "", 50))
    assertEquals(emptyList<PaletteItem.FileItem>(), fileItems(paths, "   ", 50))
    // A match in the name before one that needs the folder, as the test of the file index pins it for matchFiles.
    assertEquals(
      listOf("testSrc/j3/ui/chat/ComposerPasteTest.kt", "docs/superpowers/plans/2026-11-27-j3-paste-findings.md", "src/paste/Other.kt"),
      fileItems(paths, " paste ", 50).map { it.path },
    )
    assertEquals(j3.ui.chat.matchFiles(paths, "paste", 50), fileItems(paths, "paste", 50).map { it.path })
    assertEquals(listOf("testSrc/j3/ui/chat/ComposerPasteTest.kt"), fileItems(paths, "paste", 1).map { it.path })
    // By letters in order, too.
    assertEquals(j3.ui.chat.matchFiles(paths, "cpt", 50), fileItems(paths, "cpt", 50).map { it.path })
    assertTrue("testSrc/j3/ui/chat/ComposerPasteTest.kt" in fileItems(paths, "cpst", 50).map { it.path })
    assertEquals(emptyList<PaletteItem.FileItem>(), fileItems(paths, "nothing like this", 50))
  }

  private fun setting(id: String, name: String) = PaletteItem.SettingItem("page", id, name, "on")

  @Test
  fun `the files of the folder in front are a section of All and of Files, and the actions are followed by the settings`() {
    val here = PaletteWhere("A", "/x/postplan", "/x/postplan")
    val commands = listOf(command("j3.Paste", "Paste Something"), command("j3.NewThread", "New Thread"))
    val from = PaletteSources(listOf(thread("A", "Paste one", updatedAt = 1)), commands = commands, files = paths,
                              settings = { query, limit -> listOf(setting("chat.paste", "Settings › Chat › Paste long text as a file"), setting("x", "Settings › X")).filter { query.trim().lowercase() in it.name.lowercase() }.take(limit) })
    val all = searchPalette(PaletteAsk("paste"), here, from, now)
    assertEquals(listOf("thread:A", "file:testSrc/j3/ui/chat/ComposerPasteTest.kt", "file:docs/superpowers/plans/2026-11-27-j3-paste-findings.md", "file:src/paste/Other.kt",
                        "command:j3.Paste", "setting:chat.paste"), all.all.map { it.key })
    assertEquals(listOf("command:j3.Paste", "setting:chat.paste"), all.actions.map { it.key })
    assertEquals(3, searchPalette(PaletteAsk("paste", PaletteScope.FILES), here, from, now).all.size)
    assertEquals(listOf("command:j3.Paste", "setting:chat.paste"), searchPalette(PaletteAsk("paste", PaletteScope.ACTIONS), here, from, now).all.map { it.key })
    // The actions come first and the settings take what is left of the section.
    val many = PaletteSources(emptyList(), commands = (1..4).map { command("j3.P$it", "Paste $it") }, settings = { _, limit -> (1..9).map { setting("s$it", "Settings › Paste $it") }.take(limit) })
    assertEquals(listOf("command:j3.P1", "command:j3.P2", "command:j3.P3", "command:j3.P4", "setting:s1"), searchPalette(PaletteAsk("paste"), here, many, now).actions.map { it.key })
    // No thread in front: no folder, and no file is found, whatever was listed before.
    assertEquals(emptyList<PaletteItem.FileItem>(), searchPalette(PaletteAsk("paste", allProjects = true), PaletteWhere(null, null, null), from, now).files)
    // The folder was not listed yet.
    assertEquals(emptyList<PaletteItem.FileItem>(), searchPalette(PaletteAsk("paste"), here, PaletteSources(emptyList()), now).files)
  }

  @Test
  fun `what the palette says when it has no rows`() {
    val here = PaletteWhere("A", "/x/postplan", "/x/postplan")
    val nowhere = PaletteWhere(null, null, null)
    val none = PaletteResults()
    val some = PaletteResults(threads = listOf(PaletteItem.ThreadItem("A", "t", "d")))
    assertEquals("Open a thread to search its files.", emptyLine(PaletteAsk("paste", PaletteScope.FILES), nowhere, none))
    assertEquals("Open a thread to search its files.", emptyLine(PaletteAsk("", PaletteScope.TEXT), nowhere, none))
    // In All with nothing in front the threads and the actions are searched still.
    assertEquals("No matches", emptyLine(PaletteAsk("paste"), nowhere, none))
    assertEquals(null, emptyLine(PaletteAsk("paste"), nowhere, some))
    assertEquals("No matches", emptyLine(PaletteAsk("paste", PaletteScope.FILES), here, none))
    assertEquals("No matches", emptyLine(PaletteAsk("paste", PaletteScope.TEXT), here, none))
    assertEquals("No matches", emptyLine(PaletteAsk("", PaletteScope.THREADS), here, none))
    // Nothing is searched for nothing typed in Files and Text, and for under three characters in Text: nothing is said.
    assertEquals(null, emptyLine(PaletteAsk(" ", PaletteScope.FILES), here, none))
    assertEquals(null, emptyLine(PaletteAsk("", PaletteScope.TEXT), here, none))
    assertEquals(null, emptyLine(PaletteAsk("pa", PaletteScope.TEXT), here, none))
    assertEquals("x/a b.kt cannot be opened: it is gone, or it is not inside the thread's folder.", cannotOpen("x/a b.kt"))
  }

  // --- Phase 9, Task 3 -----------------------------------------------------------------------------------------------

  @Test
  fun `the text inside files is searched in the scope Text alone, with a thread in front and three characters or more`() {
    val here = PaletteWhere("A", "/x/postplan", "/x/postplan")
    val asked = ArrayList<String>()
    val hits = listOf(TextHit("src/Composer.kt", 12, "fun paste() {", 4..8), TextHit("docs/plan.md", 3, "Paste long text as a file", 0..4))
    fun from(stopped: Boolean = false) = PaletteSources(listOf(thread("A", "Paste one", updatedAt = 1)), commands = listOf(command("j3.Paste", "Paste")), files = paths,
                                                        text = { query -> asked += query; TextFound(hits, stopped) })
    val found = searchPalette(PaletteAsk("paste", PaletteScope.TEXT), here, from(), now)
    assertEquals(listOf(PaletteItem.TextItem("src/Composer.kt", 12, "fun paste() {", 4..8), PaletteItem.TextItem("docs/plan.md", 3, "Paste long text as a file", 0..4)), found.text)
    assertEquals(listOf("text:src/Composer.kt:12", "text:docs/plan.md:3"), found.all.map { it.key })
    assertFalse(found.stoppedEarly)
    assertTrue(searchPalette(PaletteAsk("paste", PaletteScope.TEXT), here, from(stopped = true), now).stoppedEarly)
    assertEquals(listOf("paste", "paste"), asked)
    // All does not search the text, and neither does any other scope.
    for (scope in PaletteScope.entries - PaletteScope.TEXT) assertEquals(emptyList<PaletteItem.TextItem>(), searchPalette(PaletteAsk("paste", scope), here, from(), now).text, "$scope")
    // Under three characters, blanks aside, and with no thread in front, no file is read.
    assertEquals(emptyList<PaletteItem.TextItem>(), searchPalette(PaletteAsk(" pa ", PaletteScope.TEXT), here, from(), now).text)
    assertEquals(emptyList<PaletteItem.TextItem>(), searchPalette(PaletteAsk("paste", PaletteScope.TEXT, allProjects = true), PaletteWhere(null, null, null), from(), now).text)
    assertEquals(2, asked.size)
    assertEquals("Stopped early: showing the first matches.", STOPPED_EARLY)
  }

  // --- Phase 9, Task 4 -----------------------------------------------------------------------------------------------

  private val front = PaletteWhere("T1", "/x/postplan", "/x/postplan")
  private val nobody = PaletteWhere(null, null, null)
  private val aThread = PaletteItem.ThreadItem("T2", "Fix paste", "postplan")
  private val aMessage = PaletteItem.MessageItem("T3", "t1-a", "…paste…", "ACP notes", "postplan · just now")
  private val aFile = PaletteItem.FileItem("src/a b/Composer.kt")
  private val aLine = PaletteItem.TextItem("src/Composer.kt", 12, "fun paste() {", 4..8)
  private val anAction = PaletteItem.CommandItem("j3.NewThread", "New Thread", "⌘N")
  private val aSetting = PaletteItem.SettingItem("j3.settings.notifications", "notifications.sound", "Settings › Notifications › Play a sound", "off")

  @Test
  fun `Enter on a thread opens its tab, and on a message its thread with Find in Thread on the words`() {
    assertEquals(PaletteAct.OpenThread("T2", beside = false), act(PaletteKey.OPEN, aThread, front, " paste "))
    assertEquals(PaletteAct.OpenMessage("T3", "paste", beside = false), act(PaletteKey.OPEN, aMessage, front, " paste "))
    // With nothing in front too.
    assertEquals(PaletteAct.OpenThread("T2", beside = false), act(PaletteKey.OPEN, aThread, nobody, "paste"))
  }

  @Test
  fun `Enter on a file opens it, and on a line of text the file at that line`() {
    assertEquals(PaletteAct.OpenFile("src/a b/Composer.kt", null, beside = false), act(PaletteKey.OPEN, aFile, front, "comp"))
    assertEquals(PaletteAct.OpenFile("src/Composer.kt", 12, beside = false), act(PaletteKey.OPEN, aLine, front, "paste"))
  }

  @Test
  fun `Enter on an action runs it, and on a setting opens its page`() {
    assertEquals(PaletteAct.Run("j3.NewThread"), act(PaletteKey.OPEN, anAction, front, "new"))
    assertEquals(PaletteAct.OpenSetting("j3.settings.notifications", "notifications.sound"), act(PaletteKey.OPEN, aSetting, front, "sound"))
  }

  @Test
  fun `Command-Enter opens a thread, a message and a file beside the tab in front`() {
    assertEquals(PaletteAct.OpenThread("T2", beside = true), act(PaletteKey.BESIDE, aThread, front, "paste"))
    assertEquals(PaletteAct.OpenMessage("T3", "paste", beside = true), act(PaletteKey.BESIDE, aMessage, front, "paste"))
    assertEquals(PaletteAct.OpenFile("src/a b/Composer.kt", null, beside = true), act(PaletteKey.BESIDE, aFile, front, "comp"))
    assertEquals(PaletteAct.OpenFile("src/Composer.kt", 12, beside = true), act(PaletteKey.BESIDE, aLine, front, "paste"))
  }

  @Test
  fun `Command-Enter does nothing on an action or a setting`() {
    assertEquals(null, act(PaletteKey.BESIDE, anAction, front, "new"))
    assertEquals(null, act(PaletteKey.BESIDE, aSetting, front, "sound"))
  }

  @Test
  fun `Option-Enter puts the mention of a file into the box of the thread in front, of a line of text its file without the line`() {
    // A path with a space is written in backticks, as the message box writes it.
    assertEquals(PaletteAct.Mention("T1", "@`src/a b/Composer.kt`"), act(PaletteKey.ADD, aFile, front, "comp"))
    assertEquals(j3.ui.chat.mention("src/a b/Composer.kt"), (act(PaletteKey.ADD, aFile, front, "comp") as PaletteAct.Mention).text)
    assertEquals(PaletteAct.Mention("T1", "@src/Composer.kt"), act(PaletteKey.ADD, aLine, front, "paste"))
  }

  @Test
  fun `Option-Enter does nothing on a thread, a message, an action or a setting, and nothing with no thread in front`() {
    for (row in listOf(aThread, aMessage, anAction, aSetting)) assertEquals(null, act(PaletteKey.ADD, row, front, "x"), row.key)
    assertEquals(null, act(PaletteKey.ADD, aFile, nobody, "comp"))
    assertEquals(null, act(PaletteKey.ADD, aLine, nobody, "paste"))
  }

  @Test
  fun `beside is the other column, and a split that exists is used again`() {
    // One column: a split to the right is made.
    assertEquals(null, besideColumn(1, 0))
    assertEquals(1, besideColumn(2, 0))
    // The tab in front is in the right column: beside it is the left one, never a third.
    assertEquals(0, besideColumn(2, 1))
    assertEquals(2, besideColumn(3, 1))
    assertEquals(1, besideColumn(3, 2))
    // What cannot be: taken for one column.
    assertEquals(null, besideColumn(0, 0))
    assertEquals(null, besideColumn(2, 5))
  }

  @Test
  fun `the palette is as high as its rows, up to the height where they scroll`() {
    // The tab row, the field and the last line alone.
    val bare = paletteHeight(emptyList(), 0)
    assertEquals(36 + 44 + 4 + 28, bare)
    // One section of two rows: its head and the rows.
    assertEquals(bare + 24 + 2 * 24, paletteHeight(listOf(2), 0))
    assertEquals(bare + 2 * 24 + 3 * 24, paletteHeight(listOf(2, 1), 0))
    // A line under the rows.
    assertEquals(bare + 24, paletteHeight(emptyList(), 1))
    // As the board: two threads, two files, two actions.
    assertEquals(bare + 3 * 24 + 6 * 24, paletteHeight(listOf(2, 2, 2), 0))
    assertEquals(560, paletteHeight(listOf(50), 0))
    assertEquals(560, paletteHeight(listOf(5, 5, 5, 5), 1))
    val large = kitSize(kitType(18))
    assertEquals(3 * large.controlH + 28 + 3 * large.row1, paletteHeight(listOf(2), 0, large))
    assertEquals(720 to 90, PALETTE_WIDTH to PALETTE_TOP)
  }

  @Test
  fun `a thread row carries the status of its thread, for the colour of its bubble`() {
    val threads = listOf(thread("W", "Share one", state = ThreadState.WORKING, updatedAt = 5), thread("S", "Share two", state = ThreadState.SETTLED, updatedAt = 4))
    assertEquals(listOf(j3.ui.ThreadStatus.WORKING, j3.ui.ThreadStatus.SETTLED), searchThreads(threads, "share", nowMs = now).map { it.status })
  }

  // --- Phase 9, A.7 --------------------------------------------------------------------------------------------------

  private fun symbol(name: String, relative: String = "store/store.go", line: Int = 41, root: String = "/x/postplan") =
    PaletteItem.SymbolItem("func", name, "postplan", "$relative:$line", j3.code.Target(root, relative, j3.code.Decl(name.substringAfterLast('.'), j3.code.SymbolKind.FUNCTION, null, line * 40, line, null, true, "func")))

  @Test
  fun `the names of the code are a section of All, after the threads and before the files`() {
    val here = PaletteWhere("A", "/x/postplan", "/x/postplan")
    val asked = ArrayList<Pair<String, Int>>()
    val from = PaletteSources(listOf(thread("A", "Paste one", updatedAt = 1)), commands = listOf(command("j3.Paste", "Paste")), files = paths,
                              symbols = { query, limit -> asked += query to limit; listOf(symbol("Store.Paste"), symbol("pasteAll", "api/paste.ts", 7)).take(limit) })
    val all = searchPalette(PaletteAsk(" paste "), here, from, now)
    assertEquals(listOf("thread", "symbol", "symbol", "file", "file", "file", "command"), all.all.map { it.key.substringBefore(':') })
    assertEquals(listOf("Store.Paste", "pasteAll"), all.symbols.map { it.name })
    assertEquals(listOf(" paste " to 5), asked)
    // Of no other scope, of no palette without a thread in front, and of nothing typed.
    for (scope in PaletteScope.entries - PaletteScope.ALL) assertEquals(emptyList<PaletteItem.SymbolItem>(), searchPalette(PaletteAsk("paste", scope), here, from, now).symbols, "$scope")
    assertEquals(emptyList<PaletteItem.SymbolItem>(), searchPalette(PaletteAsk("paste", allProjects = true), PaletteWhere(null, null, null), from, now).symbols)
    assertEquals(emptyList<PaletteItem.SymbolItem>(), searchPalette(PaletteAsk("  "), here, from, now).symbols)
    assertEquals(1, asked.size)
    assertTrue(PaletteSection.SYMBOLS in searches(PaletteScope.ALL))
    // Two names of one kind in one file are two rows.
    assertEquals(2, setOf(symbol("Save", line = 5).key, symbol("Save", line = 9).key).size)
    // Codex on A.7: two declarations of one name on one line (a type and a value) are two rows still.
    val one = symbol("Foo", line = 1)
    val other = one.copy(target = one.target.copy(decl = one.target.decl.copy(start = 19, kind = j3.code.SymbolKind.CONSTANT)))
    assertEquals(2, setOf(one.key, other.key).size)
    val row = j3.code.SymbolRow("func", "Store.Save", "shop", "store/store.go:5", symbol("Store.Save", line = 5).target)
    assertEquals(PaletteItem.SymbolItem("func", "Store.Save", "shop", "store/store.go:5", row.target), symbolItem(row))
  }

  @Test
  fun `Enter on a symbol opens its declaration, Command-Enter beside, and Option-Enter does nothing`() {
    val item = symbol("Store.Paste")
    assertEquals(PaletteAct.OpenSymbol(item.target, beside = false), act(PaletteKey.OPEN, item, front, "paste"))
    assertEquals(PaletteAct.OpenSymbol(item.target, beside = true), act(PaletteKey.BESIDE, item, front, "paste"))
    assertEquals(null, act(PaletteKey.ADD, item, front, "paste"))
  }

  @Test
  fun `a folder that moved says so in place of its rows, and for a file row that did not open`() {
    val here = PaletteWhere("A", "/x/shop", "/x/shop")
    val moved = searchPalette(PaletteAsk("needle", PaletteScope.TEXT), here, PaletteSources(emptyList(), text = { TextFound(emptyList(), false, moved = true) }), 0)
    assertTrue(moved.moved)
    assertEquals("shop moved; reattach the project", emptyLine(PaletteAsk("needle", PaletteScope.TEXT), here, moved))
    assertEquals(false, searchPalette(PaletteAsk("needle", PaletteScope.TEXT), here, PaletteSources(emptyList(), text = { TextFound(emptyList(), false) }), 0).moved)
    assertEquals("shop moved; reattach the project", fileRefusal("a b.kt", "/x/shop", moved = true))
    assertEquals(cannotOpen("a b.kt"), fileRefusal("a b.kt", "/x/shop", moved = false))
  }

  @Test
  fun `the end of the first reading of the code is told once, and no later reading`() {
    val ends = IndexEnds(j3.code.IndexPhase.NONE)
    assertEquals(false, ends.at(j3.code.IndexPhase.NONE))
    assertEquals(false, ends.at(j3.code.IndexPhase.INDEXING))
    assertEquals(true, ends.at(j3.code.IndexPhase.READY))
    assertEquals(false, ends.at(j3.code.IndexPhase.READY))
    // The ask that followed may start a reading itself: its end is not told, or the palette would read on and on.
    assertEquals(false, ends.at(j3.code.IndexPhase.INDEXING))
    assertEquals(false, ends.at(j3.code.IndexPhase.READY))
    // An index that was there when the palette opened has nothing new to tell.
    val there = IndexEnds(j3.code.IndexPhase.READY)
    assertEquals(false, there.at(j3.code.IndexPhase.INDEXING))
    assertEquals(false, there.at(j3.code.IndexPhase.READY))
  }

  @Test
  fun `the folder in front is read only while it is the folder that was attached, and still attached`() {
    val was = j3.code.RootIdentity("/x/shop", 7)
    assertEquals(true, folderHeld(wasRoot = true, isRoot = true, identity = was) { true })
    // Detached since the palette opened, though the folder is still there.
    assertEquals(false, folderHeld(wasRoot = true, isRoot = false, identity = was) { true })
    // Another folder at its path.
    assertEquals(false, folderHeld(wasRoot = true, isRoot = true, identity = was) { false })
    // Nobody could record what it was.
    assertEquals(false, folderHeld(wasRoot = false, isRoot = false, identity = null) { true })
    // A folder that is no root of the code (a thread with no project) is held to what it was when the palette opened.
    assertEquals(true, folderHeld(wasRoot = false, isRoot = false, identity = was) { true })
    assertEquals(false, folderHeld(wasRoot = false, isRoot = false, identity = was) { false })
  }

  @Test
  fun `a thread link in the field finds its thread, of whatever project, and nothing else`() {
    val here = PaletteWhere("A", "/x/postplan", "/x/postplan")
    val from = PaletteSources(listOf(thread("A", "Fix paste"), thread("B", "Tidy routes", project = "/x/other"), thread("C", "j3://thread/B said in a title")),
                              commands = listOf(PaletteItem.CommandItem("j3.NewThread", "New Thread", "")))
    val found = searchPalette(PaletteAsk(" j3://thread/B "), here, from, 0) { it.projectPath.substringAfterLast('/') }
    assertEquals(listOf("thread:B"), found.all.map { it.key })
    assertEquals(listOf("thread:B"), searchPalette(PaletteAsk("j3://thread/B", PaletteScope.THREADS), here, from, 0) { "p" }.all.map { it.key })
    // A link to a thread that is not there finds nothing; a link is never searched as words.
    assertEquals(emptyList<String>(), searchPalette(PaletteAsk("j3://thread/gone"), here, from, 0) { "p" }.all.map { it.key })
    // Anything that is not exactly a link is words, as before.
    assertEquals(listOf("thread:C"), searchPalette(PaletteAsk("j3://thread/B said", allProjects = true), here, from, 0) { "p" }.threads.map { it.key })
  }

  @Test
  fun `a thread whose background subagent runs says working in the palette`() {
    val behind = thread("B", "Build the parser").copy(outcome = TurnOutcome.DONE, finishedAt = 5, readAt = 0, live = j3.threads.LiveCounts(subagents = 1))
    assertEquals(PaletteItem.ThreadItem("B", "Build the parser", "postplan · working", j3.ui.ThreadStatus.WORKING), searchThreads(listOf(behind), "build", nowMs = now).single())
    assertEquals("postplan", searchThreads(listOf(behind.copy(live = j3.threads.LiveCounts(subagents = 0), readAt = 9)), "build", nowMs = now).single().detail)
  }
}
