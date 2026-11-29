package j3.changes

import j3.repos.Repo
import j3.repos.RepoKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class RepoChangesTest {
  private val backend = Repo("/p/s/backend", "/p/s", "backend", RepoKind.SIBLING)
  private val proto = Repo("/p/s/backend/libs/proto", "/p/s", "backend/libs/proto", RepoKind.SUBMODULE, parent = backend.root)
  private val web = Repo("/p/s/web", "/p/s", "web", RepoKind.SIBLING)
  private val repos = listOf(backend, proto, web)

  private fun file(path: String, kind: ChangeKind = ChangeKind.MODIFIED, untracked: Boolean = false) = FileChange(path, kind, 1, 0, binary = false, committed = false, untracked = untracked)
  private fun changes(vararg paths: String) = ThreadChanges(paths.map { file(it) }, null, base = "abc")
  private val nothing = ThreadChanges(emptyList(), null, base = "abc")

  private val inBackend = RepoChanges(backend, "main", changes("server.kt", "api/a.kt", "api/b.kt"))
  private val inProto = RepoChanges(proto, null, changes("proto.txt"), head = "3f2a9c1")
  private val inWeb = RepoChanges(web, "j3/paste-fix", nothing)

  @Test
  fun `a repository with something to show has a head with its branch and its count, and one with nothing has none`() {
    assertEquals(
      listOf(RepoHead(backend.root, "backend · main · 3 files"), RepoHead(proto.root, "backend › libs/proto · detached at 3f2a9c1 · 1 file")),
      repoHeads(listOf(inBackend, inProto, inWeb), repos),
    )
  }

  @Test
  fun `a head says a problem, a list that is not read yet, and a repository beyond the twelve that are read`() {
    val broken = RepoChanges(web, "main", ThreadChanges(emptyList(), "git could not list this thread's changes: x"))
    assertEquals(listOf(RepoHead(web.root, "web · main", note = "git could not list this thread's changes: x")), repoHeads(listOf(broken), repos))
    assertEquals(listOf(RepoHead(web.root, "web · reading…")), repoHeads(listOf(RepoChanges(web, null, null)), repos))
    assertEquals(listOf(RepoHead(web.root, "web", note = "not read: open this repository's thread")), repoHeads(listOf(RepoChanges(web, null, null, notRead = true)), repos))
  }

  @Test
  fun `a moved pointer counts as one file of its repository`() {
    val moved = inBackend.copy(changes = changes("server.kt"), pointers = listOf(PointerMove("libs/proto", "a1b2c3d4", "d4e5f6a7")))
    assertEquals(listOf(RepoHead(backend.root, "backend · main · 2 files")), repoHeads(listOf(moved), repos))
    assertEquals("submodule pointer moved a1b2c3d → d4e5f6a", pointerText(PointerMove("libs/proto", "a1b2c3d4e5", "d4e5f6a7b8")))
  }

  @Test
  fun `the change of a submodule's path in its repository becomes the pointer row, and is no file of the repository`() {
    val read = RepoChanges(backend, "main", changes("server.kt", "libs/proto", "libs/protocol.kt"))
    val split = withPointers(read, listOf(proto)) { path -> if (path == "libs/proto") "a".repeat(40) to "b".repeat(40) else null }
    assertEquals(listOf("server.kt", "libs/protocol.kt"), split.changes?.files?.map { it.path })
    assertEquals(listOf(PointerMove("libs/proto", "a".repeat(40), "b".repeat(40))), split.pointers)
    // A pointer whose two commits could not be read is still no file: it is said without them.
    assertEquals(listOf(PointerMove("libs/proto", "", "")), withPointers(read, listOf(proto)) { null }.pointers)
    assertEquals("submodule pointer moved", pointerText(PointerMove("libs/proto", "", "")))
    // The submodule of another repository changes nothing here.
    assertEquals(read, withPointers(read, listOf(web)) { null })
  }

  @Test
  fun `the commit acts on the repository that was picked, else on that of the selected row, else on the first with changes`() {
    val all = listOf(inBackend, inProto, inWeb)
    assertEquals(backend, commitTarget(all, selected = null, picked = null))
    assertEquals(proto, commitTarget(all, selected = "/p/s/backend/libs/proto/proto.txt", picked = null))
    assertEquals(backend, commitTarget(all, selected = "/p/s/backend/api/a.kt", picked = null))
    assertEquals(proto, commitTarget(all, selected = "/p/s/backend/api/a.kt", picked = proto.root))
    // A pick stays the target when its repository has nothing uncommitted any more: a press of Commit is never sent to another repository.
    assertEquals(web, commitTarget(all, selected = "/p/s/backend/api/a.kt", picked = web.root))
    assertEquals(emptyList<String>(), repoSelection(all.first { it.repo == web }, emptySet()).paths)
    // A pick that is no repository of the place does not hold, and neither does a row of a repository with nothing uncommitted.
    assertEquals(backend, commitTarget(all, selected = "/p/s/web/index.html", picked = "/p/gone"))
    assertNull(commitTarget(listOf(inWeb), selected = null, picked = null))
    assertEquals(listOf(backend, proto), commitChoices(all))
  }

  @Test
  fun `committing the repository of a submodule that has changes says to commit the submodule first`() {
    val all = listOf(inBackend, inProto, inWeb)
    assertEquals("libs/proto has its own changes: commit it first, then backend.", submoduleFirstNote(backend, all))
    assertNull(submoduleFirstNote(proto, all))
    assertNull(submoduleFirstNote(web, all))
    assertNull(submoduleFirstNote(backend, listOf(inBackend, inProto.copy(changes = nothing))))
  }

  @Test
  fun `the files of a submodule are never in the selection of its repository, and its pointer is only while it is ticked`() {
    val parent = withPointers(RepoChanges(backend, "main", changes("server.kt", "libs/proto")), listOf(proto)) { "a".repeat(40) to "b".repeat(40) }
    val all = listOf(parent, inProto)
    assertEquals(listOf("server.kt", "libs/proto"), repoSelection(parent, pointersOff = emptySet()).paths)
    assertEquals(listOf("server.kt"), repoSelection(parent, pointersOff = setOf("libs/proto")).paths)
    // What is inside the submodule goes with the submodule alone.
    assertEquals(listOf("proto.txt"), repoSelection(all[1], pointersOff = emptySet()).paths)
    assertEquals(emptyList<String>(), repoSelection(RepoChanges(web, null, null), emptySet()).paths)
  }

  @Test
  fun `the counts of the window are the sums of the repositories`() {
    assertEquals(4, repoFileCount(listOf(inBackend, inProto, inWeb)))
    assertEquals(2, repoFileCount(listOf(inBackend.copy(changes = changes("server.kt"), pointers = listOf(PointerMove("libs/proto", "a", "b"))))))
  }

  private val self = Repo("/p/app", "/p/app", "app", RepoKind.SELF)
  private val lib = Repo("/p/app/libs/x", "/p/app", "libs/x", RepoKind.SUBMODULE, parent = "/p/app")

  @Test
  fun `the own repository of a thread is the one its folder is the root of`() {
    assertEquals(self, ownRepo("/p/app", listOf(self, lib)))
    assertEquals(backend, ownRepo("/p/s/backend", repos))
    assertNull(ownRepo("/p/s", repos))
    assertNull(ownRepo("/p/plain", emptyList()))
    // A repository that is not initialised has no files: no thread works in it.
    assertNull(ownRepo("/p/app/libs/x", listOf(self, lib.copy(initialised = false))))
  }

  @Test
  fun `a thread has several repositories only when its folder is not itself a repository`() {
    org.junit.jupiter.api.Assertions.assertFalse(severalRepositories(listOf(self), "/p/app"))
    org.junit.jupiter.api.Assertions.assertFalse(severalRepositories(emptyList(), "/p/plain"))
    org.junit.jupiter.api.Assertions.assertTrue(severalRepositories(listOf(backend, web), "/p/s"))
    org.junit.jupiter.api.Assertions.assertTrue(severalRepositories(listOf(backend), "/p/s"))
    // A repository with a submodule is still one repository for its thread.
    org.junit.jupiter.api.Assertions.assertFalse(severalRepositories(listOf(self, lib), "/p/app"))
    // A folder whose only repository is not initialised has nothing to list.
    org.junit.jupiter.api.Assertions.assertFalse(severalRepositories(listOf(lib.copy(initialised = false)), "/p/app"))
  }

  @Test
  fun `the other repositories of a thread in its own repository are every other one of the place, and none for a bare folder`() {
    assertEquals(listOf(lib), otherRepos("/p/app", listOf(self, lib)))
    assertEquals(emptyList<Repo>(), otherRepos("/p/app", listOf(self)))
    assertEquals(emptyList<Repo>(), otherRepos("/p/s", repos))
    // A submodule that is not initialised stays: its path is a pointer of its repository, and it has no head.
    assertEquals(listOf(lib.copy(initialised = false)), otherRepos("/p/app", listOf(self, lib.copy(initialised = false))))
  }

  @Test
  fun `only a pointer that is not committed becomes a pointer row`() {
    val committed = FileChange("libs/x", ChangeKind.MODIFIED, 1, 1, binary = false, committed = true)
    val read = RepoChanges(self, "main", ThreadChanges(listOf(file("a.kt"), committed), null, base = "abc"))
    assertEquals(read, withPointers(read, listOf(lib)) { null })
  }

  @Test
  fun `a thread in its own repository commits there, unless another repository is picked or the user stands on a row of it`() {
    val dirtyLib = RepoChanges(lib, null, changes("x.txt"), head = "3f2a9c1")
    // A clean parent with a dirty submodule: the parent stays the target, and can be amended.
    assertEquals(self, targetBesideOwn(self, listOf(dirtyLib), selected = null, picked = null))
    assertEquals(self, targetBesideOwn(self, listOf(dirtyLib), selected = "/p/app/src/a.kt", picked = null))
    assertEquals(lib, targetBesideOwn(self, listOf(dirtyLib), selected = "/p/app/libs/x/x.txt", picked = null))
    assertEquals(lib, targetBesideOwn(self, listOf(dirtyLib), selected = null, picked = lib.root))
    // The pick of the parent holds while the user stands on a row of the submodule.
    assertEquals(self, targetBesideOwn(self, listOf(dirtyLib), selected = "/p/app/libs/x/x.txt", picked = self.root))
    // A pick that is no repository of the place does not hold; a row of a repository with nothing uncommitted neither.
    assertEquals(self, targetBesideOwn(self, listOf(dirtyLib), selected = null, picked = "/p/gone"))
    assertEquals(self, targetBesideOwn(self, listOf(dirtyLib.copy(changes = nothing)), selected = "/p/app/libs/x/x.txt", picked = null))
    // The parent is always among the choices, also when it is clean.
    assertEquals(listOf(self, lib), choicesBesideOwn(self, listOf(dirtyLib)))
    assertEquals(listOf(self), choicesBesideOwn(self, listOf(dirtyLib.copy(changes = nothing))))
  }
}
