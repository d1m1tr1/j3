package j3.update

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A copy of the answer of `releases/latest` for v0.1.3, written by hand with the fields seen on 2026-12-14. */
internal fun answerOf(
  tag: String = "v0.1.3", draft: String = "false", prerelease: String = "false", body: String = "New\\n- a thing",
  assets: String? = ASSETS, page: String = "https://github.com/d1m1tr1/j3/releases/tag/v0.1.3",
): String = """{"url":"https://api.github.com/repos/d1m1tr1/j3/releases/1","html_url":"$page","tag_name":"$tag","name":"j3 $tag",
  "draft":$draft,"prerelease":$prerelease,"body":"$body"${if (assets == null) "" else ",\"assets\":$assets"}}"""

internal const val HEX: String = "8f2c1d6a4b3e5f708192a3b4c5d6e7f8091a2b3c4d5e6f708192a3b4c5d6e7f8"

internal const val ASSETS: String = """[
  {"name":"j3-aarch64.dmg","size":588995614,"browser_download_url":"https://github.com/d1m1tr1/j3/releases/download/v0.1.3/j3-aarch64.dmg","digest":"sha256:$HEX"},
  {"name":"j3-aarch64.dmg.sha256","size":82,"browser_download_url":"https://github.com/d1m1tr1/j3/releases/download/v0.1.3/j3-aarch64.dmg.sha256","digest":"sha256:$HEX"},
  {"name":"j3.exe","size":400000000,"browser_download_url":"https://github.com/d1m1tr1/j3/releases/download/v0.1.3/j3.exe","digest":"sha256:$HEX"},
  {"name":"j3.exe.sha256","size":72,"browser_download_url":"https://github.com/d1m1tr1/j3/releases/download/v0.1.3/j3.exe.sha256","digest":"sha256:$HEX"},
  {"name":"j3.tar.gz","size":500000000,"browser_download_url":"https://github.com/d1m1tr1/j3/releases/download/v0.1.3/j3.tar.gz","digest":"sha256:$HEX"},
  {"name":"j3.tar.gz.sha256","size":75,"browser_download_url":"https://github.com/d1m1tr1/j3/releases/download/v0.1.3/j3.tar.gz.sha256","digest":"sha256:$HEX"},
  {"name":"j3-aarch64.dmg.spdx.json","size":1000,"browser_download_url":"https://github.com/d1m1tr1/j3/releases/download/v0.1.3/j3-aarch64.dmg.spdx.json"}
]"""

class ReleaseTest {
  @Test
  fun `the answer of v0_1_3 gives its version, page, notes and files with their checksums`() {
    val release = releaseOf(answerOf())!!
    assertEquals("0.1.3", release.version)
    assertEquals("v0.1.3", release.tag)
    assertEquals("https://github.com/d1m1tr1/j3/releases/tag/v0.1.3", release.page)
    assertEquals("New\n- a thing", release.notes)
    assertEquals(7, release.assets.size)
    val dmg = release.assets.first()
    assertEquals(Asset("j3-aarch64.dmg", 588_995_614, "https://github.com/d1m1tr1/j3/releases/download/v0.1.3/j3-aarch64.dmg", HEX), dmg)
    assertNull(release.assets.last().sha256)
  }

  @Test
  fun `a draft, a pre-release, a tag that is no version and an answer that is no JSON are no release`() {
    assertNull(releaseOf(answerOf(draft = "true")))
    assertNull(releaseOf(answerOf(prerelease = "true")))
    assertNull(releaseOf(answerOf(draft = "\"false\"")))
    assertNull(releaseOf(answerOf(tag = "v0.1.4-rc1")))
    assertNull(releaseOf(answerOf(tag = "latest")))
    assertNull(releaseOf("not json"))
    assertNull(releaseOf("[1,2]"))
    assertEquals("latest", tagOf(answerOf(tag = "latest")))
  }

  @Test
  fun `a tag without v is a version, and a release without files has none`() {
    assertEquals("0.1.4", releaseOf(answerOf(tag = "0.1.4"))!!.version)
    assertEquals(emptyList<Asset>(), releaseOf(answerOf(assets = null))!!.assets)
  }

  @Test
  fun `a digest that is not sha256 and 64 hex gives no checksum`() {
    for (digest in listOf("md5:$HEX", "sha256:${HEX.drop(1)}", "sha256:${HEX}0", "sha256:${HEX.replaceFirst('8', 'g')}", HEX)) {
      val assets = """[{"name":"j3-aarch64.dmg","size":1,"browser_download_url":"https://x","digest":"$digest"}]"""
      assertNull(releaseOf(answerOf(assets = assets))!!.assets.single().sha256, digest)
    }
    assertEquals(HEX, sha256OfDigest("sha256:" + HEX.uppercase()))
  }

  @Test
  fun `a page that is not of j3's releases is not kept`() {
    assertEquals(RELEASES_LATEST_PAGE, releaseOf(answerOf(page = "https://evil.example/releases/"))!!.page)
    assertEquals(RELEASES_LATEST_PAGE, releaseOf(answerOf(page = "http://github.com/d1m1tr1/j3/releases/tag/v0.1.3"))!!.page)
  }

  @Test
  fun `a body of 300,000 characters is read, and its notes are cut`() {
    val body = ("a line of the notes\\n").repeat(15_000)
    val release = releaseOf(answerOf(body = body))!!
    val (text, cut) = releaseNotes(release.notes)
    assertTrue(cut)
    assertTrue(text.length <= 20_000)
  }

