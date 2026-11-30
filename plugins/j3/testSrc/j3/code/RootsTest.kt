package j3.code

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class RootsTest {
  @Test
  fun `the deepest root holds the file`() {
    val roots = listOf(CodeRoot("/p", "/p", null, null), CodeRoot("/p/libs/core", "/p", null, null), CodeRoot("/w/t1", "/p", "t1", "/p"))
    assertEquals("/p/libs/core", rootOf("/p/libs/core/a.go", roots)?.root)
    assertEquals("/p", rootOf("/p/libs/corex/a.go", roots)?.root)
    assertEquals("/w/t1", rootOf("/w/t1/a.go", roots)?.root)
    assertNull(rootOf("/pp/a.go", roots))
    assertNull(rootOf("/elsewhere/a.go", roots))
  }

  @Test
  fun `a worktree never looks into its own main checkout`() {
    val api = CodeRoot("/p/api", "/p", null, null)
    val web = CodeRoot("/p/web", "/p", null, null)
    val t1 = CodeRoot("/w/t1", "/p", "t1", "/p/api")
    val t2 = CodeRoot("/w/t2", "/p", "t2", "/p/api")
    val other = CodeRoot("/q", "/q", null, null)
    val roots = listOf(api, web, t1, t2, other)
    assertEquals(listOf("/w/t1", "/p/web"), viewsFor(t1, roots).map { it.root })
    assertEquals(listOf("/p/api", "/p/web"), viewsFor(api, roots).map { it.root })
    assertEquals(listOf("/q"), viewsFor(other, roots).map { it.root })
  }

  @Test
  fun `a thread with a worktree of the sibling too sees that worktree, not the sibling's main checkout`() {
    val api = CodeRoot("/p/api", "/p", null, null)
    val web = CodeRoot("/p/web", "/p", null, null)
    val t1api = CodeRoot("/w/t1/api", "/p", "t1", "/p/api")
    val t1web = CodeRoot("/w/t1/web", "/p", "t1", "/p/web")
    assertEquals(listOf("/w/t1/api", "/w/t1/web"), viewsFor(t1api, listOf(api, web, t1api, t1web)).map { it.root })
  }
}
