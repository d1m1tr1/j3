package j3.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PictureHostsPageTest {
  @Test
  fun `remembered hosts are listed by project name, then host, each with its project`() {
    val rows = hostRows(mapOf("/w/zeta" to listOf("b.com", "a.com"), "/w/Alpha/" to listOf("img.shields.io")))
    assertEquals(
      listOf(HostRow("Alpha", "/w/Alpha/", "img.shields.io"), HostRow("zeta", "/w/zeta", "a.com"), HostRow("zeta", "/w/zeta", "b.com")),
      rows,
    )
    assertEquals(emptyList<HostRow>(), hostRows(emptyMap()))
  }
}