  @Test
  fun `versions are compared number by number`() {
    assertTrue(compareJ3Versions("0.1.3", "0.1.4")!! < 0)
    assertEquals(0, compareJ3Versions("0.1", "0.1.0"))
    assertTrue(compareJ3Versions("0.10", "0.9")!! > 0)
    assertNull(compareJ3Versions("abc", "0.1"))
    assertNull(compareJ3Versions("0.1", "v0.1"))
    assertTrue(compareJ3Versions("0.99999999999999999999", "0.1")!! > 0)
  }

  @Test
  fun `only a higher version is newer, and nothing is newer than an unknown own version`() {
    val release = releaseOf(answerOf(tag = "v0.1.4"))!!
    assertTrue(isNewer(release, "0.1.3"))
    assertFalse(isNewer(release, "0.1.4"))
    assertFalse(isNewer(release, "0.1.5"))
    assertFalse(isNewer(release, null))
  }

  @Test
  fun `the file for this computer, and none for an Intel Mac or Linux on ARM`() {
    val release = releaseOf(answerOf())!!
    assertEquals("j3-aarch64.dmg" to "j3-aarch64.dmg.sha256", assetFor(release, Os.MAC, "aarch64")!!.let { it.first.name to it.second.name })
    assertNull(assetFor(release, Os.MAC, "x86_64"))
    assertEquals("j3.exe", assetFor(release, Os.WINDOWS, "amd64")!!.first.name)
    assertEquals("j3.tar.gz", assetFor(release, Os.LINUX, "x86_64")!!.first.name)
    assertNull(assetFor(release, Os.LINUX, "aarch64"))
    assertNull(assetFor(release, Os.OTHER, "amd64"))
  }

  @Test
  fun `a file without its sha256 is not offered, and is told apart from no file`() {
    val assets = """[{"name":"j3-aarch64.dmg","size":1,"browser_download_url":"https://x","digest":"sha256:$HEX"}]"""
    val release = releaseOf(answerOf(assets = assets))!!
    assertNull(assetFor(release, Os.MAC, "aarch64"))
    assertTrue(fileWithoutSum(release, Os.MAC, "aarch64"))
    assertFalse(fileWithoutSum(release, Os.MAC, "x86_64"))
  }

  @Test
  fun `the notes lose HTML, comments, pictures and links that are not https`() {
    assertEquals("x" to false, releaseNotes("<b>x</b>"))
    assertEquals("ab" to false, releaseNotes("a<!-- c -->b"))
    assertEquals("a" to false, releaseNotes("a<!-- never closed"))
    assertEquals("shot" to false, releaseNotes("![shot](https://x/y.png)"))
    assertEquals("a" to false, releaseNotes("[a](http://x)"))
    assertEquals("a" to false, releaseNotes("[a](javascript:alert(1))").let { it.first.substringBefore(")") to it.second })
    assertEquals("[a](https://x)" to false, releaseNotes("[a](https://x)"))
    assertEquals("" to false, releaseNotes("<img src=\"https://x/y.png\">"))
    assertEquals("text" to false, releaseNotes("text\n[r]: http://x"))
  }

  @Test
  fun `notes longer than 20,000 characters are cut at the last line end`() {
    val body = "x".repeat(19_990) + "\n" + "y".repeat(10)
    val (text, cut) = releaseNotes(body)
    assertTrue(cut)
    assertEquals("x".repeat(19_990), text)
    assertFalse(releaseNotes("x".repeat(20_000)).second)
  }

  @Test
  fun `the name in Downloads is made by j3 and never taken twice`() {
    val dmg = Asset("j3-aarch64.dmg", 1, "https://x", HEX)
    assertEquals("j3-0.1.4-aarch64.dmg", downloadName(dmg, "0.1.4") { false })
    assertEquals("j3-0.1.4-aarch64 (2).dmg", downloadName(dmg, "0.1.4") { it == "j3-0.1.4-aarch64.dmg" })
    assertNull(downloadName(dmg, "0.1.4") { true })
    assertEquals("j3-0.1.4.exe", downloadName(dmg.copy(name = "j3.exe"), "0.1.4") { false })
    assertEquals("j3-0.1.4.tar.gz", downloadName(dmg.copy(name = "j3.tar.gz"), "0.1.4") { false })
    assertNull(downloadName(dmg.copy(name = "../x.dmg"), "0.1.4") { false })
    assertNull(downloadName(dmg, "../0.1.4") { false })
  }

  @Test
  fun `Codex on 18d299481683 - no picture of any kind is left in the notes, also one that a removed tag would make`() {
    for (body in listOf("![shot]\n\n[shot]: https://example.invalid/p.png", "![shot][r]\n\n[r]: https://example.invalid/p.png", "!<b></b>[shot](https://example.invalid/p.png)", "<<b>img src=x>")) {
      val text = releaseNotes(body).first
      assertFalse(text.contains("!["), text)
      assertFalse(text.contains("<img", ignoreCase = true), text)
    }
  }

  @Test
  fun `Codex on 18d299481683 - a definition of a link that is not https goes, also in a quote or a list`() {
    for (body in listOf("> [r]: http://example.invalid", "- [r]: http://example.invalid", "  [r]: ftp://example.invalid")) {
      assertFalse(releaseNotes("text\n$body").first.contains("example.invalid"), body)
    }
  }

  @Test
  fun `Codex on 18d299481683 - only an https link of the notes is opened`() {
    assertTrue(notesLinkOpens("https://github.com/d1m1tr1/j3/pull/1"))
    for (url in listOf("http://example.invalid", "file:///etc/passwd", "javascript:x", "j3://thread/1", "HTTPS://x", "https://", "https:// x")) assertFalse(notesLinkOpens(url), url)
  }
}
