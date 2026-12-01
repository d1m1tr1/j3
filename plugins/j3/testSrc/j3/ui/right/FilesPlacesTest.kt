package j3.ui.right

import j3.changes.ChangeKind
import j3.changes.FileChange
import j3.repos.Place
import j3.repos.Repo
import j3.repos.RepoKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class FilesPlacesTest {
  private fun repo(root: String, project: String, kind: RepoKind = RepoKind.SELF, initialised: Boolean = true) =
    Repo(root, project, root.substringAfterLast('/'), kind, initialised = initialised)

  private fun change(path: String, kind: ChangeKind = ChangeKind.MODIFIED) = FileChange(path, kind, 1, 0, binary = false, committed = false)

  @Test
  fun `the roots of the tree follow the place`() {
    val projects = listOf("/work/j3", "/work/sintick")
    // A thread in front: its folder, also when that is a worktree.
    assertEquals(
      listOf(FilesRoot("T1", "T1", "/work/j3", "j3", "/trees/t1")),
      filesRoots(Place.Thread("T1", "/work/j3", "/trees/t1", emptyList()), projects),
    )
    // A thread with no project is named by its folder.
    assertEquals(listOf(FilesRoot("T2", "T2", "/scratch/x", "x", "/scratch/x")), filesRoots(Place.Thread("T2", null, "/scratch/x", emptyList()), projects))
    // The project of the filter and no thread: that project's folder.
    assertEquals(listOf(FilesRoot("project:/work/sintick", null, "/work/sintick", "sintick", "/work/sintick")), filesRoots(Place.Project("/work/sintick", emptyList()), projects))
    // Neither: one root for each project, in the order of the list.
    assertEquals(
      listOf(FilesRoot("project:/work/j3", null, "/work/j3", "j3", "/work/j3"), FilesRoot("project:/work/sintick", null, "/work/sintick", "sintick", "/work/sintick")),
      filesRoots(Place.All(emptyList()), projects),
    )
    assertEquals(emptyList<FilesRoot>(), filesRoots(null, projects))
  }

  @Test
  fun `j3's own workspace folder is never a root of the tree, for a thread in it or a file of one`() = j3.withTempHome { home ->
    val workspace = home.resolve("workspace").toString()
    assertEquals(emptyList<FilesRoot>(), filesRoots(Place.Thread("W", null, workspace, emptyList()), listOf("/work/j3")))
    assertEquals(emptyList<FilesRoot>(), filesRoots(null, listOf("/work/j3"), about = FilesRoot("W", "W", workspace, "workspace", workspace)))
    assertEquals(emptyList<FilesRoot>(), filesRoots(Place.All(emptyList()), listOf(workspace)))
  }

  @Test
  fun `a file of a thread in front does not take the tree away from that thread`() {
    val projects = listOf("/work/j3", "/work/sintick")
    // The tab in front is a file or a diff: no conversation is in front, and the windows are still about the thread.
    val about = FilesRoot("T1", "T1", "/work/j3", "j3", "/trees/t1")
    assertEquals(listOf(about), filesRoots(Place.All(emptyList()), projects, about))
    assertEquals(listOf(about), filesRoots(Place.Project("/work/sintick", emptyList()), projects, about))
    assertEquals(listOf(about), filesRoots(null, projects, about))
    // A conversation in front is the place, whatever the windows were about a moment ago.
    assertEquals(listOf(FilesRoot("T2", "T2", "/work/j3", "j3", "/work/j3")), filesRoots(Place.Thread("T2", "/work/j3", "/work/j3", emptyList()), projects, about))
  }

  @Test
  fun `a repository's row says its branch`() {
    assertEquals("main", branchNote(initialised = true, branch = "main", head = "3f2a9c1"))
    assertEquals("detached at 3f2a9c1", branchNote(initialised = true, branch = null, head = "3f2a9c1"))
    assertEquals("not initialised", branchNote(initialised = false, branch = null, head = null))
    // Nothing is known: nothing is said.
    assertEquals(null, branchNote(initialised = true, branch = null, head = null))
  }

  @Test
  fun `the repositories below a root are named by their folders from it, with more than one only`() {
    val repos = listOf(repo("/work/s/backend", "/work/s"), repo("/work/s/web", "/work/s"), repo("/work/s/backend/libs/proto", "/work/s", RepoKind.SUBMODULE, initialised = false), repo("/elsewhere/x", "/work/s"))
    assertEquals(listOf("backend", "backend/libs/proto", "web"), reposBelow("/work/s", repos).map { it.first })
    // The root itself is a repository, with a submodule: the root is "" and is not a row.
    assertEquals(listOf("", "libs/proto"), reposBelow("/work/j3", listOf(repo("/work/j3", "/work/j3"), repo("/work/j3/libs/proto", "/work/j3", RepoKind.SUBMODULE))).map { it.first })
    assertEquals(emptyList<String>(), reposBelow("/work/j3", listOf(repo("/work/j3", "/work/j3"))).map { it.first })
  }

  private fun names(nodes: List<FileNode>, depth: Int = 0): List<String> =
    nodes.flatMap { node -> listOf("  ".repeat(depth) + node.name + (if (node.folder) "/" else "") + (node.note?.let { " ($it)" } ?: "")) + names(node.children, depth + 1) }

  @Test
  fun `a folder that is a repository carries its note, and is a row of its own`() {
    val paths = listOf("services/backend/src/A.kt", "services/web/index.ts", "README.md")
    val tree = fileTree(paths, emptyList(), notes = mapOf("services/backend" to "main", "services/web" to "detached at 3f2a9c1"))
    assertEquals(listOf("services/", "  backend/ (main)", "    src/", "      A.kt", "  web/ (detached at 3f2a9c1)", "    index.ts", "README.md"), names(tree))
    // A chain of single folders ends at a repository: its row is its own.
    val chained = fileTree(listOf("a/b/c/x.kt"), emptyList(), notes = mapOf("a/b" to "main"))
    assertEquals(listOf("a/b/ (main)", "  c/", "    x.kt"), names(chained))
    // An uninitialised submodule has no files: it is a row all the same.
    assertEquals(listOf("libs/proto/ (not initialised)", "a.kt"), names(fileTree(listOf("a.kt"), emptyList(), notes = mapOf("libs/proto" to "not initialised"))))
  }

  @Test
  fun `with several repositories a short list has the repository as its first level, with its count`() {
    val paths = listOf("backend/src/A.kt", "backend/src/B.kt", "backend/libs/proto/p.proto", "web/index.ts", "notes.txt")
    val changes = listOf(change("backend/src/A.kt"), change("web/index.ts", ChangeKind.ADDED))
    val repos = listOf("backend" to "backend", "backend/libs/proto" to "backend › libs/proto", "web" to "web")
    val tree = byRepository(paths, changes, repos)
    assertEquals(
      listOf("backend/ (2)", "  src/", "    A.kt", "    B.kt", "backend › libs/proto/ (1)", "  p.proto", "web/ (1)", "  index.ts", "notes.txt"),
      names(tree),
    )
    // Every row still knows its path from the root, and its status.
    assertEquals("backend/src/A.kt", tree[0].children[0].children[0].path)
    assertEquals(FileStatus.MODIFIED, tree[0].children[0].children[0].status)
    assertEquals("backend/libs/proto/p.proto", tree[1].children[0].path)
    assertEquals("backend/libs/proto", tree[1].path)
    assertEquals(FileStatus.ADDED, tree[2].children[0].status)
    // A repository with none of the files is not a row.
    assertEquals(listOf("web/ (1)", "  index.ts"), names(byRepository(listOf("web/index.ts"), emptyList(), repos)))
    // The root's own repository holds what no other does.
    assertEquals(listOf("j3/ (1)", "  a.kt", "libs/proto/ (1)", "  p.proto"), names(byRepository(listOf("a.kt", "libs/proto/p.proto"), emptyList(), listOf("" to "j3", "libs/proto" to "libs/proto"))))
  }

  @Test
  fun `the changes of every repository of a thread are told from its folder`() {
    assertEquals(listOf(change("backend/src/A.kt"), change("x.kt")), underRoot("/work/s", listOf("/work/s/backend" to listOf(change("src/A.kt")), "/work/s" to listOf(change("x.kt")), "/other" to listOf(change("y.kt")))))
  }

  @Test
  fun `the files of a repository inside the root are listed in its place`() {
    // The root's own list names a submodule as one entry, and nothing in it.
    val root = listOf("README.md", "libs/proto", "src/a.kt")
    assertEquals(
      listOf("README.md", "libs/proto/p.proto", "libs/proto/sub/q.proto", "src/a.kt"),
      withRepoFiles(root, listOf("libs/proto" to listOf("p.proto", "sub/q.proto"))),
    )
    // A repository that was not read, as one that is not initialised, keeps no entry of its own: it is a row by its note.
    assertEquals(listOf("README.md", "src/a.kt"), withRepoFiles(root, listOf("libs/proto" to emptyList())))
    assertEquals(root, withRepoFiles(root, emptyList()))
    // A walked folder has the files already: none is listed twice.
    assertEquals(listOf("backend/a.kt", "web/b.ts"), withRepoFiles(listOf("backend/a.kt", "web/b.ts"), listOf("backend" to listOf("a.kt"), "web" to listOf("b.ts"))))
  }

  @Test
  fun `the repositories of a thread stay its own while a file of it is in front`() {
    val own = listOf(repo("/trees/t1", "/work/j3"), repo("/trees/t1/libs/proto", "/work/j3", RepoKind.SUBMODULE))
    val ofProject = listOf(repo("/work/j3", "/work/j3"))
    val thread = Place.Thread("T1", "/work/j3", "/trees/t1", own)
    assertEquals(own, placeRepos(thread, null, null))
    // No conversation is in front: the place is every project, and the tree is still the thread's.
    val about = FilesRoot("T1", "T1", "/work/j3", "j3", "/trees/t1")
    assertEquals(own, placeRepos(Place.All(ofProject), about, "T1" to own))
    // What was remembered is of another thread: it is not used.
    assertEquals(ofProject, placeRepos(Place.All(ofProject), about, "T9" to own))
    assertEquals(ofProject, placeRepos(Place.All(ofProject), null, "T1" to own))
    assertEquals(emptyList<Repo>(), placeRepos(null, null, null))
  }

  @Test
  fun `a repository that became a link out of the folder is not listed through`() {
    val real = "/private/work/j3"
    // Every repository is where its path says, links resolved: also one behind a link that stays in the folder.
    assertEquals(
      mapOf("libs/proto" to Reach.THERE, "web" to Reach.THERE),
      reaches(real, listOf("libs/proto" to "/private/work/j3/libs/proto", "web" to "/private/work/j3/apps/web")),
    )
    // One leads out of the folder now: it is one row, and a repository below it is no row at all.
    assertEquals(
      mapOf("libs" to Reach.ELSEWHERE, "libs/proto" to Reach.HIDDEN, "libs/proto/deep" to Reach.HIDDEN, "web" to Reach.THERE),
      reaches(real, listOf("libs" to "/elsewhere/libs", "libs/proto" to "/elsewhere/libs/proto", "libs/proto/deep" to "/elsewhere/libs/proto/deep", "web" to "/private/work/j3/web")),
    )
    // A folder next to it whose name starts the same is not below it.
    assertEquals(mapOf("libs" to Reach.ELSEWHERE, "libs-old" to Reach.THERE), reaches(real, listOf("libs" to "/elsewhere", "libs-old" to "/private/work/j3/libs-old")))
    // A folder whose path starts like the folder's is outside it; so is the folder itself, and a folder above it.
    assertEquals(
      mapOf("a" to Reach.ELSEWHERE, "b" to Reach.ELSEWHERE, "c" to Reach.ELSEWHERE),
      reaches(real, listOf("a" to "/private/work/j3-other/a", "b" to "/private/work/j3", "c" to "/private/work")),
    )
    // One that is gone is no row, and nothing below it; a folder that cannot be resolved has no repository to list.
    assertEquals(mapOf("gone" to Reach.HIDDEN, "gone/sub" to Reach.HIDDEN, "web" to Reach.THERE), reaches(real, listOf("gone" to null, "gone/sub" to null, "web" to "/private/work/j3/web")))
    assertEquals(mapOf("web" to Reach.HIDDEN), reaches(null, listOf("web" to "/private/work/j3/web")))
    assertEquals(mapOf("web" to Reach.THERE), reaches("/private/work/j3/", listOf("web" to "/private/work/j3/web")))
    // The row says so after the name, and holds nothing.
    assertEquals("now leads elsewhere", LEADS_ELSEWHERE)
    assertEquals(listOf(FileNode("libs", "libs", folder = true, note = LEADS_ELSEWHERE), FileNode("a.kt", "a.kt", folder = false)), fileTree(listOf("a.kt"), emptyList(), notes = mapOf("libs" to LEADS_ELSEWHERE)))
  }

  @Test
  fun `a repository inside a repository inside the root is listed once`() {
    // Each list names the repository inside it as one entry: the root names a, and a names b.
    val merged = withRepoFiles(listOf("README.md", "a"), listOf("a" to listOf("b", "y.kt"), "a/b" to listOf("x.kt")))
    assertEquals(listOf("README.md", "a/b/x.kt", "a/y.kt"), merged)
    val tree = fileTree(merged, emptyList(), notes = mapOf("a" to "main", "a/b" to "main"))
    val a = tree.single { it.name == "a" }
    // One folder row b, and no file row b.
    assertEquals(listOf("b" to true, "y.kt" to false), a.children.map { it.name to it.folder })
    assertEquals(listOf("x.kt"), a.children[0].children.map { it.name })
    // At any depth, and whatever the order of the lists; a repository with nothing read is no file row either.
    val deep = listOf("a/b/c" to listOf("z.kt"), "a/b" to listOf("c", "x.kt"), "a" to listOf("b"), "d" to listOf("e"), "d/e" to emptyList())
    assertEquals(listOf("a/b/c/z.kt", "a/b/x.kt"), withRepoFiles(listOf("a", "d"), deep))
    // A file whose name starts like a repository's stays.
    assertEquals(listOf("a/b.kt", "a/b/x.kt"), withRepoFiles(listOf("a"), listOf("a" to listOf("b", "b.kt"), "a/b" to listOf("x.kt"))))
  }

  @Test
  fun `git is asked only for a repository that is in the folder, and by its real path`() {
    val below = listOf(
      "" to repo("/work/j3", "/work/j3"), "libs" to repo("/work/j3/libs", "/work/j3", RepoKind.SUBMODULE), "libs/deep" to repo("/work/j3/libs/deep", "/work/j3", RepoKind.SUBMODULE),
      "raw" to repo("/work/j3/raw", "/work/j3", RepoKind.SUBMODULE, initialised = false), "web" to repo("/work/j3/web", "/work/j3", RepoKind.SUBMODULE),
    )
    val reals = mapOf("/work/j3/libs" to "/elsewhere/libs", "/work/j3/libs/deep" to "/elsewhere/libs/deep", "/work/j3/raw" to "/private/work/j3/raw", "/work/j3/web" to "/private/work/j3/web")
    val asked = ArrayList<String>()
    val read = readRepos(
      "/private/work/j3", below, real = { reals[it] },
      note = { root, repo -> asked += "note $root"; if (repo.initialised) "main" else "not initialised" }, files = { root -> asked += "files $root"; listOf("a.ts") },
    )
    // Nothing is asked of the repository that leads out, of the one below it, or by a path that was not resolved.
    assertEquals(listOf("files /private/work/j3/web", "note /private/work/j3/raw", "note /private/work/j3/web"), asked.sorted())
    assertEquals(mapOf("libs" to LEADS_ELSEWHERE, "raw" to "not initialised", "web" to "main"), read.notes)
    assertEquals(listOf("libs" to emptyList(), "libs/deep" to emptyList(), "raw" to emptyList(), "web" to listOf("a.ts")), read.files)
    assertEquals(setOf("libs", "libs/deep"), read.blocked)
    // A folder that cannot be resolved: nothing is asked.
    asked.clear()
    assertEquals(setOf("libs", "libs/deep", "raw", "web"), readRepos(null, below, { reals[it] }, { _, _ -> asked += "note"; null }, { asked += "files"; emptyList() }).blocked)
    assertEquals(emptyList<String>(), asked)
  }

  @Test
  fun `nothing is listed at or below a repository that is not read`() {
    val listed = listOf("README.md", "libs", "libs/", "libs/a.kt", "libs/deep/b.kt", "libs-old/a.kt", "web/libs/c.kt")
    assertEquals(listOf("README.md", "libs-old/a.kt", "web/libs/c.kt"), withoutBlocked(listed, setOf("libs", "libs/deep")))
    assertEquals(listed, withoutBlocked(listed, emptySet()))
    // The row of the one that leads out holds nothing, also when the root's own list names files in it.
    val merged = withoutBlocked(withRepoFiles(listOf("README.md", "libs/a.kt", "web"), listOf("libs" to emptyList(), "web" to listOf("libs", "c.kt"), "web/libs" to emptyList())), setOf("libs", "web/libs"))
    assertEquals(listOf("README.md", "web/c.kt"), merged)
    assertEquals(emptyList<FileNode>(), fileTree(merged, emptyList(), notes = mapOf("libs" to LEADS_ELSEWHERE)).single { it.name == "libs" }.children)
  }

  @Test
  fun `a repository that a list names with a slash at its end is no file row`() {
    // git names a repository that it does not track with a slash at its end.
    assertEquals(listOf("a/b/x.kt"), withRepoFiles(listOf("a"), listOf("a" to listOf("b/"), "a/b" to listOf("x.kt"))))
    assertEquals(listOf("a/x.kt", "r.md"), withRepoFiles(listOf("a/", "r.md"), listOf("a" to listOf("x.kt"))))
    // Another folder that git names so stays as it is.
    assertEquals(listOf("a/x.kt", "other/"), withRepoFiles(listOf("a/", "other/"), listOf("a" to listOf("x.kt"))))
  }

  @Test
  fun `a link keeps its mark in the short list of a place with several repositories`() {
    val rows = byRepository(listOf("web/to-app", "web/app.kt", "loose-link"), emptyList(), listOf("web" to "web"), links = mapOf("web/to-app" to "app.kt", "loose-link" to "/etc/hosts"))
    val all = generateSequence(rows) { level -> level.flatMap { it.children }.takeIf { it.isNotEmpty() } }.flatten().toList()
    assertEquals("app.kt", all.first { it.path == "web/to-app" }.link)
    assertEquals(null, all.first { it.path == "web/app.kt" }.link)
    assertEquals("/etc/hosts", all.first { it.path == "loose-link" }.link)
  }
}
