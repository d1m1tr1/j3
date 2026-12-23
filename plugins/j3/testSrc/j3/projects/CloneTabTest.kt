package j3.projects

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CloneTabTest {
  @Test
  fun `the newest progress line of git is taken, its phase, percentage and size`() {
    val errors = "Cloning into 'x'...\nremote: Enumerating objects: 50, done.\nremote: Counting objects:  40% (20/50)\rReceiving objects:  10% (5/50)\rReceiving objects:  62% (31/50), 18.00 MiB | 2.10 MiB/s\r"
    assertEquals(CloneProgress("Receiving objects", 62, "18 MB"), cloneProgress(errors))
    assertEquals("Receiving objects · 62% · 18 MB", cloneProgress(errors)!!.text)
    assertEquals(CloneProgress("Counting objects", 40, null), cloneProgress("remote: Counting objects:  40% (20/50)\r"))
    assertEquals(CloneProgress("Receiving objects", 3, "1.5 KB"), cloneProgress("Receiving objects:   3% (1/30), 1.50 KiB | 1 KiB/s\r"))
    assertNull(cloneProgress("Cloning into 'x'...\n"))
    assertNull(cloneProgress(""))
  }

  @Test
  fun `a closed tab takes back its own press in every folder, and no press of another tab`() {
    val tabs = CloneTabs()
    for ((folder, by) in listOf("/p/a" to "t-a", "/p/b" to "t-b", "/p/c" to "t-a")) {
      tabs.begin(folder, "file:///s")
      tabs.setStartAfter(folder, true, by)
    }
    tabs.revokeStarts("t-a")
    assertEquals(listOf(false, true, false), listOf("/p/a", "/p/b", "/p/c").map { tabs.of(it)!!.startAfter })
  }

  @Test
  fun `start after clone is off until pressed, and off again after a failure`() {
    val tabs = CloneTabs()
    tabs.begin("/p/x", "file:///s")
    assertFalse(tabs.of("/p/x")!!.startAfter)
    tabs.setStartAfter("/p/x", true)
    assertTrue(tabs.of("/p/x")!!.startAfter)
    tabs.failed("/p/x", "repository not found")
    assertFalse(tabs.of("/p/x")!!.startAfter)
    assertEquals("repository not found", tabs.of("/p/x")!!.problem)
    // Not pressed again on a failed clone: there is nothing to wait for.
    tabs.setStartAfter("/p/x", true)
    assertFalse(tabs.of("/p/x")!!.startAfter)
    // Try again: a clone of the same folder begins, the toggle off as it was left.
    tabs.begin("/p/x", "file:///s")
    assertEquals(CloneTabState("/p/x", "file:///s"), tabs.of("/p/x"))
  }

  @Test
  fun `news of another folder changes nothing, and progress after the end is dropped`() {
    val tabs = CloneTabs()
    tabs.begin("/p/x", "file:///s")
    tabs.progress("/p/y", CloneProgress("Receiving objects", 5, null))
    assertNull(tabs.of("/p/x")!!.progress)
    tabs.setStartAfter("/p/x", true)
    tabs.done("/p/x")
    tabs.progress("/p/x", CloneProgress("Receiving objects", 99, null))
    assertEquals(CloneTabState("/p/x", "file:///s", startAfter = true, done = true), tabs.of("/p/x"))
    tabs.forget("/p/x")
    assertNull(tabs.of("/p/x"))
  }

  @Test
  fun `a clone that failed keeps its line when another one begins`() {
    val tabs = CloneTabs()
    tabs.begin("/p/a", "file:///a")
    tabs.failed("/p/a", "repository not found")
    tabs.begin("/p/b", "file:///b")
    assertEquals("repository not found", tabs.of("/p/a")!!.problem)
    assertEquals(CloneTabState("/p/b", "file:///b"), tabs.of("/p/b"))
  }

  @Test
  fun `the thread of a finished clone starts once, whatever number of tabs ask`() {
    val tabs = CloneTabs()
    tabs.begin("/p/a", "file:///a")
    tabs.setStartAfter("/p/a", true, by = "t-a")
    assertFalse(tabs.claimStart("/p/a", "t-a"))
    tabs.done("/p/a")
    assertTrue(tabs.claimStart("/p/a", "t-a"))
    assertFalse(tabs.claimStart("/p/a", "t-a"))
  }

  @Test
  fun `a line of git shown to the user has no credentials and no token in it`() {
    assertEquals("unable to access 'https://…@example.com/acme/x.git/': 403", safeLine("unable to access 'https://bob:hunter2@example.com/acme/x.git/': 403"))
    assertEquals("Authentication failed for token …", safeLine("Authentication failed for token ghp_abcdefghijklmnopqrstuvwxyz0123456789AB"))
    assertEquals("repository not found", safeLine("repository not found"))
  }

  @Test
  fun `only the thread whose tab pressed Start after clone starts`() {
    val tabs = CloneTabs()
    tabs.begin("/p/a", "file:///a")
    tabs.setStartAfter("/p/a", true, by = "t-a")
    tabs.done("/p/a")
    assertFalse(tabs.claimStart("/p/a", "t-b"))
    assertTrue(tabs.claimStart("/p/a", "t-a"))
    assertFalse(tabs.claimStart("/p/a", "t-a"))
  }

  @Test
  fun `closing the tab that pressed Start after clone takes the press back`() {
    val tabs = CloneTabs()
    tabs.begin("/p/a", "file:///a")
    tabs.setStartAfter("/p/a", true, by = "t-a")
    tabs.revokeStart("/p/a", "t-a")
    assertEquals(CloneTabState("/p/a", "file:///a"), tabs.of("/p/a"))
    tabs.done("/p/a")
    assertFalse(tabs.claimStart("/p/a", "t-a"))
  }

  @Test
  fun `the press of one tab stays when another tab of the folder closes`() {
    val tabs = CloneTabs()
    tabs.begin("/p/a", "file:///a")
    tabs.setStartAfter("/p/a", true, by = "t-a")
    tabs.revokeStart("/p/a", "t-b")
    tabs.revokeStart("/p/other", "t-a")
    assertTrue(tabs.of("/p/a")!!.startAfter)
    tabs.done("/p/a")
    assertTrue(tabs.claimStart("/p/a", "t-a"))
  }

  @Test
  fun `the toggle is pressed only in the tab that owns it, and a press in another tab moves it there`() {
    val tabs = CloneTabs()
    tabs.begin("/p/a", "file:///a")
    assertFalse(startPressedIn(tabs.of("/p/a")!!, "t-a"))
    tabs.setStartAfter("/p/a", true, by = "t-a")
    assertTrue(startPressedIn(tabs.of("/p/a")!!, "t-a"))
    assertFalse(startPressedIn(tabs.of("/p/a")!!, "t-b"))
    // A release that does not come from the owner releases nothing.
    tabs.setStartAfter("/p/a", false, by = "t-b")
    assertTrue(startPressedIn(tabs.of("/p/a")!!, "t-a"))
    // Pressed in the tab of b: b owns it, and a no longer shows it pressed.
    tabs.setStartAfter("/p/a", true, by = "t-b")
    assertTrue(startPressedIn(tabs.of("/p/a")!!, "t-b"))
    assertFalse(startPressedIn(tabs.of("/p/a")!!, "t-a"))
    tabs.setStartAfter("/p/a", false, by = "t-b")
    assertFalse(tabs.of("/p/a")!!.startAfter)
    assertNull(tabs.of("/p/a")!!.startBy)
  }

  @Test
  fun `a line of git hides a short token, a field that names a credential, and such a value in the query of an address`() {
    assertEquals("Authentication failed for token …", safeLine("Authentication failed for token abcdefghijklmnopqrst"))
    assertEquals("fatal: unable to access 'https://example.com/x.git?access_token=…': 403", safeLine("fatal: unable to access 'https://example.com/x.git?access_token=secret': 403"))
    assertEquals("https://example.com/x?a=1&private_token=…&b=2", safeLine("https://example.com/x?a=1&private_token=abc&b=2"))
    assertEquals("password: …", safeLine("password: hunter2"))
    assertEquals("secret=… and api_key=…", safeLine("secret=abc and api_key=xyz"))
    assertEquals("Authorization: …", safeLine("Authorization: Bearer abc.def"))
    assertEquals("authorization: …", safeLine("authorization: Basic dXNlcjpwYXNz"))
    assertEquals("the token … was refused", safeLine("the token abc123 was refused"))
    assertEquals("https://…@example.com/x.git", safeLine("https://user:pw@example.com/x.git"))
    assertEquals("https://…@example.com/x.git", safeLine("https://ghp123@example.com/x.git"))
  }

  @Test
  fun `the ordinary words of git about keys and passwords stay as they are`() {
    for (line in listOf(
      "Host key verification failed.", "Permission denied (publickey).", "remote: Support for password authentication was removed.",
      "remote: Invalid username or token. Password authentication is not supported for Git operations.", "fatal: could not read Password for the address: terminal prompts disabled",
      "The token has expired.", "repository not found", "error: key does not contain a section",
    )) assertEquals(line, safeLine(line), line)
  }

  @Test
  fun `a line of git hides a credential written as JSON, as a cookie, and in an address with no scheme, and progress hides one too`() {
    assertEquals("""{"token":"…"}""", safeLine("""{"token":"abc"}"""))
    assertEquals("Cookie: …", safeLine("Cookie: session=abc"))
    assertEquals("-c http.extraHeader='Cookie: …'", safeLine("-c http.extraHeader='Cookie: session=abc'"))
    assertEquals("//…@host/repo", safeLine("//u:abc@host/repo"))
    assertEquals("token …", cloneProgress("remote: token abc: 50%\r")!!.phase)
  }

  @Test
  fun `a header that carries a credential loses its whole value, to the end of its line`() {
    assertEquals("Cookie: …", safeLine("Cookie: a=abc; sid=xyz"))
    assertEquals("Set-Cookie: …", safeLine("Set-Cookie: sid=xyz; Path=/; HttpOnly"))
    assertEquals("< set-cookie: …", safeLine("< set-cookie: a=1; b=2"))
    assertEquals("Authorization: …", safeLine("Authorization: Digest username=bob, realm=x y, response=abc"))
    assertEquals("Proxy-Authorization: …", safeLine("Proxy-Authorization: Basic abc def"))
    // Only its own line, and inside quotes only to the closing quote.
    assertEquals("Cookie: …\nfatal: repository not found", safeLine("Cookie: a=abc; sid=xyz\nfatal: repository not found"))
    assertEquals("-c http.extraHeader='Cookie: …' clone", safeLine("-c http.extraHeader='Cookie: a=abc; sid=xyz' clone"))
    assertEquals("-c http.extraHeader=\"Authorization: …\" clone", safeLine("-c http.extraHeader=\"Authorization: Bearer ab cd\" clone"))
  }

  @Test
  fun `a quoted credential is cut to its closing quote, escapes and spaces included`() {
    assertEquals("""{"token":"…"}""", safeLine("""{"token":"ab cd\"ef"}"""))
    assertEquals(""""token":"…"""", safeLine(""""token":"ab cd\"ef""""))
    assertEquals("""{"password": "…", "user": "bob"}""", safeLine("""{"password": "p w\\", "user": "bob"}"""))
    assertEquals("secret='…' was refused", safeLine("secret='it\\'s a b' was refused"))
    // A quote that never closes hides the rest of its line.
    assertEquals("{\"api_key\":\"…\nnext line", safeLine("{\"api_key\":\"ab cd\nnext line"))
  }

  @Test
  fun `each of several headers in quotes loses its own value`() {
    assertEquals("-c http.extraHeader='Cookie: …' -c http.extraHeader='Cookie: …' clone",
                 safeLine("-c http.extraHeader='Cookie: a=abc' -c http.extraHeader='Cookie: b=def; sid=xyz' clone"))
    assertEquals("'Authorization: …' 'Cookie: …'", safeLine("'Authorization: Bearer ab cd' 'Cookie: x=1; y=2'"))
    assertEquals("'Cookie: …' then Cookie: …", safeLine("'Cookie: a=1; b=2' then Cookie: c=3; d=4"))
  }
}
