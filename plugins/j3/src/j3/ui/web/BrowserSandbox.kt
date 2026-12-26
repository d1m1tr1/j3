package j3.ui.web

import com.intellij.openapi.util.SystemInfoRt
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/*
 * j3 opens a page only in Chromium's sandbox, and does not take a setting for it: it asks the system. On Linux it asks
 * before Chromium starts too, because Chromium ends the whole program when it finds no sandbox there.
 */

/** Whether this Linux lets Chromium make its sandbox. */
enum class LinuxSandbox {
  WORKS,
  /** Ubuntu gives it only to programs that a profile of AppArmor names. An administrator can add one for j3. */
  NEEDS_PROFILE,
  /** The system allows it to nobody. */
  OFF,
}

/** [LinuxSandbox] of this system, from what [read] gives of its files; null for one that is not there. */
internal fun linuxSandbox(read: (String) -> String? = ::systemFile): LinuxSandbox {
  if (read("/proc/sys/kernel/unprivileged_userns_clone")?.trim() == "0" || read("/proc/sys/user/max_user_namespaces")?.trim() == "0") return LinuxSandbox.OFF
  if (read("/proc/sys/kernel/apparmor_restrict_unprivileged_userns")?.trim() != "1") return LinuxSandbox.WORKS
  // A program that no profile names is "unconfined"; one that a profile only names is "<name> (unconfined)".
  return if (read("/proc/self/attr/current")?.trim()?.endsWith(" (unconfined)") == true) LinuxSandbox.WORKS else LinuxSandbox.NEEDS_PROFILE
}

private fun systemFile(name: String): String? = try {
  Files.readString(Path.of(name))
}
catch (_: IOException) {
  null
}

/** [LinuxSandbox] of this run of j3: a profile counts from the next start on. */
internal val sandboxHere: LinuxSandbox by lazy { if (SystemInfoRt.isLinux) linuxSandbox() else LinuxSandbox.WORKS }

/** Whether Chromium may be started here. */
fun sandboxCanWork(): Boolean = sandboxHere == LinuxSandbox.WORKS

/** A process of Chromium: its words, and whether the system says it is shut in; null when the system did not say. */
internal data class BrowserProcess(val args: List<String>, val closed: Boolean?)

private val FORBIDDEN = listOf("--no-sandbox", "--remote-debugging-", "--disable-gpu-sandbox", "--disable-setuid-sandbox", "--disable-namespace-sandbox", "--disable-seccomp-filter-sandbox")

/** Whether a page runs, each of them is shut in, and no process was started with a word that opens Chromium. */
internal fun pagesAreSafe(processes: List<BrowserProcess>): Boolean {
  if (processes.any { process -> process.args.any { word -> FORBIDDEN.any(word::startsWith) } }) return false
  val pages = processes.filter { "--type=renderer" in it.args }
  return pages.isNotEmpty() && pages.all { it.closed == true }
}

/** [pagesAreSafe] of the Chromium that this j3 runs. Not for the UI thread. */
fun browserPagesAreSafe(): Boolean = ProcessHandle.current().descendants().use { children ->
  val seen = ArrayList<BrowserProcess>()
  for (process in children) {
    val command = process.info().command().orElse("")
    if (SystemInfoRt.isWindows) {
      // The processes of pages are j3.exe itself, started once more.
      if (command.equals(ProcessHandle.current().info().command().orElse(null), ignoreCase = true)) seen += windowsProcess(process.pid()) ?: return@use false
    }
    else if (command.contains(if (SystemInfoRt.isMac) "jcef Helper" else "jcef_helper")) {
      // On a Mac the settings and the words of the process say it, as before.
      seen += if (SystemInfoRt.isMac) BrowserProcess(process.info().arguments().orElse(null)?.toList() ?: return@use false, true)
      else BrowserProcess(linuxWords(systemFile("/proc/${process.pid()}/cmdline") ?: return@use false), seccompOn(systemFile("/proc/${process.pid()}/status").orEmpty()))
    }
  }
  pagesAreSafe(seen)
}

/**
 * The words of the `cmdline` file of a process of Chromium. There it writes its words anew as one text with spaces, which Java
 * does not part. A path with a space in it comes in pieces: no piece of it is looked for.
 */
internal fun linuxWords(cmdline: String): List<String> = cmdline.split('\u0000', ' ').filter(String::isNotEmpty)

