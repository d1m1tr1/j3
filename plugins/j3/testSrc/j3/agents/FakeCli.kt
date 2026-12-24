package j3.agents

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

/** [text] as one word of a shell. */
private fun quoted(text: String): String = "'" + text.replace("'", "'\\''") + "'"

/**
 * A fake agent CLI in [dir]: `--version`, `--help` (with `update` when [updatesTo] is set), `update`, `acp`. `update`
 * takes [updateSeconds], ends with [exit], and makes the version [updatesTo] when [exit] is 0. `acp` answers nothing and
 * lives until its input ends. It notes each argv and its CODEX_PATH / CLAUDE_CODE_EXECUTABLE in `<name>.calls`, a line
 * for each call. It is a script, and touches nothing outside [dir].
 */
fun fakeCli(dir: Path, name: String, version: String, updatesTo: String? = null, exit: Int = 0, updateSeconds: Int = 0): Path {
  Files.createDirectories(dir)
  val kept = dir.resolve("$name.version")
  Files.writeString(kept, version)
  val file = dir.resolve(name)
  Files.writeString(file, buildString {
    appendLine("#!/bin/sh")
    appendLine("printf '%s\\n' \"\$* CODEX_PATH=\$CODEX_PATH CLAUDE_CODE_EXECUTABLE=\$CLAUDE_CODE_EXECUTABLE\" >> ${quoted(dir.resolve("$name.calls").toString())}")
    appendLine("case \"\$1\" in")
    appendLine("--version) /bin/cat ${quoted(kept.toString())}; echo ;;")
    appendLine("--help) echo 'Commands:'; echo '  acp     Speaks the agent protocol'${if (updatesTo != null) "; echo '  update  Updates the program'" else ""} ;;")
    if (updatesTo != null) appendLine("update) /bin/sleep $updateSeconds; ${if (exit == 0) "printf '%s' ${quoted(updatesTo)} > ${quoted(kept.toString())}; " else ""}exit $exit ;;")
    appendLine("acp) exec /bin/cat > /dev/null ;;")
    appendLine("*) exit 2 ;;")
    appendLine("esac")
  })
  Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"))
  return file
}

/** What the fake program [name] of [dir] was called with, a line for each call. */
fun fakeCalls(dir: Path, name: String): List<String> = dir.resolve("$name.calls").let { if (Files.exists(it)) Files.readAllLines(it) else emptyList() }

/**
 * A command that runs a script of [dir] and nothing else: after [seconds] it copies the fake program [program] (made by
 * [fakeCli]) into [into], or writes nothing, and ends with [exit]. It notes each run in `installer.calls`.
 */
fun fakeInstaller(dir: Path, program: Path?, into: Path, exit: Int = 0, seconds: Double = 0.0): MakerCommand {
  Files.createDirectories(dir)
  val script = dir.resolve("installer.sh")
  Files.writeString(script, buildString {
    appendLine("echo ran >> ${quoted(dir.resolve("installer.calls").toString())}")
    appendLine("/bin/sleep $seconds")
    if (program != null) appendLine("/bin/mkdir -p ${quoted(into.toString())} && /bin/cp -p ${quoted(program.toString())} ${quoted(into.toString())}/")
    appendLine("exit $exit")
  })
  return MakerCommand(MakerWay.NPM, "/bin/sh ${quoted(script.toString())}", "https://example.invalid/")
}
