package j3.pulls

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GhTest {
  private val fields = "number,title,state,isDraft,headRefName,baseRefName,url,updatedAt"

  @Test
  fun `the repository of an origin address, github com only`() {
    assertEquals("o/n", repoSlug("git@github.com:o/n.git"))
    assertEquals("o/n", repoSlug("https://x@github.com/o/n"))
    assertEquals("o/n", repoSlug("https://github.com/o/n.git"))
    assertEquals("o/n", repoSlug(" https://github.com/o/n/ \n"))
    assertEquals("o/n", repoSlug("ssh://git@github.com/o/n.git"))
    assertEquals("o/n", repoSlug("ssh://git@github.com:22/o/n"))
    assertEquals("Own-er/re.po_1", repoSlug("https://GitHub.com/Own-er/re.po_1.git"))
    for (other in listOf(
      "https://gitlab.com/o/n", "https://github.com/o", "https://github.com/o/n/x", "https://github.com.evil.example/o/n", "https://evil.example/github.com/o/n", "git@github.com.evil.example:o/n.git",
      "https://github.com@evil.example/o/n", "https://github.com/o/n?x=1", "https://github.com/o/n#x", "https://github.com/../n", "https://github.com/o/..", "https://github.com/o/.git", "https://github.com//n",
      "https://github.com/o/n n", "https://github.com/-o/n", "https://github.com/o/-n", "file:///github.com/o/n", "github.com/o/n", "", "o/n", "git@github.com:/o/n", "https://user:pass@github.com/o/n",
      "https://github.enterprise.example/o/n", "git@gist.github.com:o/n.git", "https://github.com/o/n\nhttps://github.com/a/b",
    )) assertNull(repoSlug(other), other)
  }

  @Test
  fun `the argv of each call names the repository and is never a shell string`() {
    assertEquals(listOf("gh", "pr", "list", "--repo", "o/n", "--state", "open", "--limit", "50", "--json", fields), listArgs("o/n", mine = false))
    assertEquals(listOf("gh", "pr", "list", "--repo", "o/n", "--state", "open", "--limit", "50", "--json", fields, "--author", "@me"), listArgs("o/n", mine = true))
    assertEquals(listOf("gh", "pr", "list", "--repo", "o/n", "--head", "j3/paste-fix", "--state", "all", "--limit", "5", "--json", fields), branchArgs("o/n", "j3/paste-fix"))
    assertEquals(listOf("gh", "pr", "create", "--repo", "o/n", "--head", "j3/paste-fix", "--base", "main", "--title", "fix: x", "--body-file", "-", "--draft"), createArgs("o/n", "j3/paste-fix", "main", "fix: x", true))
    assertEquals(listOf("gh", "pr", "create", "--repo", "o/n", "--head", "b", "--base", "main", "--title", "a; rm -rf / \$(x) `y`", "--body-file", "-"), createArgs("o/n", "b", "main", "a; rm -rf / \$(x) `y`", false), "a title is one element, whatever it holds")
    assertEquals(listOf("gh", "pr", "view", "45", "--repo", "o/n", "--json", "number,title,body,state,isDraft,headRefName,headRefOid,baseRefName,url"), viewArgs("o/n", 45))
    assertEquals(listOf("gh", "pr", "diff", "45", "--repo", "o/n"), diffArgs("o/n", 45))
    assertEquals(listOf("gh", "pr", "comment", "45", "--repo", "o/n", "--body-file", "-"), commentArgs("o/n", 45))
    for (args in listOf(listArgs("o/n", true), branchArgs("o/n", "b"), createArgs("o/n", "b", "main", "t", false), viewArgs("o/n", 1), diffArgs("o/n", 1), commentArgs("o/n", 1))) {
      assertEquals("o/n", args[args.indexOf("--repo") + 1])
      assertFalse(args.any { it == "author" || it.contains("assignees") || it.contains("reviewRequests") || it.contains("reviews") || it.contains("author,") || it.endsWith(",author") }, "no field that holds an account's name")
    }
    // What is not a repository, a branch or a number is not put into a command.
    for (bad in listOf("o", "o/n/x", "-o/n", "o/n --web", "", "o/..", "../n")) assertThrows(IllegalArgumentException::class.java) { listArgs(bad, false) }
    for (bad in listOf("", "-x", "--web", "a b", "a\nb", "a..b", "a\u0000b")) {
      assertThrows(IllegalArgumentException::class.java) { branchArgs("o/n", bad) }
      assertThrows(IllegalArgumentException::class.java) { createArgs("o/n", bad, "main", "t", false) }
      assertThrows(IllegalArgumentException::class.java) { createArgs("o/n", "b", bad, "t", false) }
    }
    for (bad in listOf("", " ", "a\nb", "a\u0000b", "x".repeat(1_001))) assertThrows(IllegalArgumentException::class.java) { createArgs("o/n", "b", "main", bad, false) }
    assertThrows(IllegalArgumentException::class.java) { viewArgs("o/n", 0) }
    assertThrows(IllegalArgumentException::class.java) { commentArgs("o/n", -1) }
    assertEquals(mapOf("GH_PROMPT_DISABLED" to "1", "GH_NO_UPDATE_NOTIFIER" to "1", "NO_COLOR" to "1", "CLICOLOR" to "0", "GH_PAGER" to "cat"), ghEnvironment())
  }

  @Test
  fun `a pull request's address is exactly the repository's`() {
    assertTrue(pullUrlOk("https://github.com/o/n/pull/45", "o/n", 45))
    for (bad in listOf("https://github.com/o/n/pull/46", "https://github.com.evil.example/o/n/pull/45", "http://github.com/o/n/pull/45", "https://github.com/o/n/pull/45/files", "https://github.com/o/n/pull/45?x",
                       "https://github.com/o/x/pull/45", " https://github.com/o/n/pull/45", "https://github.com/O/n/pull/45")) assertFalse(pullUrlOk(bad, "o/n", 45), bad)
    assertFalse(pullUrlOk("https://github.com/o/n/pull/0", "o/n", 0))
  }

  @Test
  fun `the list gh prints`() {
    val json = """
      [
        {"number": 45, "title": "Fix paste", "state": "OPEN", "isDraft": true, "headRefName": "j3/paste-fix", "baseRefName": "main", "url": "https://github.com/o/n/pull/45", "updatedAt": "2026-11-30T10:00:00Z"},
        {"number": 1, "title": "Evil", "state": "OPEN", "isDraft": false, "headRefName": "x", "baseRefName": "main", "url": "https://github.com.evil.example/o/n/pull/1", "updatedAt": "2026-11-30T10:00:00Z"},
        {"number": 41, "title": "Old\u0007 one\nsecond line", "state": "MERGED", "isDraft": false, "headRefName": "a", "baseRefName": "main", "url": "https://github.com/o/n/pull/41", "updatedAt": "not a date", "author": {"login": "MARKER"}},
        {"number": 12, "title": "Shut", "state": "CLOSED", "headRefName": "b", "baseRefName": "dev", "url": "https://github.com/o/n/pull/12"},
        {"number": 13, "title": "Odd state", "state": "WEIRD", "isDraft": false, "headRefName": "b", "baseRefName": "dev", "url": "https://github.com/o/n/pull/13"},
        {"number": 14.5, "title": "Half", "state": "OPEN", "headRefName": "b", "baseRefName": "dev", "url": "https://github.com/o/n/pull/14"},
        {"number": "15", "title": "Text", "state": "OPEN", "headRefName": "b", "baseRefName": "dev", "url": "https://github.com/o/n/pull/15"},
        "text", 7, null
      ]
    """.trimIndent()
    val pulls = parsePulls(json, "o/n")!!
    assertEquals(
      listOf(
        Pull(45, "Fix paste", PullState.OPEN, true, "j3/paste-fix", "main", "https://github.com/o/n/pull/45", 1_796_032_800_000L),
        Pull(41, "Old one second line", PullState.MERGED, false, "a", "main", "https://github.com/o/n/pull/41", null),
        Pull(12, "Shut", PullState.CLOSED, false, "b", "dev", "https://github.com/o/n/pull/12", null),
      ),
      pulls,
    )
    assertFalse(pulls.toString().contains("MARKER"), "nothing of an account is kept")
    assertEquals(emptyList<Pull>(), parsePulls("[]", "o/n"))
    assertEquals(emptyList<Pull>(), parsePulls(" [ ] \n", "o/n"))
    for (bad in listOf("{}", "", "null", "[", "[{]", "{\"number\": 1}", "error: x", "[] trailing", "[], \"x\": [1]")) assertNull(parsePulls(bad, "o/n"), bad)
    assertEquals(200, parsePulls((1..300).joinToString(",", "[", "]") { "{\"number\": $it, \"title\": \"t\", \"state\": \"OPEN\", \"headRefName\": \"b\", \"baseRefName\": \"m\", \"url\": \"https://github.com/o/n/pull/$it\"}" }, "o/n")!!.size)
    assertEquals(300, parsePulls("[{\"number\": 1, \"title\": \"${"t".repeat(5_000)}\", \"state\": \"OPEN\", \"headRefName\": \"b\", \"baseRefName\": \"m\", \"url\": \"https://github.com/o/n/pull/1\"}]", "o/n")!![0].title.length)
  }

  @Test
  fun `what went wrong with gh`() {
    assertEquals(GhProblem.TimedOut, ghProblem(null, "", true))
    assertEquals(GhProblem.TimedOut, ghProblem(1, "gh auth login", true))
    assertEquals(GhProblem.NotSignedIn, ghProblem(4, "To get started with GitHub CLI, please run:  gh auth login", false))
    assertEquals(GhProblem.NotSignedIn, ghProblem(1, "HTTP 401: Bad credentials (https://api.github.com/graphql)", false))
    assertEquals(GhProblem.NotThisRepository, ghProblem(1, "none of the git remotes configured for this repository point to a known GitHub host", false))
    assertEquals(GhProblem.NotThisRepository, ghProblem(1, "GraphQL: Could not resolve to a Repository with the name 'o/n'. (repository)", false))
    assertEquals(GhProblem.Network, ghProblem(1, "dial tcp: lookup api.github.com: no such host", false))
    assertEquals(GhProblem.Network, ghProblem(1, "Post \"https://api.github.com/graphql\": dial tcp 140.82.112.6:443: connect: connection refused", false))
    assertEquals(GhProblem.NotInstalled, ghProblem(null, "", false))
    assertEquals(GhProblem.NotInstalled, ghProblem(127, "gh: command not found", false))
    assertNull(ghProblem(0, "", false))
    assertNull(ghProblem(0, "warning: something on stderr", false))
    val other = ghProblem(1, "first line\ntoken=abc123 bad\n\n", false) as GhProblem.Other
    assertEquals("gh failed with exit code 1. Run it in a terminal to see why.", other.line, "nothing gh printed is kept")
    for (errors in listOf("Logged in to github.com account MARKER (keyring)\nfailed for @MARKER as MARKER2: user MARKER3 lacks rights", "Permission denied to MARKER.", "user 'MARKER' lacks permission", "error: token: ghp_MARKER" + "A".repeat(30))) {
      assertFalse((ghProblem(1, errors, false) as GhProblem.Other).line.contains("MARKER"), errors)
    }
    assertEquals(GhProblem.Other("gh failed with exit code 3. Run it in a terminal to see why."), ghProblem(3, " \n ", false))
    assertEquals(GhProblem.Network, ghProblem(1, "dial tcp: lookup api.github.com: no such host\nTry gh auth login", false), "advice to sign in after a failure of the network")
    assertTrue(ghProblem(127, "error: configured editor exited with status 127", false) is GhProblem.Other)
    assertEquals(GhProblem.NotInstalled, ghProblem(127, "", false))
  }

  @Test
  fun `Codex on the gh parts - a time out of range, output that was cut, a port that is none`() {
    val far = "[{\"number\":1,\"title\":\"t\",\"state\":\"OPEN\",\"isDraft\":false,\"headRefName\":\"b\",\"baseRefName\":\"main\",\"url\":\"https://github.com/o/n/pull/1\",\"updatedAt\":\"+1000000000-12-31T23:59:59Z\"}]"
    assertNull(parsePulls(far, "o/n")!!.single().updatedAt)
    assertNull(createdNumber("x".repeat(99_970) + "\nhttps://github.com/o/n/pull/123", "o/n"))
    assertEquals(123, createdNumber("x".repeat(9_000) + "\nhttps://github.com/o/n/pull/123", "o/n"))
    assertNull(repoSlug("https://github.com:99999/o/n.git"))
    assertNull(repoSlug("https://github.com:0/o/n.git"))
    assertEquals("o/n", repoSlug("ssh://git@github.com:65535/o/n.git"))
  }

  @Test
  fun `the sentence of each problem`() {
    assertEquals("gh is not installed. Pull requests open on the compare page instead.", ghSentence(GhProblem.NotInstalled))
    assertEquals("gh is not signed in.", ghSentence(GhProblem.NotSignedIn))
    assertEquals("gh does not know this repository on github.com.", ghSentence(GhProblem.NotThisRepository))
    assertEquals("GitHub could not be reached.", ghSentence(GhProblem.Network))
    assertEquals("gh did not answer in 30 s.", ghSentence(GhProblem.TimedOut))
    assertEquals("the line", ghSentence(GhProblem.Other("the line")))
  }

  @Test
  fun `the number of a pull request that was made, and its chip`() {
    assertEquals(46, createdNumber("Creating pull request for j3/x into main in o/n\n\nhttps://github.com/o/n/pull/46\n", "o/n"))
    assertEquals(47, createdNumber("https://github.com/o/n/pull/46\n https://github.com/o/n/pull/47 \n\n", "o/n"))
    assertNull(createdNumber("https://github.com/o/other/pull/46\n", "o/n"))
    assertNull(createdNumber("https://github.com.evil.example/o/n/pull/46", "o/n"))
    assertNull(createdNumber("see https://github.com/o/n/pull/46 now", "o/n"))
    assertNull(createdNumber("https://github.com/o/n/pull/99999999999999999999", "o/n"))
    assertNull(createdNumber("", "o/n"))
    assertEquals("#41 merged", pullChip(PullRef(41, PullState.MERGED, false, "https://github.com/o/n/pull/41", 0), true, "b"))
    assertEquals("#44 open", pullChip(PullRef(44, PullState.OPEN, false, "u", 0), false, null))
    assertEquals("#45 draft", pullChip(PullRef(45, PullState.OPEN, true, "u", 0), true, "b"))
    assertEquals("#12 closed", pullChip(PullRef(12, PullState.CLOSED, true, "u", 0), true, "b"))
    assertEquals("no PR", pullChip(null, true, "b"))
    assertNull(pullChip(null, false, "b"))
    assertNull(pullChip(null, true, null))
  }
}
