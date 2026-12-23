package j3.agents

import java.nio.file.Files
import java.nio.file.Path

/*
 * The ACP adapter for Claude Code (entry `claude-acp` of the ACP registry), for each system and processor that its
 * makers build it for. The adapter's licence is proprietary: j3 downloads it to the user's machine and never
 * redistributes it.
 */

/** The release that j3 pins, of 2026-12-22. */
const val CLAUDE_ADAPTER_VERSION: String = "0.119.2"

/** One archive of the release: its [name], the sum that the release gives for it, and its size in millions of bytes. */
private class ClaudeBuild(val name: String, val sha256: String, val megabytes: Int)

/** By system and processor, as the archives are named. Each sum was read from the release and compared with a download on 2026-12-23. */
private val CLAUDE_BUILDS: Map<String, ClaudeBuild> = listOf(
  ClaudeBuild("darwin-arm64.zip", "0a17566de066e66845f328516ac9aa0bb9831c9abc3232efdf8762359d4ef294", 226),
  ClaudeBuild("darwin-x64.zip", "f6fe77f61ccb7c2e723fcd554c1c244cdce3332d2817c32ccbc7a6eb61d52021", 231),
  ClaudeBuild("linux-arm64.tar.gz", "aabd21e155e23adcc9ee79eb832ea5da3f7a5abf163638472b762c7c2a47cf64", 243),
  ClaudeBuild("linux-arm64-musl.tar.gz", "f608095ad8607143fdddb5b4ddb9153c0bebe5f8a3fa1f46e50aa973fe7000bf", 231),
  ClaudeBuild("linux-x64.tar.gz", "ab2a823c1f5d6c724b2fdea075ee8c7998f4a0507357d574c94f01cd71d36979", 244),
  ClaudeBuild("linux-x64-musl.tar.gz", "1dcbdc0f06caa7123a9ce8fc17dbed25965ce3e2b8ca01cc40af0ded644d0fd8", 232),
  ClaudeBuild("windows-arm64.zip", "b74218b2e38484a026759e90464b0dbea2b882cc331461e4b9a494006cea40eb", 252),
  ClaudeBuild("windows-x64.zip", "527cb9598971dd7121bb8dd374cde7ef70e192356e8454d59f73b2ddae9fff31", 254),
).associateBy { it.name.substringBefore('.') }

/**
 * The adapter for the system [os] and the processor [arch], as the runtime names them; null when none is made for it.
 * [musl]: a Linux with musl in the place of glibc. The archive also holds a Claude Code of its own, which stays packed:
 * j3 runs the installed one.
 */
internal fun claudePackageFor(os: String, arch: String, musl: Boolean = false): AgentPackage? {
  val system = when {
    os.startsWith("Mac", ignoreCase = true) -> "darwin"
    os.startsWith("Windows", ignoreCase = true) -> "windows"
    os.startsWith("Linux", ignoreCase = true) -> "linux"
    else -> return null
  }
  val processor = when (arch.lowercase()) {
    "aarch64", "arm64" -> "arm64"
    "amd64", "x86_64", "x64" -> "x64"
    else -> return null
  }
  val build = CLAUDE_BUILDS["$system-$processor" + if (musl && system == "linux") "-musl" else ""] ?: return null
  val end = if (system == "windows") ".exe" else ""
  return AgentPackage(
    id = "claude-acp",
    name = "Claude Code adapter",
    version = CLAUDE_ADAPTER_VERSION,
    archiveUrl = "https://github.com/agentclientprotocol/claude-agent-acp/releases/download/v$CLAUDE_ADAPTER_VERSION/claude-agent-acp-${build.name}",
    sha256 = build.sha256,
    command = "./claude-agent-acp$end",
    megabytes = build.megabytes,
    leftOut = setOf("claude$end"),
  )
}

/** The adapter for the system and the processor that this j3 runs on; null when none is made for it. */
internal fun claudePackageHere(): AgentPackage? {
  val os = System.getProperty("os.name").orEmpty()
  return claudePackageFor(os, System.getProperty("os.arch").orEmpty(), musl = os.startsWith("Linux", ignoreCase = true) && isMusl())
}

/** Whether the programs of this Linux are made for musl: its loader is there, and that of glibc is not. */
internal fun isMusl(root: Path = Path.of("/")): Boolean {
  fun has(folder: String, name: String) = try {
    Files.newDirectoryStream(root.resolve(folder), name).use { it.iterator().hasNext() }
  }
  catch (_: java.io.IOException) {
    false
  }
  return has("lib", "ld-musl-*") && !has("lib", "ld-linux-*") && !has("lib64", "ld-linux-*")
}

/** Why no thread of Claude Code can start on this computer: its adapter is not made for it. */
internal fun noClaudeAdapter(os: String = System.getProperty("os.name").orEmpty(), arch: String = System.getProperty("os.arch").orEmpty()): AgentStartProblem =
  AgentStartProblem(versionWord("adapter.none", "Claude Code", "$os, $arch"))
