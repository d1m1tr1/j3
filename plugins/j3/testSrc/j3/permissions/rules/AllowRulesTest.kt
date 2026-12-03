package j3.permissions.rules

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

class AllowRulesTest {
  @Test
  fun `no rule is offered for a program that runs another`() {
    for (command in listOf(
      "docker exec web ls", "kubectl exec p -- ls", "npx cowsay", "make test", "uv run pytest", "poetry run x", "bundle exec rake", "npm exec x", "pnpm exec x", "yarn exec x",
    )) assertNull(alwaysRule(command), command)
    for (command in listOf("uv --offline run pytest", "npm --prefix x exec y", "yarn --cwd a exec b", "poetry -q run x", "bundle --verbose exec rake")) assertNull(alwaysRule(command), command)
    assertNotNull(alwaysRule("uv pip list"))
    assertNotNull(alwaysRule("npm run build"))
  }

  @Test
  fun `a rule kept for a program that runs another is no longer honoured`() {
    assertEquals(RuleVerdict.None, ruleVerdict("execute", "docker exec web ls", ProjectRules(emptyList(), emptyList(), null), listOf("docker exec*")))
    val none = ProjectRules(emptyList(), emptyList(), null)
    for ((rule, command) in listOf("uv*" to "uv --offline run pytest", "npm*" to "npm --prefix x exec y", "yarn*" to "yarn --cwd a exec b", "poetry*" to "poetry -q run x", "bundle*" to "bundle --verbose exec rake")) {
      assertEquals(RuleVerdict.None, ruleVerdict("execute", command, none, listOf(rule)), command)
    }
    assertEquals(RuleVerdict.Allow("npm*"), ruleVerdict("execute", "npm test", none, listOf("npm*")))
    assertTrue(noAllowRulePattern("docker exec*"))
    assertTrue(noAllowRulePattern("uv run*"))
    assertFalse(noAllowRulePattern("ls*"))
    assertFalse(noAllowRulePattern("uv pip*"))
  }

  @Test
  fun `a rule kept for a program does not cover a file of that name`() {
    assertFalse(allowCovers("ls*", "./ls -la"))
    assertTrue(allowCovers("ls*", "ls -la"))
    assertTrue(allowCovers("./gradlew*", "./gradlew build"))
    assertFalse(allowCovers("./gradlew*", "gradlew build"))
  }

  @Test
  fun `allow file - add twice is one entry, another project's entry is untouched`() {
    val one = withAllow(null, "/p/app", "gradlew test*")
    assertEquals("{\n  \"version\": 1,\n  \"projects\": {\n    \"/p/app\": [\"gradlew test*\"]\n  }\n}\n", one)
    assertEquals(one, withAllow(one, "/p/app", "gradlew test*"))
    val two = withAllow(withAllow(one, "/p/app", "ls*"), "/p/other \"x\"", "git status*")
    assertEquals(listOf("gradlew test*", "ls*"), allowOf(two, "/p/app"))
    assertEquals(listOf("git status*"), allowOf(two, "/p/other \"x\""))
    assertEquals(emptyList<String>(), allowOf(two, "/p/none"))
    val removed = withoutAllow(two, "/p/app", "gradlew test*")
    assertEquals(listOf("ls*"), allowOf(removed, "/p/app"))
    assertEquals(listOf("git status*"), allowOf(removed, "/p/other \"x\""))
    val gone = withoutAllow(removed, "/p/app", "ls*")
    assertFalse(gone.contains("/p/app"), "a project left with no rule is dropped")
    assertEquals(gone, withoutAllow(gone, "/p/app", "ls*"))
    assertEquals(two, withoutAllow(two, "/p/app", "nope*"))
    assertNull(allowProblem(two))
    assertNull(allowProblem(null))
    assertNull(allowProblem(""))
  }

  @Test
  fun `allow file - only rules of the shape j3 writes are kept or given`() {
    for (bad in listOf("", "*", "ls", "l*s*", "rm -rf /*", "a b c*", "ls;rm*", "ls\n*", "\$x*", "././x*", "/bin/ls*", "x".repeat(200) + "*")) {
      assertEquals("", withAllow(null, "/p", bad).let { if (allowOf(it, "/p").isEmpty()) "" else it }, bad.take(20))
      assertFalse(isAllowPattern(bad), bad.take(20))
    }
    val edited = "{\"version\": 1, \"projects\": {\"/p\": [\"ls*\", \"*\", \"rm -rf /*\", \"ls*\", \"go test*\"]}}"
    assertEquals(listOf("ls*", "go test*"), allowOf(edited, "/p"), "what a hand put there in another shape is not honoured")
    assertEquals(withAllow(null, "/p", "ls*"), withAllow(withAllow(null, "", "ls*"), "/p", "ls*"), "no project, no rule")
    var full: String? = null
    for (i in 1..501) full = withAllow(full, "/p", "tool$i*")
    assertEquals(500, allowOf(full, "/p").size)
  }

  @Test
  fun `allow file - a broken text is read as empty and given back as it is`() {
    for (broken in listOf("{", "[]", "{\"projects\": []}", "{\"projects\": {\"/p\": \"ls*\"}}", "{\"projects\": {\"/p\": [1]}}", "{\"other\": 1}", "x".repeat(1_000_001))) {
      assertEquals(emptyList<String>(), allowOf(broken, "/p"), broken.take(30))
      assertEquals(ALLOW_FILE_BROKEN, allowProblem(broken), broken.take(30))
      assertTrue(broken === withAllow(broken, "/p", "ls*") || broken == withAllow(broken, "/p", "ls*"), broken.take(30))
      assertEquals(broken, withoutAllow(broken, "/p", "ls*"))
    }
  }

