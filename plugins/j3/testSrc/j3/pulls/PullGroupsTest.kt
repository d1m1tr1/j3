package j3.pulls

import j3.repos.Repo
import j3.repos.RepoKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PullGroupsTest {
  private val shop = Repo("/shop", "/shop", "shop", RepoKind.SELF)
  private fun child(name: String) = Repo("/shop/$name", "/shop", name, RepoKind.SIBLING)
  private val api = child("backend")
  private val calls = mutableListOf<String>()
  private var prepared = 0
  private val chips = mutableListOf<String>()
  private val reader = PullReader()
  private var time = 0L

  private fun read(
    repos: List<Repo>, expanded: Set<String> = emptySet(), slug: (Repo) -> String? = { "acme/${it.name}" },
    result: (String) -> GhResult = {
      GhResult.Done("""[{"number":45,"title":"Totals","state":"OPEN","isDraft":false,"headRefName":"same","baseRefName":"main","url":"https://github.com/$it/pull/45"}]""")
    },
  ) = reader.read(PullsAsk("/shop", false), repos, expanded, "same", { time }, { true }, slug,
                  { repo, address -> calls.add(repo.root); result(address) }, { mapOf("same" to "thread") },
                  {
                    prepared++
                    { pulls, _ -> chips.addAll(pulls.map { it.url }) }
                  }, {})

  @Test fun `empty scan and local repositories never call gh`() {
    assertTrue(read(emptyList()) is PullsView.Failed)
    val view = read(listOf(shop, api), slug = { null })
    assertEquals(PullsMessage("No pull requests here", "None of the 2 repositories is on GitHub."), pullsMessage(view, true))
    assertTrue(calls.isEmpty())
  }

  @Test fun `one inner repository has no thread or review or chip`() {
    val view = read(listOf(api)) as PullsView.Shown
    assertNull(view.rows.single().threadId)
    assertNull(view.ownRead())
    assertEquals(0, prepared)
    assertTrue(chips.isEmpty())
  }

  @Test fun `only the project list updates chips even with the same branch and number`() {
    val view = read(listOf(shop, api, child("copy")), slug = { if (it == api) "acme/shop-api" else "ACME/shop" }) as PullsView.Grouped
    assertEquals(listOf("shop", "backend"), view.groups.map { it.name })
    assertEquals(listOf("thread", null), view.groups.map { it.rows.single().threadId })
    assertEquals(listOf(view.ownRead()!!.rows.single().url), chips)
    assertEquals(listOf(shop.root, api.root), calls)
  }

  @Test fun `a failed group leaves the others visible`() {
    val view = read(listOf(shop, api, child("local")), slug = { if (it.name == "local") null else "acme/${it.name}" }) {
      if (it == "acme/shop") GhResult.Done("[]") else GhResult.Problem(GhProblem.Network)
    } as PullsView.Grouped
    assertEquals("GitHub could not be reached.", view.groups[1].error)
    assertNull(view.groups.last().slug)
  }

  @Test fun `missing gh stops once and offers each compare page`() {
    val view = read(listOf(shop, api)) { GhResult.Problem(GhProblem.NotInstalled) } as PullsView.Failed
    assertEquals(1, calls.size)
    assertEquals(listOf("https://github.com/acme/shop/compare/same?expand=1", "https://github.com/acme/backend/compare"),
                 view.choices.map { it.url })
  }

  @Test fun `each repository waits its own minute and deferred groups read only on demand`() {
    val sub = child("lib").copy(kind = RepoKind.SUBMODULE, parent = shop.root)
    val repos = listOf(shop, sub) + (1..12).map { child("repo$it") }
    read(repos)
    assertEquals(12, calls.size)
    time = 500
    read(repos, setOf(sub.root, repos.last().root))
    assertEquals(listOf(sub.root, repos.last().root), calls.drop(12))
    time = 60_000
    read(repos, setOf(sub.root, repos.last().root))
    assertEquals(26, calls.size)
  }

  @Test fun `two children do not create or clear a project chip`() {
    val view = read(listOf(api, child("site"))) { GhResult.Done("[]") } as PullsView.Grouped
    assertNull(view.ownRead())
    assertEquals(2, calls.size)
    assertEquals(0, prepared)
    assertTrue(chips.isEmpty())
  }

  @Test fun `sign in applies to the whole panel`() {
    val view = read(listOf(shop, api)) { GhResult.Problem(GhProblem.NotSignedIn) } as PullsView.Failed
    assertEquals(GhProblem.NotSignedIn, view.problem)
    assertTrue(view.multiple)
    assertTrue(view.choices.isEmpty())
    assertEquals(1, calls.size)
  }

  @Test fun `the sheet names the destination and only changed siblings`() {
    assertNull(shipRepositories(listOf(shop), shop.root, "acme/shop", emptySet()))
    val info = shipRepositories(listOf(shop, api, child("clean")), shop.root, "acme/shop", setOf(shop.root, api.root))!!
    assertEquals("shop", info.name)
    assertEquals("acme/shop", info.slug)
    assertEquals("Changes in backend stay as they are. They are not part of this pull request.", info.note)
  }
}