/** Whether the process whose `status` file is [status] has a filter on what it may ask of Linux; null when it does not say. */
internal fun seccompOn(status: String): Boolean? =
  status.lineSequence().firstOrNull { it.startsWith("Seccomp:") }?.substringAfter(':')?.trim()?.let { it == "2" }

/** The words of a Windows command [line], as each program parts it. */
internal fun windowsWords(line: String): List<String> {
  val words = ArrayList<String>()
  var word: StringBuilder? = null
  var quoted = false
  var at = 0
  while (at < line.length) {
    val c = line[at]
    if (c == '\\') {
      var end = at
      while (end < line.length && line[end] == '\\') end++
      val count = end - at
      val into = word ?: StringBuilder().also { word = it }
      if (end < line.length && line[end] == '"') {
        repeat(count / 2) { into.append('\\') }
        if (count % 2 == 1) { into.append('"'); end++ }
      }
      else repeat(count) { into.append('\\') }
      at = end
      continue
    }
    if (c == '"') { quoted = !quoted; if (word == null) word = StringBuilder() }
    else if (!quoted && (c == ' ' || c == '\t')) { word?.let { words += it.toString() }; word = null }
    else (word ?: StringBuilder().also { word = it }).append(c)
    at++
  }
  word?.let { words += it.toString() }
  return words
}

@Suppress("FunctionName")
private interface ProcessApi : StdCallLibrary {
  fun OpenProcess(access: Int, inherit: Int, pid: Int): Pointer?
  fun CloseHandle(handle: Pointer): Int
}

@Suppress("FunctionName")
private interface TokenApi : StdCallLibrary {
  fun OpenProcessToken(process: Pointer, access: Int, token: com.sun.jna.ptr.PointerByReference): Int
  fun GetTokenInformation(token: Pointer, kind: Int, info: Pointer?, size: Int, needed: IntByReference): Int
  fun GetSidSubAuthorityCount(sid: Pointer): Pointer
  fun GetSidSubAuthority(sid: Pointer, index: Int): Pointer
}

@Suppress("FunctionName")
private interface CoreApi : StdCallLibrary {
  fun NtQueryInformationProcess(process: Pointer, kind: Int, info: Pointer?, size: Int, needed: IntByReference): Int
}

private val processes by lazy { Native.load("kernel32", ProcessApi::class.java) }
private val tokens by lazy { Native.load("advapi32", TokenApi::class.java) }
private val core by lazy { Native.load("ntdll", CoreApi::class.java) }

private const val ASK_A_LITTLE = 0x1000
private const val TOKEN_QUERY = 0x8
private const val COMMAND_LINE = 60
private const val INTEGRITY = 25

/** The level of a program that Windows trusts little: what the sandbox leaves to a page is this or less. */
private const val LOW = 0x1000

/** The process [pid] of Windows, whose words Java does not tell; null when Windows does not either. */
internal fun windowsProcess(pid: Long): BrowserProcess? {
  val process = processes.OpenProcess(ASK_A_LITTLE, 0, pid.toInt()) ?: return null
  try {
    val needed = IntByReference()
    core.NtQueryInformationProcess(process, COMMAND_LINE, null, 0, needed)
    if (needed.value !in 1..1_000_000) return null
    val line = Memory(needed.value.toLong()).use { info ->
      if (core.NtQueryInformationProcess(process, COMMAND_LINE, info, needed.value, needed) != 0) return null
      // UNICODE_STRING: its length in bytes, and where its text is.
      val length = info.getShort(0).toInt() and 0xffff
      String(info.getPointer(8).getCharArray(0, length / 2))
    }
    return BrowserProcess(windowsWords(line), integrity(process)?.let { it <= LOW })
  }
  finally {
    processes.CloseHandle(process)
  }
}

private fun integrity(process: Pointer): Int? {
  val token = com.sun.jna.ptr.PointerByReference()
  if (tokens.OpenProcessToken(process, TOKEN_QUERY, token) == 0) return null
  try {
    val needed = IntByReference()
    tokens.GetTokenInformation(token.value, INTEGRITY, null, 0, needed)
    if (needed.value !in 1..4096) return null
    return Memory(needed.value.toLong()).use { info ->
      if (tokens.GetTokenInformation(token.value, INTEGRITY, info, needed.value, needed) == 0) return null
      val sid = info.getPointer(0)
      val last = (tokens.GetSidSubAuthorityCount(sid).getByte(0).toInt() and 0xff) - 1
      if (last < 0) null else tokens.GetSidSubAuthority(sid, last).getInt(0)
    }
  }
  finally {
    processes.CloseHandle(token.value)
  }
}
