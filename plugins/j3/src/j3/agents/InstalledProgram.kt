package j3.agents

import j3.settings.cliName
import j3.settings.programProblem
import j3.settings.withProgram
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/*
 * Which installed program an agent runs (spec 2026-12-23, "Which program runs"): the one that the user located, else
 * the first of its name on the agents' PATH. No path of it goes to the log.
 */

/** The file of a program at one moment. */
data class FileMark(val realPath: String, val size: Long, val modifiedMs: Long)

/**
 * The installed program of the agent [agentId]: [path] as it was found, and [start], what an adapter is given.
 * [script]: the file is no native program of its own, so its version can change without it.
 */
data class InstalledProgram(val agentId: String, val path: String, val start: String, val mark: FileMark, val located: Boolean, val script: Boolean)

/** What a look for the program of an agent gave. */
sealed interface ProgramFound {
  data class There(val program: InstalledProgram) : ProgramFound

  /** None of its name is on the PATH, or the agent has no program that j3 knows. */
  data object Missing : ProgramFound

  /** The program that the user located at [path] is gone, or cannot be started. No other one is taken for it. */
  data class LocatedGone(val path: String) : ProgramFound
}

/** The first bytes of a native program: Mach-O of one processor, Mach-O of more than one, ELF, and `MZ` of Windows. */
private val NATIVE = listOf(byteArrayOf(0xCF.toByte(), 0xFA.toByte(), 0xED.toByte(), 0xFE.toByte()), byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte()), byteArrayOf(0x7F, 0x45, 0x4C, 0x46), byteArrayOf(0x4D, 0x5A))

/** Native programs that start another one, by the name of the link they are called through: called by their own name they are no agent. */
private val BY_LINK_NAME = setOf("mise", "volta-shim")

/**
 * The program of the agent [agentId]: the one that the user [located], and no other when that one is gone; else the
 * first of its name on the PATH of [env]. Reads the disk: not on the UI thread.
 */
fun findProgram(agentId: String, env: Map<String, String>, located: String?): ProgramFound {
  if (located != null) {
    if (programProblem(located) != null) return ProgramFound.LocatedGone(located)
    return programAt(agentId, located, located = true)?.let { ProgramFound.There(it) } ?: ProgramFound.LocatedGone(located)
  }
  val path = cliName(agentId)?.let { resolveCommand(it, pathOf(env) ?: System.getenv("PATH")) } ?: return ProgramFound.Missing
  return programAt(agentId, path, located = false)?.let { ProgramFound.There(it) } ?: ProgramFound.Missing
}

/** The program at [path] as its file is now; null when it went away since it was found. */
private fun programAt(agentId: String, path: String, located: Boolean): InstalledProgram? = try {
  val real = Path.of(path).toRealPath()
  val about = Files.readAttributes(real, BasicFileAttributes::class.java)
  val script = real.fileName?.toString() in BY_LINK_NAME || !isNative(real)
  InstalledProgram(agentId, path, if (script) path else real.toString(), FileMark(real.toString(), about.size(), about.lastModifiedTime().toMillis()), located, script)
}
catch (_: IOException) {
  null
}

/** Whether [file] begins as a native program does. One that cannot be read counts as none: it is then started as it was found. */
private fun isNative(file: Path): Boolean = try {
  val first = Files.newInputStream(file).use { it.readNBytes(4) }
  NATIVE.any { it.size <= first.size && it.contentEquals(first.copyOf(it.size)) }
}
catch (_: IOException) {
  false
}

/** The variable by which the adapter of the agent [agentId] is told the program; null for an agent with no adapter. */
private fun programVariable(agentId: String): String? = when (agentId) {
  "claude" -> "CLAUDE_CODE_EXECUTABLE"
  "codex" -> "CODEX_PATH"
  else -> null
}

/**
 * [env] with the folder of [program] first on PATH ([withProgram]), and for Claude Code and Codex the variable of the
 * adapter, in place of one that the user's shell sets: without it an adapter runs a copy of its own.
 */
fun programEnv(program: InstalledProgram, env: Map<String, String>): Map<String, String> {
  val withFolder = withProgram(env, program.path)
  return programVariable(program.agentId)?.let { withFolder + (it to program.start) } ?: withFolder
}
