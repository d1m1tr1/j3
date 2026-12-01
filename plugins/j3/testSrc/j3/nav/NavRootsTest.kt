package j3.nav

import j3.code.CodeRoot
import j3.code.rootOf
import j3.code.viewsFor
import j3.repos.Repo
import j3.repos.RepoKind
import j3.threads.J3Thread
import j3.threads.ThreadState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class NavRootsTest {
  private fun thread(id: String, project: String, worktree: String?, state: ThreadState = ThreadState.IDLE) =
    J3Thread(id, "t", project, "replay", null, state, null, 0, 0, worktreePath = worktree)

  private val repos = mapOf(
    "/p/api" to listOf(Repo("/p/api", "/p/api", "api", RepoKind.SELF), Repo("/p/api/libs/proto", "/p/api", "libs/proto", RepoKind.SUBMODULE, "/p/api"),
                       Repo("/p/api/libs/cold", "/p/api", "libs/cold", RepoKind.SUBMODULE, "/p/api", initialised = false)),
    "/p/plain" to listOf(Repo("/p/plain/web", "/p/plain", "web", RepoKind.SIBLING), Repo("/p/plain/svc", "/p/plain", "svc", RepoKind.SIBLING)),
  )
  private val threads = listOf(thread("t1", "/p/api", "/w/t1"), thread("t2", "/p/api", "/w/t2"), thread("t3", "/p/api", "/w/t3", ThreadState.SETTLED), thread("t4", "/p/api", null))
  private val worktreeRepos = mapOf("t1" to listOf(Repo("/w/t1", "/p/api", "api", RepoKind.SELF), Repo("/w/t1/libs/proto", "/p/api", "libs/proto", RepoKind.SUBMODULE, "/w/t1")))
  private val all = setOf("/p/api", "/p/api/libs/proto", "/p/plain/web", "/p/plain/svc", "/w/t1", "/w/t1/libs/proto", "/w/t2", "/w/t3", "/p/new")

  @Test
  fun `the roots navigation reads are the attached repositories of the projects and the worktrees of the open threads`() {
    val roots = codeRoots(listOf("/p/api/", "/p/plain", "/p/new"), threads, repos, open = setOf("t1", "t3", "t4"), worktreeRepos, all)
    assertEquals(
      listOf(
        CodeRoot("/p/api", "/p/api", null, null), CodeRoot("/p/api/libs/proto", "/p/api", null, null),
        CodeRoot("/p/plain/web", "/p/plain", null, null), CodeRoot("/p/plain/svc", "/p/plain", null, null),
        // A project that was not scanned yet is its own folder.
        CodeRoot("/p/new", "/p/new", null, null),
        // The worktree of an open thread is a checkout of its project's repository, and its submodule of the project's.
        CodeRoot("/w/t1", "/p/api", "t1", "/p/api"), CodeRoot("/w/t1/libs/proto", "/p/api", "t1", "/p/api/libs/proto"),
      ),
      roots,
    )
    // A thread in a worktree resolves inside its worktree and the project's other repositories, never in its main checkout.
    assertEquals("/w/t1", rootOf("/w/t1/store/store.go", roots)?.root)
    assertEquals(listOf("/w/t1"), viewsFor(roots.first { it.root == "/w/t1" }, roots).map { it.root }.filter { it == "/w/t1" || it == "/p/api" })
    // A file outside every root has none: it is never read.
    assertNull(rootOf("/elsewhere/a.go", roots))
    assertNull(rootOf("/w/t2/a.go", roots))
  }

  @Test
  fun `a folder that is not attached to the window is no root, whatever names it`() {
    val roots = codeRoots(listOf("/p/api", "/p/plain"), threads, repos, open = setOf("t1", "t2"), worktreeRepos, attached = setOf("/p/api", "/w/t2"))
    // The main checkout is a root: the worktree says whose checkout it is. The other worktree is not attached.
    assertEquals(listOf(CodeRoot("/p/api", "/p/api", null, null), CodeRoot("/w/t2", "/p/api", "t2", "/p/api")), roots)
    // The main checkout is not attached: the worktree stands alone, and shares nothing.
    assertEquals(listOf(CodeRoot("/w/t2", "/p/api", "t2", null)), codeRoots(listOf("/p/api"), threads, repos, setOf("t2"), worktreeRepos, setOf("/w/t2")))
    assertEquals(emptyList<CodeRoot>(), codeRoots(listOf("/p/api"), threads, repos, setOf("t2"), worktreeRepos, emptySet()))
  }

  @Test
  fun `a line counted from one becomes a line of the editor, inside the file`() {
    assertEquals(4, caretLineFor(5, 100))
    assertEquals(0, caretLineFor(0, 100))
    assertEquals(99, caretLineFor(500, 100))
    assertNull(caretLineFor(null, 100))
    assertNull(caretLineFor(5, 0))
  }
}
