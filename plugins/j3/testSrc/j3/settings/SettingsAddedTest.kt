package j3.settings

import j3.actions.ProjectActions
import j3.actions.ProjectScript
import j3.setup.AgentKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SettingsAddedTest {
  @Test
  fun signInCommand() {
    assertEquals(listOf("claude"), signInCommand(AgentKind.CLAUDE))
    assertEquals(listOf("codex", "login"), signInCommand(AgentKind.CODEX))
    assertNull(signInCommand(AgentKind.OTHER), "no button for an agent j3 knows no sign-in command of")
    assertEquals("Claude Code starts in the terminal. Type /login there.", signInHint(AgentKind.CLAUDE))
    assertNull(signInHint(AgentKind.CODEX))
    assertEquals("Sign in · Codex", signInTab("Codex"))
    assertEquals("Sign in · a b", signInTab("a\nb"))
    assertEquals("This is the agent's own program. j3 reads nothing from this tab and keeps nothing it prints. Close the tab when it is done.", SIGN_IN_STRIP)
    assertEquals("Sign in in a terminal", SIGN_IN_BUTTON)
    assertEquals("Try again", SIGN_IN_AGAIN)
  }

  @Test
  fun afterSignIn() {
    assertEquals("signed in", afterSignIn(SignedIn.NO, SignedIn.YES))
    assertEquals("still not signed in", afterSignIn(SignedIn.NO, SignedIn.NO))
    assertEquals("signed in", afterSignIn(SignedIn.UNKNOWN, SignedIn.YES))
    assertEquals("not signed in", afterSignIn(SignedIn.UNKNOWN, SignedIn.NO))
    assertEquals("not signed in", afterSignIn(SignedIn.YES, SignedIn.NO))
    assertEquals("sign-in not checked", afterSignIn(SignedIn.NO, SignedIn.UNKNOWN))
    assertEquals(listOf(SignedIn.YES, SignedIn.NO, SignedIn.UNKNOWN), listOf(true, false, null).map { signedIn(it) })
    assertTrue(offersTryAgain(SignedIn.NO, SignedIn.NO))
    assertTrue(offersTryAgain(SignedIn.UNKNOWN, SignedIn.NO))
    assertTrue(!offersTryAgain(SignedIn.NO, SignedIn.YES) && !offersTryAgain(SignedIn.NO, SignedIn.UNKNOWN))
  }

  @Test
  fun `the worktree folder`() {
    val repos = listOf("/w/j3", "/w/other/")
    val yes: (String) -> Boolean = { true }
    assertNull(worktreeFolderProblem("", "/Users/x", repos, canWrite = yes), "nothing chosen: the folder in j3's home")
    assertNull(worktreeFolderProblem("~/.j3/worktrees", "/Users/x", repos, canWrite = yes))
    assertNull(worktreeFolderProblem(" /w/trees ", "/Users/x", repos, canWrite = yes))
    assertNull(worktreeFolderProblem("/w/j3-trees", "/Users/x", repos, canWrite = yes), "a folder beside a repository that begins the same")
    assertEquals("Give the whole path of a folder, or one that starts with ~/.", worktreeFolderProblem("trees", "/Users/x", repos, canWrite = yes))
    assertEquals("Give the whole path of a folder, or one that starts with ~/.", worktreeFolderProblem("~other/x", "/Users/x", repos, canWrite = yes))
    assertEquals("/w/j3/.j3-worktrees is inside the repository /w/j3. Worktrees are made outside every project.", worktreeFolderProblem("/w/j3/.j3-worktrees", "/Users/x", repos, canWrite = yes))
    assertEquals("/w/j3 is inside the repository /w/j3. Worktrees are made outside every project.", worktreeFolderProblem("/w/j3/", "/Users/x", repos, canWrite = yes))
    assertEquals("/w/other/a is inside the repository /w/other. Worktrees are made outside every project.", worktreeFolderProblem("/w/x/../other/a", "/Users/x", repos, canWrite = yes))
    assertEquals("/Users/x/p/t is inside the repository /Users/x/p. Worktrees are made outside every project.", worktreeFolderProblem("~/p/t", "/Users/x", listOf("/Users/x/p"), canWrite = yes))
    assertEquals("j3 cannot write in /w/trees.", worktreeFolderProblem("/w/trees", "/Users/x", repos) { false })
    assertEquals("This is not a path.", worktreeFolderProblem("/a\u0000b", "/Users/x", repos, canWrite = yes))
    assertEquals("j3 cannot write in /w/trees.", worktreeFolderProblem("/w/trees", "/Users/x", repos) { throw java.io.IOException("x") })
    assertEquals("~/.j3/worktrees", worktreeFolderShown(null, "/Users/x", "/Users/x/.j3/worktrees"))
    assertEquals("/w/trees", worktreeFolderShown(" /w/trees ", "/Users/x", "/Users/x/.j3/worktrees"))
    val began = System.nanoTime()
    worktreeFolderProblem("/" + "a/".repeat(500_000), "/Users/x", List(2_000) { "/w/r$it" }, canWrite = yes)
    worktreeFolderProblem("/w/" + "../".repeat(500_000), "/" + "h".repeat(1_000_000), listOf("/".repeat(1_000_000)), canWrite = yes)
    assertTrue((System.nanoTime() - began) / 1_000_000 < 3_000)
  }

  @Test
  fun `the branch prefix`() {
    for (good in listOf("j3/", "j3-", "me/j3/", "a", "feature/", "x_1.y/", " j3/ ", "j3.", "x.lock")) assertNull(branchPrefixProblem(good), good)
    assertEquals("Give a prefix, for example j3/.", branchPrefixProblem(""))
    assertEquals("Give a prefix, for example j3/.", branchPrefixProblem("  "))
    for (bad in listOf("/j3", "j3//", "-j3/", ".j3/", "j3/.x/", "a..b/", "a b/", "a~/", "a^/", "a:/", "a?/", "a*/", "a[/", "a\\/", "a@{/", "x.lock/", "a/x.lock/", "a\u0000/", "a\n/", "a\u007f/", "é/", "@", "refs/heads/", "HEAD")) {
      assertEquals("A branch cannot start with ${branchPrefixShown(bad)}.", branchPrefixProblem(bad), bad)
    }
    assertEquals("A prefix has at most 100 characters.", branchPrefixProblem("a".repeat(101)))
    assertEquals("j3/fix-paste", branchSample("j3/"))
    assertEquals("me-fix-paste", branchSample("me-"))
    assertEquals("Both apply to worktrees made from now on. Existing worktrees and branches stay where they are.", WORKTREES_NOTE)
    val began = System.nanoTime()
    for (hostile in listOf("a/".repeat(1_000_000), ".".repeat(2_000_000), "\u0000".repeat(1_000_000), "x.lock/".repeat(300_000))) branchPrefixProblem(hostile)
    assertTrue((System.nanoTime() - began) / 1_000_000 < 2_000)
  }

  private enum class Page { AGENTS, WORKTREES, NOTIFICATIONS, KEYS }

  @Test
  fun sectionsFor() {
    val sections = listOf(Page.AGENTS to "Agents", Page.WORKTREES to "Worktrees", Page.NOTIFICATIONS to "Notifications", Page.KEYS to "Keymap")
    val entries = listOf(Page.AGENTS to "Agent and model", Page.AGENTS to "Workspace: new worktree", Page.WORKTREES to "Folder", Page.NOTIFICATIONS to "Play a sound", Page.NOTIFICATIONS to "When a thread finishes")
    assertEquals(Page.entries.toList(), sectionsFor("", sections, entries))
    assertEquals(Page.entries.toList(), sectionsFor("  \t", sections, entries))
    assertEquals(listOf(Page.NOTIFICATIONS), sectionsFor("sound", sections, entries))
    assertEquals(listOf(Page.AGENTS, Page.WORKTREES), sectionsFor("worktree", sections, entries), "by a title or by an entry, in the list's order")
    assertEquals(listOf(Page.AGENTS, Page.WORKTREES), sectionsFor(" WORKTREE ", sections, entries))
    assertEquals(emptyList<Page>(), sectionsFor("zzz", sections, entries))
    assertEquals(listOf(Page.KEYS), sectionsFor("keym", sections, entries))
    assertEquals(SETTINGS_NO_MATCH, "No settings match")
    val began = System.nanoTime()
    val many = List(200_000) { Page.entries[it % 4] to "entry $it " + "x".repeat(50) }
    assertEquals(emptyList<Page>(), sectionsFor("q".repeat(1_000_000), sections, many))
    assertEquals(4, sectionsFor("entry", sections, many).size)
    sectionsFor("a".repeat(150), sections, List(20_000) { Page.AGENTS to "a".repeat(149) + "b" })
    assertTrue((System.nanoTime() - began) / 1_000_000 < 3_000)
  }

  @Test
  fun quickActionLines() {
    assertEquals(listOf("Open a thread of a project to see its quick actions."), quickActionLines(ProjectActions(emptyList(), null), null))
    assertEquals(listOf("j3 has no j3.json."), quickActionLines(ProjectActions(emptyList(), null), "j3"))
    assertEquals(listOf("j3.json could not be read: it is not valid JSON."), quickActionLines(ProjectActions(emptyList(), "j3.json could not be read: it is not valid JSON."), "j3"))
    assertEquals(
      listOf("Setup — npm install · runs when a worktree is made", "Test — npm test"),
      quickActionLines(ProjectActions(listOf(ProjectScript("Setup", "npm install", true), ProjectScript("Test", "npm test")), null), "j3"),
    )
    val odd = quickActionLines(ProjectActions(listOf(ProjectScript("a\nb", "x\ny" + "z".repeat(5_000))), null), "j3").single()
    assertTrue(odd.startsWith("a b — x y") && odd.length <= 400 && odd.none { it.isISOControl() })
    assertEquals(listOf("a b has no j3.json."), quickActionLines(ProjectActions(emptyList(), null), "a\nb"))
  }

  @Test
  fun `Codex on 6c87ccf - a repository at the top, and one among very many`() {
    assertEquals("/trees is inside the repository /. Worktrees are made outside every project.", worktreeFolderProblem("/trees", "/home/u", listOf("/")) { true })
    val many = List(30_000) { "/w/r$it" } + "/deep/repo"
    assertEquals("/deep/repo/t is inside the repository /deep/repo. Worktrees are made outside every project.", worktreeFolderProblem("/deep/repo/t", "/home/u", many) { true })
    assertNull(worktreeFolderProblem("/deep/trees", "/home/u", many) { true })
  }

  @Test
  fun `the branch prefix as the field holds it is kept only when it is not j3's own`() {
    assertEquals("j3/", DEFAULT_BRANCH_PREFIX)
    assertEquals(null, branchPrefixSetting(""))
    assertEquals(null, branchPrefixSetting(" j3/ "))
    assertEquals("team/", branchPrefixSetting(" team/ "))
  }

  @Test
  fun `Codex on c5a2b99934 - a folder is compared where it really is, through any link in its path`() {
    val real = mapOf("/work/trees" to "/work/repo/trees", "/work/repo" to "/work/repo", "/work" to "/work")
    assertEquals("/work/repo/trees/new/x", resolvedFolder("/work/trees/new/x") { real[it] })
    assertEquals("/work/repo/trees", resolvedFolder("/work/trees") { real[it] })
    assertEquals("/elsewhere/a", resolvedFolder("/elsewhere/a") { null })
    assertEquals("~/trees", resolvedFolder("~/trees") { null })
  }

  @Test
  fun `Codex on 9fca06e7d9 - a folder is read with its dot-dots taken out as worktrees are made there, and the top stays the top`() {
    val real = mapOf("/repo" to "/repo", "/repo/link" to "/outside/child", "/" to "/")
    assertEquals("/repo/trees", resolvedFolder("/repo/link/../trees") { real[it] })
    assertEquals("/", resolvedFolder("/") { real[it] })
  }
}
