package j3.repos

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RepoScanTest {
  private fun folder(name: String) = Entry(name, folder = true, link = false)
  private fun file(name: String) = Entry(name, folder = false, link = false)

  /** A file system from a map of folder to its entries. A folder that is not in the map is empty. */
  private fun tree(vararg folders: Pair<String, List<Entry>>): (String) -> List<Entry>? {
    val map = folders.toMap()
    return { map[it] ?: emptyList() }
  }

  private val git = folder(".git")

  @Test
  fun `the project folder itself is a repository when it has a git folder or a git file`() {
    assertEquals(listOf(Repo("/p/app", "/p/app", "app", RepoKind.SELF)), scanFolder("/p/app", tree("/p/app" to listOf(git, folder("src")))).repos)
    assertEquals(listOf(Repo("/p/app", "/p/app", "app", RepoKind.SELF)), scanFolder("/p/app", tree("/p/app" to listOf(file(".git")))).repos)
    assertEquals(emptyList<Repo>(), scanFolder("/p/app", tree("/p/app" to listOf(folder("src")))).repos)
  }

  @Test
  fun `a folder with git below the project is a sibling, up to two levels down, and is not descended into`() {
    val list = tree(
      "/p/s" to listOf(folder("backend"), folder("web"), folder("tools"), file("README.md")),
      "/p/s/backend" to listOf(git, folder("inner")),
      "/p/s/backend/inner" to listOf(git),
      "/p/s/web" to listOf(file(".git")),
      "/p/s/tools" to listOf(folder("deploy"), folder("deep")),
      "/p/s/tools/deploy" to listOf(git),
      "/p/s/tools/deep" to listOf(folder("three")),
      "/p/s/tools/deep/three" to listOf(git),
    )
    val result = scanFolder("/p/s", list)
    assertEquals(
      listOf(Repo("/p/s/backend", "/p/s", "backend", RepoKind.SIBLING), Repo("/p/s/web", "/p/s", "web", RepoKind.SIBLING), Repo("/p/s/tools/deploy", "/p/s", "tools/deploy", RepoKind.SIBLING)),
      result.repos,
    )
    assertFalse(result.capped)
    // The project, its three folders, and the two folders of tools: the folder inside backend and the third level are not looked at.
    assertEquals(6, result.looked)
  }

  @Test
  fun `a repository inside the folder of another counts as a sibling`() {
    val list = tree("/p/j3" to listOf(git, folder("platform"), folder("docs")), "/p/j3/platform" to listOf(git))
    assertEquals(
      listOf(Repo("/p/j3", "/p/j3", "j3", RepoKind.SELF), Repo("/p/j3/platform", "/p/j3", "platform", RepoKind.SIBLING)),
      scanFolder("/p/j3", list).repos,
    )
  }

  @Test
  fun `hidden folders, folders of dependencies and build output are skipped by name`() {
    val skipped = listOf(".cache", "node_modules", "vendor", "build", "out", "dist", "target", "bazel-bin", "bazel-out", "Pods", "DerivedData", "__pycache__")
    val list = tree(*(listOf("/p/s" to (skipped + "real").map { folder(it) }) + (skipped + "real").map { "/p/s/$it" to listOf(git) }).toTypedArray())
    val result = scanFolder("/p/s", list)
    assertEquals(listOf("real"), result.repos.map { it.name })
    assertEquals(2, result.looked)
    for (name in skipped) assertTrue(skippedByName(name), name)
    for (name in listOf("bazel", "builds", "output", "src", "Vendor")) assertFalse(skippedByName(name), name)
  }

  @Test
  fun `links are never followed, and a git entry that is a link makes no repository`() {
    val list = tree(
      "/p/s" to listOf(Entry("linked", folder = true, link = true), folder("odd")),
      "/p/s/linked" to listOf(git),
      "/p/s/odd" to listOf(Entry(".git", folder = true, link = true)),
    )
    val result = scanFolder("/p/s", list)
    assertEquals(emptyList<Repo>(), result.repos)
    assertEquals(2, result.looked)
  }

  @Test
  fun `a folder that cannot be listed is passed over`() {
    val result = scanFolder("/p/s", { if (it == "/p/s") listOf(folder("locked"), folder("web")) else if (it == "/p/s/web") listOf(git) else null })
    assertEquals(listOf("web"), result.repos.map { it.name })
    assertEquals(emptyList<Repo>(), scanFolder("/p/gone", { null }).repos)
  }

  @Test
  fun `a project of 40 000 folders is looked at up to the cap, and the result says so`() {
    // 200 folders, each with 200 folders, none of them a repository but the last one of the first level.
    var asked = 0
    val result = scanFolder("/p/big", { path ->
      asked++
      val depth = path.removePrefix("/p/big").count { it == '/' }
      when {
        depth == 0 -> (0 until 200).map { folder("d$it") }
        depth == 1 -> (0 until 200).map { folder("m$it") }
        else -> emptyList()
      }
    })
    assertEquals(2000, result.looked)
    assertEquals(2000, asked)
    assertTrue(result.capped)
    assertEquals("Looked at 2000 folders; some repositories may be missing", scanNote(result))
    assertNull(scanNote(ScanResult(emptyList(), 12, capped = false)))
  }

  @Test
  fun `the paths of submodules are read from gitmodules, and a path that leaves the repository is refused`() {
    val text = """
      [submodule "libs/proto"]
      	path = libs/proto
      	url = ../proto.git
      [submodule "later"]
        path=libs/later
      [submodule "quoted"]
      	path = "with space/x"
      [submodule "up"]
      	path = ../outside
      [submodule "mid"]
      	path = libs/../../outside
      [submodule "abs"]
      	path = /etc
      [submodule "empty"]
      	path =
      [submodule "nul"]
      	path = a${'\u0000'}b
      [submodule "escaped"]
      	path = "a\nb"
      [submodule "dash"]
      	path = -x
      [other]
      	path = not/a/submodule
    """.trimIndent()
    assertEquals(listOf("libs/proto", "libs/later", "with space/x", "-x"), submodulePaths(text))
    assertEquals(emptyList<String>(), submodulePaths(""))
    // The same path twice is one submodule, and a slash at the end is not part of it.
    assertEquals(listOf("a"), submodulePaths("[submodule \"a\"]\npath = a/\n[submodule \"b\"]\npath = a\n"))
    assertEquals(emptyList<String>(), submodulePaths("[submodule \"g\"]\npath = .git/modules/x\n"))
  }

  @Test
  fun `the states of submodules are read from git submodule status`() {
    val a = "a".repeat(40)
    val b = "b".repeat(40)
    val output = " $a libs/proto (v1.2-3-gabc)\n-$b libs/later\n+$a moved here (heads/main)\nU$b conflicted\n"
    assertEquals(
      mapOf(
        "libs/proto" to SubmoduleState(SubmoduleStatus.OK, a),
        "libs/later" to SubmoduleState(SubmoduleStatus.NOT_INITIALISED, b),
        "moved here" to SubmoduleState(SubmoduleStatus.MOVED, a),
        "conflicted" to SubmoduleState(SubmoduleStatus.CONFLICT, b),
      ),
      submoduleStates(output),
    )
    assertEquals(emptyMap<String, SubmoduleState>(), submoduleStates("fatal: not a git repository\n"))
  }

  private val backend = Repo("/p/s/backend", "/p/s", "backend", RepoKind.SIBLING)
  private val web = Repo("/p/s/web", "/p/s", "web", RepoKind.SIBLING)
  private val id = "a".repeat(40)

  @Test
  fun `submodules are added under their repository, at any depth, and one that is not initialised is listed and not read`() {
    val asked = ArrayList<String>()
    val read = { root: String ->
      asked += root
      when (root) {
        "/p/s/backend" -> "[submodule \"p\"]\npath = libs/proto\n[submodule \"l\"]\npath = libs/later\n" to " $id libs/proto (x)\n-$id libs/later\n"
        "/p/s/backend/libs/proto" -> "[submodule \"d\"]\npath = deep/er\n" to " $id deep/er (x)\n"
        else -> null to null
      }
    }
    val all = withSubmodules(listOf(backend, web), read = read)
    val proto = Repo("/p/s/backend/libs/proto", "/p/s", "backend/libs/proto", RepoKind.SUBMODULE, parent = "/p/s/backend")
    assertEquals(
      listOf(
        backend, proto,
        Repo("/p/s/backend/libs/proto/deep/er", "/p/s", "backend/libs/proto/deep/er", RepoKind.SUBMODULE, parent = "/p/s/backend/libs/proto"),
        Repo("/p/s/backend/libs/later", "/p/s", "backend/libs/later", RepoKind.SUBMODULE, parent = "/p/s/backend", initialised = false),
        web,
      ),
      all,
    )
    assertFalse("/p/s/backend/libs/later" in asked)
    assertEquals(4, asked.size)
    assertEquals(listOf("backend", "backend › libs/proto", "backend › libs/proto › deep/er", "backend › libs/later", "web"), all.map { repoLabel(it, all) })
  }

  @Test
  fun `a submodule that the scan found as a folder with git is a submodule, once`() {
    val found = Repo("/p/s/backend/proto", "/p/s", "backend/proto", RepoKind.SIBLING)
    val all = withSubmodules(listOf(backend, found)) { root -> if (root == "/p/s/backend") "[submodule \"p\"]\npath = proto\n" to " $id proto (x)\n" else null to null }
    assertEquals(listOf(backend, Repo("/p/s/backend/proto", "/p/s", "backend/proto", RepoKind.SUBMODULE, parent = "/p/s/backend")), all)
  }

  @Test
  fun `a submodule whose state git did not say is listed as not initialised`() {
    val all = withSubmodules(listOf(backend)) { "[submodule \"p\"]\npath = proto\n" to null }
    assertEquals(listOf(false), all.filter { it.kind == RepoKind.SUBMODULE }.map { it.initialised })
  }

  @Test
  fun `a submodule whose folder leaves the project through a link is not listed and not followed`() {
    val asked = ArrayList<String>()
    val all = withSubmodules(listOf(backend), inside = { root, path -> !(root == "/p/s/backend" && path == "linked") }) { root ->
      asked += root
      if (root == "/p/s/backend") "[submodule \"l\"]\npath = linked\n[submodule \"u\"]\npath = ../up\n[submodule \"a\"]\npath = /abs\n[submodule \"ok\"]\npath = ok\n" to " $id linked (x)\n $id ok (x)\n"
      else null to null
    }
    assertEquals(listOf("backend", "backend/ok"), all.map { it.name })
    assertEquals(listOf("/p/s/backend", "/p/s/backend/ok"), asked)
  }

  @Test
  fun `submodules are read to five levels and two hundred repositories, and no further`() {
    // Every repository has one submodule: a chain without end.
    val chain = withSubmodules(listOf(backend)) { "[submodule \"n\"]\npath = n\n" to " $id n (x)\n" }
    assertEquals(6, chain.size)
    // Every repository has three hundred.
    val wide = withSubmodules(listOf(backend)) { root ->
      if (root == "/p/s/backend") (0 until 300).joinToString("") { "[submodule \"s$it\"]\npath = s$it\n" } to (0 until 300).joinToString("") { " $id s$it (x)\n" } else null to null
    }
    assertEquals(200, wide.size)
  }

  @Test
  fun `a repository is named by its path in the project, and the project itself by its folder`() {
    val self = Repo("/p/app", "/p/app", "app", RepoKind.SELF)
    val sub = Repo("/p/app/libs/x", "/p/app", "libs/x", RepoKind.SUBMODULE, parent = "/p/app")
    assertEquals("app", repoLabel(self, listOf(self, sub)))
    assertEquals("app › libs/x", repoLabel(sub, listOf(self, sub)))
    // A submodule whose repository is not in the list is named by its path.
    assertEquals("libs/x", repoLabel(sub, listOf(sub)))
  }

  @Test
  fun `the state of submodules is said from the index of their repository, in the form of git submodule status`() {
    val a = "a".repeat(40)
    val b = "b".repeat(40)
    val index = listOf("160000 $a 0\tlibs/proto", "160000 $b 0\tlibs/later", "160000 $a 1\tconflicted", "160000 $b 2\tconflicted", "100644 $a 0\tREADME.md", "junk")
    val status = statusFromIndex(index) { it == "libs/proto" || it == "conflicted" }
    assertEquals(" $a libs/proto (index)\n-$b libs/later\nU$a conflicted (index)\n", status)
    assertEquals(
      mapOf("libs/proto" to SubmoduleState(SubmoduleStatus.OK, a), "libs/later" to SubmoduleState(SubmoduleStatus.NOT_INITIALISED, b), "conflicted" to SubmoduleState(SubmoduleStatus.CONFLICT, a)),
      submoduleStates(status),
    )
  }

  @Test
  fun `a path with brackets or a blank at its end comes through the status text as it is`() {
    val a = "a".repeat(40)
    val status = statusFromIndex(listOf("160000 $a 0\tlib (copy)", "160000 $a 0\tlib", "160000 $a 0\tend "), initialised = { it != "lib" })
    assertEquals(
      mapOf("lib (copy)" to SubmoduleState(SubmoduleStatus.OK, a), "lib" to SubmoduleState(SubmoduleStatus.NOT_INITIALISED, a), "end " to SubmoduleState(SubmoduleStatus.OK, a)),
      submoduleStates(status),
    )
  }

  @Test
  fun `a submodule in conflict that has no repository in its folder is not initialised`() {
    val a = "a".repeat(40)
    val states = submoduleStates(statusFromIndex(listOf("160000 $a 1\tgone", "160000 $a 2\tgone", "160000 $a 1\tthere"), initialised = { it == "there" }))
    assertEquals(mapOf("gone" to SubmoduleState(SubmoduleStatus.NOT_INITIALISED, a), "there" to SubmoduleState(SubmoduleStatus.CONFLICT, a)), states)
  }

  @Test
  fun `no more folders are kept for the next level than the scan may still look at`() {
    var listed = 0
    // One folder with a million folders in it: the scan asks about its cap of them, and says that it stopped.
    val result = scanFolder("/p/wide", { path -> listed++; if (path == "/p/wide") (0 until 100_000).map { folder("d$it") } else emptyList() }, maxFolders = 50)
    assertEquals(50, result.looked)
    assertEquals(50, listed)
    assertTrue(result.capped)
    assertEquals(49, scanQueueFor(entries = (0 until 100_000).map { folder("d$it") }, room = 49).size)
  }

  @Test
  fun `the scan passes over the folders that it is told to, and they do not cap it`() {
    val list = tree(
      "/h" to listOf(folder("Library"), folder("Documents"), folder("work")),
      "/h/Library" to listOf(git), "/h/Documents" to listOf(folder("site")), "/h/Documents/site" to listOf(git), "/h/work" to listOf(git),
    )
    val result = scanFolder("/h", list, passOver = { j3.projects.passedOver(it, "/h", "/h") })
    assertEquals(listOf("work"), result.repos.map { it.name })
    assertFalse(result.capped)
  }

  @Test
  fun `a home folder is scanned at its top only`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
    // A temporary folder stands in for the home folder.
    val home = dir.toRealPath().resolve("me")
    java.nio.file.Files.createDirectories(home.resolve(".git"))
    java.nio.file.Files.createDirectories(home.resolve("work/.git"))
    val atHome = scanProject(home.toString(), home = home.toString())
    assertEquals(listOf(RepoKind.SELF), atHome.repos.map { it.kind })
    assertEquals(1, atHome.looked)
    val elsewhere = scanProject(home.toString(), home = dir.resolve("other").toString())
    assertEquals(listOf(RepoKind.SELF, RepoKind.SIBLING), elsewhere.repos.map { it.kind })
  }

  @Test
  fun `the submodules of a repository at the home folder are not read`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
    // A temporary folder stands in for the home folder.
    val home = dir.toRealPath().resolve("me")
    java.nio.file.Files.createDirectories(home.resolve(".git"))
    java.nio.file.Files.writeString(home.resolve(".gitmodules"), "[submodule \"site\"]\n\tpath = Documents/site\n")
    assertEquals(listOf(RepoKind.SELF), scanProject(home.toString(), home = home.toString()).repos.map { it.kind })
    assertEquals(listOf(RepoKind.SELF, RepoKind.SUBMODULE), scanProject(home.toString(), home = dir.resolve("other").toString()).repos.map { it.kind })
  }
}
