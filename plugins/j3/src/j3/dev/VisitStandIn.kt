package j3.dev

import j3.J3Paths
import j3.agents.CLAUDE_NPM
import j3.agents.INSTALL_LOCK
import j3.agents.NpmEnd
import j3.agents.NpmInstaller
import j3.settings.AgentProgram
import j3.settings.J3SettingsService
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/** What a rehearsal of `visit-real` leaves in the home while its made-up adapter is there. */
internal fun visitStandInMark(): Path = J3Paths.home().resolve("visit-stand-in.txt")

/** What a rehearsal says to have sent, as `visit-real.txt` does for a real run. */
internal fun visitRehearsedMark(): Path = J3Paths.home().resolve("visit-stand-in-sent.txt")

/**
 * Claude Code for a rehearsal of `visit-real` (#30), made of two scripts for Node.js: an adapter in the place of the real one
 * in this dev home, and a program that the settings of this home locate. All of j3 between them is the real thing.
 * Both keep one record of the conversation, as the real ones do. Nothing here speaks to anybody. [way] is one of [VISIT_STAND_IN_WAYS].
 */
internal class VisitStandIn(private val way: String, private val folder: Path = Files.createDirectories(J3Paths.home().resolve("visit-stand-in-${System.currentTimeMillis()}"))) {
  private val adapter: Path = J3Paths.agents().resolve(CLAUDE_NPM.id).resolve(CLAUDE_NPM.version)
  private val aside: Path = folder.resolve("adapter-of-before")
  private var programs: List<AgentProgram>? = null

  /** Not for the UI thread. */
  suspend fun lay() {
    Files.deleteIfExists(visitRehearsedMark())
    Files.writeString(visitStandInMark(), "$folder\n")
    Files.writeString(folder.resolve("way"), way)
    val program = Files.writeString(folder.resolve("claude"), PROGRAM)
    Files.setPosixFilePermissions(program, PosixFilePermissions.fromString("rwx------"))
    // One step for the app, which may be about to fetch the real one.
    synchronized(INSTALL_LOCK) {
      if (Files.exists(adapter)) Files.move(adapter, aside, StandardCopyOption.ATOMIC_MOVE)
      NpmInstaller(run = { _, made, _ ->
        for (name in CLAUDE_NPM.packages) Files.createDirectories(made.resolve(name))
        Files.writeString(made.resolve("node_modules/.package-lock.json"), "{}")
        val script = made.resolve(CLAUDE_NPM.script)
        Files.createDirectories(script.parent)
        Files.writeString(script.resolveSibling("package.json"), "{\"type\":\"commonjs\"}")
        Files.writeString(script, ADAPTER)
        NpmEnd(0, null)
      }, network = { env, _ -> env }).install(CLAUDE_NPM, listOf("nothing"), emptyMap())
    }
    val settings = J3SettingsService.getInstance()
    programs = settings.loadedValues().agentPrograms
    settings.change { now -> now.copy(agentPrograms = now.agentPrograms.filter { it.id != "claude" } + AgentProgram("claude", program.toString())) }
  }

  /** How many messages the made-up agent got from j3 and in its terminal. */
  fun got(): String = listOf("adapter", "terminal").joinToString(" ") { name -> "$name=" + folder.resolve("got-$name").let { if (Files.exists(it)) Files.readAllLines(it).size else 0 } }

  /** The home is as it was. Its record stays in [folder], to look at. */
  fun clear() {
    // Those of before are not known when an app before this one laid it.
    J3SettingsService.getInstance().change { now -> now.copy(agentPrograms = programs ?: now.agentPrograms.filter { it.id != "claude" }) }
    synchronized(INSTALL_LOCK) {
      if (Files.exists(adapter)) adapter.toFile().deleteRecursively()
      if (Files.exists(aside)) Files.move(aside, adapter, StandardCopyOption.ATOMIC_MOVE)
    }
    Files.deleteIfExists(visitStandInMark())
    Files.deleteIfExists(visitRehearsedMark())
  }

  companion object {
    /** The one that a rehearsal left in this home on purpose, with its adapter in its place. */
    fun left(): VisitStandIn = VisitStandIn("answers", Path.of(Files.readString(visitStandInMark()).trim()))
  }
}

