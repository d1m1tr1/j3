package j3.code.ts

import j3.code.U
import j3.code.indexOfTexts
import j3.code.runUsages
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Usages of the symbols the click table lands on: what is certain clicks back to the symbol, and no use that does is missed. */
class TsUsagesTest {
  private val service = "src/service.ts"
  private val repo = "src/repo.ts"
  private val order = "src/model/order.ts"
  private val status = "src/model/status.ts"
  private val app = "src/App.tsx"
  private val legacy = "src/legacy.jsx"
  private val tests = "tests/app.test.ts"
  private val button = "packages/ui/src/Button.tsx"
  private val core = "packages/core/lib/index.js"
  private val math = "packages/core/lib/math.js"
  private val helpers = "packages/core/lib/helpers.js"
  private val d = "$"

  private val typescript = listOf(
    U(service, "import { Repo, createRepo }", "Repo", 4, 0),
    U(service, "import type { Order, Draft }", "Order", 11, 0),
    U(service, "import { OrderStatus, isOpen }", "OrderStatus", 11, 0),
    U(service, "import * as model", "model", 1, 0),
    U(service, "extends Base<T> {", "Base", 1, 0),
    U(service, "await this.repo.save(o)", "save", 1, 0),
    U(service, "await this.repo.save(o)", "repo", 1, 0),
    U(service, "await this.repo.save(o)", "this", 12, 0),
    U(service, "await this.repo.save(o)", "o)", 5, 0),
    U(service, "this.note(`placed", "note", 1, 0),
    U(service, "`placed $d{o.id} of", "id", 2, 0),
    U(service, "of $d{this.name}`", "name", 1, 0),
    U(service, "if (isOpen(o.status)", "isOpen", 5, 0),
    U(service, "if (isOpen(o.status)", "status", 3, 0),
    U(service, "!== OrderStatus.Paid", "Paid", 1, 0),
    U(service, "this.retries--", "retries", 1, 0),
    U(service, "return total(o.lines.map(", "lines", 1, 0),
    U(service, "({ price: line.qty })", "line", 1, 0),
    U(service, "this.log.push(message)", "log", 1, 0),
    U(service, "console.log(lodash.pad(id), first, rest.length)", "first", 1, 0),
    U(service, "model.Labels.of(d.status)", "of", 1, 0),
    U(service, "model.Labels.of(d.status)", "Labels", 2, 0),
    U(service, "draft(d: Draft): string", "Draft", 3, 0),
    U(service, "const repo = createRepo()", "createRepo", 2, 0),
    U(service, "Service.instance = new Service(repo)", "instance", 3, 0),
    U(service, "Service.instance = new Service(repo)", "repo", 1, 0),
    U(service, "const service = Service.boot()", "boot", 1, 0),
    U(repo, "this.orders.set(order.id, order)", "orders", 2, 0),
    U(repo, "return new MemoryRepo()", "MemoryRepo", 3, 0),
    U(status, "status === Status.Open", "Open", 3, 0),
    U(status, "return prefix + status", "prefix", 1, 0),
    U(order, "lines: Line[]", "Line", 1, 0),
    U(app, "<Card>", "Card", 3, 0),
    U(app, "<Title title={label} />", "Title", 1, 0),
    U(app, "<Title title={label} />", "label", 1, 0),
    U(app, "<Button label=\"Save\"", "Button", 9, 0),
    U(app, "props.onSave(); setCount", "onSave", 1, 2),
    U(app, "props.onSave(); setCount", "props", 1, 0),
    U(app, "setCount(count + 1)", "setCount", 1, 0),
    U(app, "<Check /> saved", "Check", 2, 0),
    U(app, "<p onClick={main}>", "main", 2, 0),
    U(app, "theme.color }}", "color", 1, 0),
    U(app, "<h1 style={{ color: theme.color }}>{title}</h1>", "title", 1, 0),
    U(app, "count / 2 / identity(1)", "identity", 1, 0),
    U(app, "count / 2 / identity(1)", "count", 5, 0),
    U(app, "const label = overload(", "overload", 2, 0),
    U(app, "$d{ratio > 1 ?", "ratio", 1, 0),
    U(app, "type ButtonProps } from", "ButtonProps", 3, 0),
    U(button, "onClick={onSave}>{label}{children}", "onSave", 1, 0),
    U(tests, "repo.find('1')", "find", 1, 0),
    // N11: names brought through a package's `imports` and a folder's `package.json`.
    U("src/subpaths.ts", "shout(String(", "shout", 2, 0),
    U("src/subpaths.ts", "config.port))", "config", 2, 0),
    U("src/subpaths.ts", "legacyThing()\n", "legacyThing", 2, 0),
  )

