package j3.palette

import j3.threads.J3Thread
import j3.threads.ThreadState
import j3.threads.TurnOutcome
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
      listOf("postplan · Working", "postplan · Approval", "postplan", "postplan · Failed", "Scratch · Settled"),
      searchThreads(threads, "share", nowMs = now).map { it.detail },
    )
    assertEquals(PaletteItem.ThreadItem("W", "Share one", "postplan · Working"), searchThreads(threads, "share one", nowMs = now).single())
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
                       PaletteItem.MessageItem("B", "t1-u", "s", "t"), PaletteItem.CommandItem("A", "n", ""))
    assertEquals(items.size, items.map { it.key }.toSet().size)
  }

  @Test
  fun `the rows are the threads, then the messages, then the commands, and the selection goes round`() {
    val results = PaletteResults(listOf(PaletteItem.ThreadItem("A", "t", "d")), listOf(PaletteItem.MessageItem("A", "k", "s", "t")), listOf(command("j3.X", "X")))
    assertEquals(listOf("thread:A", "message:A:k", "command:j3.X"), results.all.map { it.key })
    assertEquals(1, moveSelection(3, 0, forward = true))
    assertEquals(0, moveSelection(3, 2, forward = true))
    assertEquals(2, moveSelection(3, 0, forward = false))
    // The list got shorter under the selection.
    assertEquals(0, moveSelection(2, 7, forward = true))
    assertEquals(0, moveSelection(0, 0, forward = true))
    assertEquals(0, PaletteResults(emptyList(), emptyList(), emptyList()).all.size)
  }
}