/** The adapter: greets, makes a session, takes one up unless the program has it open, reads the record, and answers. It asks once whether it may write a file. */
private val ADAPTER = """
const fs = require('fs'), path = require('path'), crypto = require('crypto'), readline = require('readline')
const dir = path.dirname(process.env.CLAUDE_CODE_EXECUTABLE)
const file = n => path.join(dir, n)
const record = () => fs.existsSync(file('record')) ? fs.readFileSync(file('record'), 'utf8').split('\n').filter(Boolean).map(l => JSON.parse(l)) : []
const keep = (user, text) => { const m = { id: crypto.randomUUID(), user, text }; fs.appendFileSync(file('record'), JSON.stringify(m) + '\n'); return m }
const send = o => process.stdout.write(JSON.stringify({ jsonrpc: '2.0', ...o }) + '\n')
const update = (sessionId, u) => send({ method: 'session/update', params: { sessionId, update: u } })
const chunk = m => ({ sessionUpdate: m.user ? 'user_message_chunk' : 'agent_message_chunk', messageId: m.id, content: { type: 'text', text: m.text } })
const picked = { model: 'opus', effort: 'high' }
const select = (id, name, category, values) => ({ type: 'select', id, name, category, currentValue: picked[id], options: values.map(v => ({ value: v.toLowerCase(), name: v })) })
const options = () => [select('model', 'Model', 'model', ['Opus', 'Haiku']), select('effort', 'Effort', 'thought_level', ['Low', 'High'])]
const modes = () => ({ currentModeId: 'auto', availableModes: ['auto', 'default', 'acceptEdits', 'plan', 'bypassPermissions'].map(id => ({ id, name: id })) })
let asked = null
async function answer(m) {
  const p = m.params || {}
  switch (m.method) {
    case 'initialize': return { protocolVersion: 1, agentCapabilities: { loadSession: true, sessionCapabilities: { resume: {} } }, authMethods: [], _meta: { sessionRead: { supported: true } } }
    case 'session/new': { const sessionId = crypto.randomUUID(); fs.writeFileSync(file('session'), sessionId); return { sessionId, modes: modes(), configOptions: options() } }
    case 'session/resume':
      if (fs.existsSync(file('lock'))) throw { code: -32600, message: 'This Claude session is in use by another Claude Code process.', data: { reason: 'thread_active_writer' } }
      if (fs.readFileSync(file('session'), 'utf8') !== p.sessionId) throw { code: -32002, message: 'Resource not found' }
      return { modes: modes(), configOptions: options() }
    case '_session/read': {
      const all = record(), from = p.replayFrom.type === 'cursor' ? Number(p.replayFrom.cursorId.slice(1)) : 0
      for (const one of all.slice(from)) update(p.sessionId, chunk(one))
      return { cursorId: 'c' + all.length }
    }
    case 'session/set_config_option': picked[p.configId] = p.value; return { configOptions: options() }
    case 'session/set_mode': update(p.sessionId, { sessionUpdate: 'current_mode_update', currentModeId: p.modeId }); return {}
    case 'session/prompt': {
      const text = p.prompt.filter(b => b.type === 'text').map(b => b.text).join('\n')
      fs.appendFileSync(file('got-adapter'), 'one\n')
      let said = 'ok'
      if (record().length === 0) {
        const no = await new Promise(done => { asked = done; send({ id: 'ask', method: 'session/request_permission', params: { sessionId: p.sessionId, toolCall: { toolCallId: 'w1', title: 'Write notes.txt', kind: 'edit', rawInput: { file_path: path.join(process.cwd(), 'notes.txt'), content: 'KIWI' } }, options: [{ optionId: 'allow', name: 'Allow', kind: 'allow_once' }, { optionId: 'reject', name: 'Reject', kind: 'reject_once' }] } }) })
        if (no !== 'reject') said = 'It was allowed: ' + no
      }
      keep(true, text)
      if (text.includes('Which words')) said = record().filter(r => r.user).map(r => (r.text.match(/Remember the word (\w+)/) || [])[1]).filter(Boolean).join(', ')
      update(p.sessionId, chunk(keep(false, said)))
      return { stopReason: 'end_turn' }
    }
    default: return {}
  }
}
readline.createInterface({ input: process.stdin }).on('line', async line => {
  const m = JSON.parse(line)
  if (!m.method) { if (m.id === 'ask' && asked) asked(((m.result || {}).outcome || {}).optionId || 'none'); return }
  if (m.id === undefined) return
  try { send({ id: m.id, result: await answer(m) }) } catch (e) { send({ id: m.id, error: e.code ? e : { code: -32603, message: String(e) } }) }
}).on('close', () => process.exit(0))
""".trimIndent() + "\n"

/**
 * The program: offers an update, asks about the folder with "No, exit" marked, shows the conversation and takes messages, `/exit` as one.
 * As the real one it draws the conversation on a screen of its own, which keeps nothing of what goes off it, with the title of
 * the thread in the frame of the box; the lines of the hooks push a message off that screen.
 * The way `asks` looks like Codex: its question about the folder, a box that is there before the conversation and loses what is typed then, and the list of commands over the box.
 */