  private val javascript = listOf(
    U(service, "import { total }", "total", 7, 0),
    U(legacy, "const cart = new Cart('me')", "Cart", 4, 0),
    U(legacy, "cart.add(items[0]).clear()", "add", 1, 0),
    U(legacy, "sum(items) + core.total(items) + half(2)", "half", 3, 0),
    U(legacy, "sum(items) + core.total(items) + half(2)", "core", 2, 0),
    U(legacy, "label={core.format(amount)}", "format", 1, 0),
    U(legacy, "label={core.format(amount)}", "amount", 1, 0),
    U(legacy, "onSave={onSave} />", "onSave}", 1, 0),
    U(core, "return round(items.reduce(", "round", 2, 0),
    U(core, "sum + item.price, 0", "sum", 1, 0),
    U(core, "this.items.push(item)", "items", 2, 1),
    U(core, "this.owner = owner\n", "owner\n", 1, 0),
    U(core, "version: helpers.version,", "version,", 2, 0),
    U(core, "helpers.pad(String(value))", "pad", 2, 0),
    U(core, "helpers.pad(String(value))", "helpers", 2, 0),
    U(math, "(value) => value / 2", "value /", 1, 0),
    U(helpers, "module.exports.ratio = ratio\n", "ratio\n", 1, 0),
    U(tests, "tiny()\n", "tiny", 2, 0),
  )

  private val shop = indexOfTexts(TS_ROOT, TS_SHOP) { TsParser }

  /** A JavaScript project of its own: modules with `import` and with `require`, a class behind another name, a value of a type that is not said. */
  private val jsApp = mapOf(
    "lib/store.js" to "export class Store {\n  constructor(name) {\n    this.name = name\n    this.rows = []\n  }\n  save(row) {\n    this.rows.push(row)\n    return this\n  }\n  count() { return this.rows.length }\n}\n" +
      "export function open(name) { return new Store(name) }\nexport const LIMIT = 10\nexport default function boot() { return open('main') }\n",
    "lib/cache.js" to "import { Store, LIMIT } from './store.js'\nexport class Cache {\n  constructor() { this.inner = new Store('c') }\n  save(row) { return this.inner.save(row) }\n  full() { return this.inner.count() > LIMIT }\n}\n",
    "main.js" to "import start, { open, Store as Shop, LIMIT } from './lib/store.js'\nimport { Cache } from './lib/cache.js'\nconst s = open('a')\ns.save(1)\nconst t = new Shop('b')\nt.save(2)\nt.count()\n" +
      "const c = new Cache()\nc.save(3)\nc.full()\nfunction pick(x) { return x ? s : c }\npick(1).save(4)\nstart()\nconsole.log(LIMIT, t.name)\n",
    "cjs/util.js" to "function pad(text) { return text + ' ' }\nfunction trim(text) { return text.trim() }\nconst WIDTH = 8\nmodule.exports = { pad, trim, WIDTH }\n",
    "cjs/run.js" to "const { pad, trim: cut } = require('./util')\nconst util = require('./util')\npad('a')\ncut(' b ')\nutil.pad('c')\nconsole.log(util.WIDTH)\n",
  )

  private val project = listOf(
    U("lib/store.js", "export class Store", "Store", 6, 0),
    U("lib/store.js", "  save(row) {", "save", 2, 2),
    U("lib/store.js", "count() {", "count", 2, 0),
    U("lib/store.js", "export function open", "open", 3, 0),
    U("lib/store.js", "export const LIMIT", "LIMIT", 4, 0),
    U("lib/store.js", "function boot()", "boot", 2, 0),
    U("lib/store.js", "save(row) {", "row", 1, 0),
    U("lib/store.js", "constructor(name)", "name", 1, 0),
    U("lib/cache.js", "export class Cache", "Cache", 2, 0),
    U("lib/cache.js", "save(row) { return", "save", 1, 2),
    U("lib/cache.js", "full() {", "full", 1, 0),
    U("main.js", "s = open", "s", 2, 0),
    U("main.js", "t = new Shop", "t", 3, 0),
    U("main.js", "c = new Cache", "c", 3, 0),
    U("main.js", "function pick", "pick", 1, 0),
    U("main.js", "pick(x)", "x", 1, 0),
    U("cjs/util.js", "function pad", "pad", 4, 0),
    U("cjs/util.js", "function trim", "trim", 4, 0),
    U("cjs/util.js", "const WIDTH", "WIDTH", 2, 0),
    U("cjs/util.js", "pad(text)", "text", 1, 0),
    U("cjs/run.js", "const util =", "util", 2, 0),
    U("cjs/run.js", "cut(' b ')", "cut", 4, 0),
  )

  @Test
  fun `the usages table of a JavaScript project`() {
    assertTrue(javascript.size + project.size >= 30, "at least 30 symbols of JavaScript in the two tables")
    runUsages("js2", listOf(indexOfTexts("/p/app", jsApp) { TsParser }), project, mapOf("/p/app" to jsApp), TsParser, TsRules)
  }

  @Test
  fun `the usages table of TypeScript`() {
    assertTrue(typescript.size >= 30, "at least 30 symbols")
    runUsages("ts", listOf(shop), typescript, mapOf(TS_ROOT to TS_SHOP), TsParser, TsRules)
  }

  @Test
  fun `the usages table of JavaScript`() {
    runUsages("js", listOf(shop), javascript, mapOf(TS_ROOT to TS_SHOP), TsParser, TsRules)
  }
}