  @Test
  fun counters() {
    assertEquals(mapOf("git stash*" to 1), counted(emptyMap(), "git stash*"))
    assertEquals(mapOf("git stash*" to 3, "a*" to 1), counted(mapOf("git stash*" to 2, "a*" to 1), "git stash*"))
    assertEquals(emptyMap<String, Int>(), counted(emptyMap(), ""), "asked for no single rule: nothing to count")
    val counters = RuleCounters()
    assertEquals(emptyMap<String, Int>(), counters.counts("/p"))
    counters.fired("/p", "git stash*")
    counters.fired("/p", "git stash*")
    counters.fired("/p", "git push*")
    counters.fired("/q", "git stash*")
    counters.fired("/q", "")
    assertEquals(mapOf("git stash*" to 2, "git push*" to 1), counters.counts("/p"))
    assertEquals(mapOf("git stash*" to 1), counters.counts("/q"))
    counters.clear("/p")
    assertEquals(emptyMap<String, Int>(), counters.counts("/p"))
    val threads = (1..8).map { Thread { repeat(1_000) { counters.fired("/r", "x*") } } }
    threads.forEach { it.start() }
    threads.forEach { it.join() }
    assertEquals(8_000, counters.counts("/r")["x*"])
  }

  @Test
  fun `the store keeps one file with mode 0600 and replaces it whole`(@TempDir dir: Path) {
    val file = dir.resolve("home/allow-rules.json")
    val store = AllowRulesStore(file)
    assertEquals(AllowRead(emptyList(), null), store.read("/p/app"))
    assertFalse(Files.exists(file), "reading makes no file")
    assertNull(store.add("/p/app", "gradlew test*"))
    assertNull(store.add("/p/app", "gradlew test*"))
    assertNull(store.add("/p/other", "ls*"))
    assertEquals(AllowRead(listOf("gradlew test*"), null), store.read("/p/app"))
    assertEquals(AllowRead(listOf("ls*"), null), AllowRulesStore(file).read("/p/other"), "another store of the same file reads what was written")
    assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
    assertEquals(listOf("allow-rules.json"), Files.list(file.parent).use { all -> all.map { it.fileName.toString() }.toList() }, "no temporary file is left")
    assertEquals("{\n  \"version\": 1,\n  \"projects\": {\n    \"/p/app\": [\"gradlew test*\"],\n    \"/p/other\": [\"ls*\"]\n  }\n}\n", Files.readString(file))
    // A file with wider rights is narrowed by the next write.
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"))
    assertNull(store.remove("/p/other", "ls*"))
    assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
    assertEquals(AllowRead(emptyList(), null), store.read("/p/other"))
    assertNull(store.remove("/p/other", "ls*"), "what is not there is gone")
    assertNull(store.add("/p/app", "not a rule"), "a pattern of another shape changes nothing")
    assertEquals(AllowRead(listOf("gradlew test*"), null), store.read("/p/app"))
  }

  @Test
  fun `a broken file is read as empty, said, and not overwritten`(@TempDir dir: Path) {
    val file = dir.resolve("allow-rules.json")
    Files.writeString(file, "{ this is not json")
    val store = AllowRulesStore(file)
    assertEquals(AllowRead(emptyList(), ALLOW_FILE_BROKEN), store.read("/p"))
    assertEquals(ALLOW_FILE_BROKEN, store.add("/p", "ls*"))
    assertEquals(ALLOW_FILE_BROKEN, store.remove("/p", "ls*"))
    assertEquals("{ this is not json", Files.readString(file))
    // A folder in the file's place, and a file that cannot be made.
    val folder = Files.createDirectory(dir.resolve("folder.json"))
    assertNotNull(AllowRulesStore(folder).read("/p").problem)
    assertEquals(ALLOW_FILE_BROKEN, AllowRulesStore(folder).add("/p", "ls*"))
    val under = dir.resolve("allow-rules.json/x.json")
    assertEquals(ALLOW_FILE_NOT_WRITTEN, AllowRulesStore(under).add("/p", "ls*"))
  }

  @Test
  fun `a link in the file's place is not read and not followed`(@TempDir dir: Path) {
    val secret = dir.resolve("elsewhere.json")
    Files.writeString(secret, "{\"version\": 1, \"projects\": {\"/p\": [\"ls*\"]}}")
    val file = dir.resolve("allow-rules.json")
    val linked = try {
      Files.createSymbolicLink(file, secret)
      true
    }
    catch (_: Exception) {
      false
    }
    assumeTrue(linked)
    val store = AllowRulesStore(file)
    assertEquals(AllowRead(emptyList(), ALLOW_FILE_BROKEN), store.read("/p"))
    assertEquals(ALLOW_FILE_BROKEN, store.add("/p", "cat*"))
    assertEquals("{\"version\": 1, \"projects\": {\"/p\": [\"ls*\"]}}", Files.readString(secret), "what the link points to is as it was")
  }

  @Test
  fun `Codex on the rules - two stores of one file lose no change, and a key written twice is a broken file`(@TempDir dir: Path) {
    val file = dir.resolve("allow-rules.json")
    val threads = (1..8).map { t -> Thread { repeat(40) { i -> AllowRulesStore(file).add("/p$t", "tool$i*") } } }
    threads.forEach { it.start() }
    threads.forEach { it.join() }
    for (t in 1..8) assertEquals(40, AllowRulesStore(file).read("/p$t").patterns.size, "/p$t")
    val twice = "{\"version\": 1, \"projects\": {\"/p\": [\"ls*\"], \"/p\": []}}"
    assertEquals(ALLOW_FILE_BROKEN, allowProblem(twice))
    assertEquals(twice, withAllow(twice, "/q", "ls*"))
  }
}