private val PROGRAM = """
#!/usr/bin/env node
const fs = require('fs'), path = require('path'), crypto = require('crypto')
const dir = path.dirname(fs.realpathSync(process.argv[1])), file = n => path.join(dir, n), args = process.argv.slice(2)
if (args[0] === '--version') { console.log('2.1.358 (Claude Code)'); process.exit(0) }
if (args[0] !== '--resume') { console.log('Commands:'); process.exit(0) }
const way = fs.readFileSync(file('way'), 'utf8')
if (way === 'ends') { console.log('Something is wrong. Goodbye.'); process.exit(0) }
if (fs.readFileSync(file('session'), 'utf8') !== args[1]) { console.log('No conversation found'); process.exit(1) }
fs.writeFileSync(file('lock'), String(process.pid))
const end = code => { try { fs.unlinkSync(file('lock')) } catch {} process.stdout.write('\x1b[?1049l\r\n'); process.exit(code) }
process.on('SIGHUP', () => end(129)); process.on('SIGTERM', () => end(143))
const record = () => fs.readFileSync(file('record'), 'utf8').split('\n').filter(Boolean).map(l => JSON.parse(l))
const keep = (user, text) => fs.appendFileSync(file('record'), JSON.stringify({ id: crypto.randomUUID(), user, text }) + '\n')
const codex = way === 'asks', MARK = codex ? '\u203a' : '\u276f', SAYS = codex ? '\u2022 ' : '\u23fa '
const menus = codex ? [
  { asks: 'Trust this folder? Codex can read, edit, and run files here. Your trust decision will be saved.', options: ['1. Trust and continue', '2. Back to Agent Command Center'], at: 0, good: 0 },
] : [
  { asks: 'Update available! 2.1.358 -> 2.1.359', options: ['1. Update now', '2. Skip', '3. Skip until next version'], at: 0, good: 1 },
  { asks: 'Quick safety check: Is this a project you created or one you trust?', options: ['No, exit', 'Yes, I trust this folder'], at: 0, good: 1 },
]
let box = '', busy = false, hooks = 0, own = false, loading = false
function draw() {
  let s = '\x1b[2J\x1b[H'
  if (menus.length) s += menus[0].asks + '\r\n\r\n' + menus[0].options.map((o, i) => (i === menus[0].at ? MARK + '\u00a0' : '  ') + o).join('\r\n') + '\r\n\r\nEnter to confirm\r\n'
  else {
    const all = loading ? [] : record(), lines = loading ? ['  Resuming session\u2026', ''] : [], last = all.length - (busy ? 0 : 1)
    all.forEach((m, i) => {
      if (hooks && i === last) for (let n = 1; n <= hooks; n++) lines.push('  \u23bf  hook ' + n)
      lines.push(m.user ? MARK + ' ' + m.text.split('\n').pop() : SAYS + m.text, '')
    })
    if (busy) { for (let n = 1; n <= hooks; n++) lines.push('  \u23bf  hook ' + n); lines.push('\u273b Thinking\u2026 (esc to interrupt)', '') }
    else if (hooks) lines.push('\u273b Saut\u00e9ed for 3s \u00b7 done 4:19 PM', '')
    if (codex) lines.push(...(box.startsWith('/') ? [MARK + ' /exit  exit', ''] : []), MARK + ' ' + (box || 'Ask Codex to do anything'), '', '  GPT \u00b7 /x \u00b7 Remember KIWI', '  ? for shortcuts')
    else lines.push('\u2500'.repeat(20) + ' Remember the word KIWI. Answer only: ok. \u2500', '\u276f\u00a0' + box, '\u2500'.repeat(60), '  auto mode on')
    // Line by line over the old ones: a cleared screen would go into the history.
    s = (own ? '' : '\x1b[?1049h') + '\x1b[H' + lines.slice(-Math.max(8, (process.stdout.rows || 24) - 1)).map(l => l + '\x1b[K').join('\r\n') + '\x1b[J'
    own = true
  }
  process.stdout.write(s)
}
function enter() {
  if (menus.length) { const m = menus.shift(); if (m.at !== m.good) end(1); if (codex) { loading = true; setTimeout(() => { loading = false; draw() }, 4000) } return }
  const text = box; box = ''
  if (!text) return
  // The real adapter can give this word as a message: one way of the rehearsal does.
  if (text === '/exit') { if (way === 'leaves') keep(true, text); end(0) }
  keep(true, text); busy = true; hooks = 0
  if (way !== 'silent') setTimeout(() => { hooks = process.stdout.rows || 24; draw() }, 600)
  fs.appendFileSync(file('got-terminal'), 'one\n')
  if (way !== 'silent') setTimeout(() => { keep(false, 'ok'); busy = false; draw() }, 1500)
}
process.stdin.setRawMode(true); process.stdin.setEncoding('utf8')
process.stdin.on('data', data => {
  for (const key of data.match(/\x1b\[[A-D]|[\s\S]/g) || []) {
    if (key === '\x1b[A' || key === '\x1b[B') { if (menus.length) menus[0].at = Math.max(0, Math.min(menus[0].options.length - 1, menus[0].at + (key.endsWith('A') ? -1 : 1))) }
    else if (key === '\r') enter()
    else if (key === '\x03') end(130)
    else if (!menus.length && !loading) box += key
  }
  draw()
}).on('end', () => end(129))
setTimeout(draw, 700)
""".trimIndent() + "\n"
