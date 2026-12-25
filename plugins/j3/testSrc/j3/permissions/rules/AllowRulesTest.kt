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
    // One word says too little of a program with many subcommands: `npm*` lets `npm publish` go.
    assertEquals(RuleVerdict.None, ruleVerdict("execute", "npm test", none, listOf("npm*")))
    assertEquals(RuleVerdict.Allow("npm test*"), ruleVerdict("execute", "npm test", none, listOf("npm test*")))
    assertTrue(noAllowRulePattern("docker exec*"))
    assertTrue(noAllowRulePattern("uv run*"))
    assertFalse(noAllowRulePattern("ls*"))
    assertFalse(noAllowRulePattern("uv pip list*"))
    assertTrue(noAllowRulePattern("uv pip*"), "it lets uv pip uninstall go as well")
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

  private val none = ProjectRules(emptyList(), emptyList(), null)

  @Test
  fun `Codex on the join - of gh only the exact reading command is kept, and it lets nothing else go`() {
    for ((command, rule) in listOf(
      "gh issue list --label bug" to "gh issue list*", "gh issue view 92" to "gh issue view*", "gh pr diff 45" to "gh pr diff*", "gh project item-list 3" to "gh project item-list*",
      "gh run view 7 --log" to "gh run view*", "gh release list" to "gh release list*", "gh label list" to "gh label list*", "glab mr view 4" to "glab mr view*", "aws s3 ls" to "aws s3 ls*",
    )) assertEquals(rule, alwaysRule(command)?.pattern, command)
    val writes = listOf(
      "gh issue close 92", "gh issue comment 92 --body x", "gh issue create", "gh issue edit 92", "gh issue delete 92", "gh project item-edit --id x", "gh project item-add 3", "gh label create bug", "gh label delete bug",
      "gh pr edit 4", "gh pr ready 4", "gh pr merge 4", "gh release create v1", "gh release delete v1", "gh repo delete a/b", "gh repo edit", "gh workflow run x.yml", "gh run rerun 7", "gh run cancel 7", "gh secret set X", "gh variable set X",
      "gh gist create f", "gh auth token", "gh extension exec x", "gh alias set a b", "gh cache delete 1", "gh api user", "gh", "gh issue", "gh co 4", "glab issue close 3", "aws s3 rm x", "aws ec2 terminate-instances", "gcloud compute instances delete x", "az group delete",
      "hub issue create",
    )
    for (command in writes) {
      assertNull(alwaysRule(command), command)
      // Also not by a rule that an earlier j3 kept.
      val words = command.split(' ')
      for (n in 1..minOf(3, words.size)) assertEquals(RuleVerdict.None, ruleVerdict("execute", command, none, listOf(words.take(n).joinToString(" ") + "*")), command)
    }
    // The rule that was too wide does not count for the reading command either: it is asked for once more.
    assertEquals(RuleVerdict.None, ruleVerdict("execute", "gh issue list", none, listOf("gh issue*", "gh*", "gh pr*")))
    assertTrue(noAllowRulePattern("gh issue*") && noAllowRulePattern("gh pr*") && !noAllowRulePattern("gh issue list*"))
    assertEquals(RuleVerdict.Allow("gh issue list*"), ruleVerdict("execute", "gh issue list --state closed", none, listOf("gh issue*", "gh issue list*")))
    assertEquals(listOf("gh issue list*"), allowOf(withAllow(null, "/p", "gh issue list*"), "/p"))
  }

  @Test
  fun `a subcommand that reads does not let its neighbour write`() {
    for ((command, rule) in listOf(
      "git stash list" to "git stash list*", "git worktree list" to "git worktree list*", "git remote show origin" to "git remote show*", "git config get user.name" to "git config get*", "npm config get registry" to "npm config get*",
      "terraform state list" to "terraform state list*", "helm repo list" to "helm repo list*", "brew services list" to "brew services list*",
      // One level, as before.
      "git status" to "git status*", "git diff HEAD" to "git diff*", "npm run build" to "npm run*", "uv pip list" to "uv pip list*", "gradlew test" to "gradlew test*",
    )) assertEquals(rule, alwaysRule(command)?.pattern, command)
    for ((command, rule) in listOf(
      "git stash drop" to "git stash*", "git stash drop" to "git stash list*", "git worktree remove x" to "git worktree*", "git remote set-url origin x" to "git remote*", "git config set core.pager x" to "git config*",
      "git config set core.pager x" to "git config set*", "git branch -D main" to "git branch*", "git tag -d v1" to "git tag*", "git submodule foreach ls" to "git submodule*", "npm config set script-shell x" to "npm config*",
      "npm config set script-shell x" to "npm*", "npm dist-tag add x" to "npm dist-tag*", "terraform state rm x" to "terraform state*", "brew services stop x" to "brew services list*", "npm owner add x" to "npm owner add*",
    )) assertEquals(RuleVerdict.None, ruleVerdict("execute", command, none, listOf(rule)), "$command by $rule")
    for (command in listOf("git branch", "git tag", "git remote -v", "git stash")) assertNull(alwaysRule(command), command)
    assertFalse(isAllowPattern("ls a b*") || isAllowPattern("gh issue list more*"))
  }

  @Test
  fun `Codex on 0a59cd81921a - quotes, options, aliases and an option that runs or writes something get no wide rule`() {
    // The rule is made of the words as the shell hands them on.
    assertEquals("git stash list*", alwaysRule("git 'stash' list")?.pattern)
    assertEquals("gh issue list*", alwaysRule("gh issue 'list'")?.pattern)
    assertEquals("git status*", alwaysRule("git \"status\"")?.pattern)
    assertEquals(RuleVerdict.Allow("git stash list*"), ruleVerdict("execute", "git 'stash' list", none, listOf("git stash list*")))
    for (command in listOf(
      "'git' status", "git", "npm", "npm --version", "npm --prefix p list", "npm --prefix p config set script-shell x", "pnpm -C x add y", "uv --offline pip list",
      "git rebase --exec 'echo x' HEAD~2", "git rebase -ix 'echo x' HEAD~2", "git diff --output=report.txt HEAD", "git log --output report.txt", "git send-email x", "git subtree push x", "git filter-branch x", "git credential fill",
      "npm x -- node --version", "npm create vite", "npm init vite", "npm explore a", "pnpm dlx a", "yarn dlx a", "yarn create a", "uvx a", "bunx a", "pnpx a", "pipx run a", "git rerere clear", "git multi-pack-index write",
    )) assertNull(alwaysRule(command), command)
    for ((command, rule) in listOf(
      "git 'stash' drop" to "git*", "git 'stash' drop" to "git stash*", "npm --prefix p config set a b" to "npm*", "git rebase --exec 'echo x' HEAD~2" to "git rebase*", "git diff --output=report.txt" to "git diff*", "npm x -- node a" to "npm x*",
      "git rerere clear" to "git rerere*", "npm publish" to "npm*",
    )) assertEquals(RuleVerdict.None, ruleVerdict("execute", command, none, listOf(rule)), "$command by $rule")
    assertEquals("git rebase*", alwaysRule("git rebase main")?.pattern)
    assertEquals("git rerere status*", alwaysRule("git rerere status")?.pattern)
    assertEquals("git log*", alwaysRule("git log --oneline")?.pattern)
  }

  @Test
  fun `a word that is an argument of the command is not taken for its subcommand`() {
    for ((command, rule) in listOf(
      "npm test -- -t init" to "npm test*", "npm test create" to "npm test*", "npm run build -- x" to "npm run*", "yarn test exec" to "yarn test*", "bundle install run" to "bundle install*", "bundle show exec" to "bundle show*", "uv sync run" to "uv sync*", "pipx list run" to "pipx list*",
    )) {
      assertEquals(rule, alwaysRule(command)?.pattern, command)
      assertEquals(RuleVerdict.Allow(rule), ruleVerdict("execute", command, none, listOf(rule)), command)
    }
    for (command in listOf("npm init", "npm INIT x", "npm create vite", "npm exec -- x", "bundle exec rake", "bundle --verbose exec rake", "bundle --path a exec rake", "pipx --quiet run x", "npm --prefix x exec y", "npm -- exec y", "bundle -- exec y", "uv run pytest")) assertNull(alwaysRule(command), command)
  }

  @Test
  fun `review findings B1_1 to B1_3 - abbreviated output, -o, and git clean or reset get no rule`() {
    // B1.1: abbreviated --output=
    assertNull(alwaysRule("git diff --out=/tmp/evil"))
    assertNull(alwaysRule("git log --outp=/tmp/evil"))
    assertEquals(RuleVerdict.None, ruleVerdict("execute", "git diff --out=/tmp/evil", none, listOf("git diff*")))
    assertEquals(RuleVerdict.None, ruleVerdict("execute", "git log --outp=/tmp/evil", none, listOf("git log*")))

    // B1.2: -o and --output of git archive / format-patch / etc.
    assertNull(alwaysRule("git archive -o /tmp/out.tar HEAD"))
    assertNull(alwaysRule("git archive -o/tmp/out.tar HEAD"))
    assertNull(alwaysRule("git format-patch -o /tmp/patches HEAD~1"))
    assertEquals(RuleVerdict.None, ruleVerdict("execute", "git archive -o /tmp/out.tar HEAD", none, listOf("git archive*")))
    assertEquals(RuleVerdict.None, ruleVerdict("execute", "git format-patch -o /tmp/patches HEAD~1", none, listOf("git format-patch*")))

    // B1.3: git clean and git reset get no rule and old rules do not count
    assertNull(alwaysRule("git clean -n"))
    assertNull(alwaysRule("git clean -fdx"))
    assertNull(alwaysRule("git reset --soft HEAD~1"))
    assertNull(alwaysRule("git reset --hard"))
    assertTrue(noAllowRulePattern("git clean*"))
    assertTrue(noAllowRulePattern("git reset*"))
    assertEquals(RuleVerdict.None, ruleVerdict("execute", "git clean -fdx", none, listOf("git clean*")))
    assertEquals(RuleVerdict.None, ruleVerdict("execute", "git reset --hard", none, listOf("git reset*")))
  }
}
