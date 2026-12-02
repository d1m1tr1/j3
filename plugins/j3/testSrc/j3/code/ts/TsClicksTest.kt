package j3.code.ts

import j3.code.C
import j3.code.Click
import j3.code.E
import j3.code.IndexLimits
import j3.code.N
import j3.code.O
import j3.code.OverlayIndex
import j3.code.Resolution
import j3.code.indexOfTexts
import j3.code.offsetOf
import j3.code.resolve
import j3.code.runClicks
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TsClicksTest {
  private val service = "src/service.ts"
  private val repo = "src/repo.ts"
  private val order = "src/model/order.ts"
  private val status = "src/model/status.ts"
  private val app = "src/App.tsx"
  private val legacy = "src/legacy.jsx"
  private val tests = "tests/app.test.ts"
  private val button = "packages/ui/src/Button.tsx"
  private val card = "packages/ui/src/Card.tsx"
  private val icons = "packages/ui/src/icons.ts"
  private val core = "packages/core/lib/index.js"
  private val math = "packages/core/lib/math.js"
  private val helpers = "packages/core/lib/helpers.js"
  private val subpaths = "src/subpaths.ts"
  private val d = "$"

  private val table = listOf(
    // src/service.ts: imports, through paths, an index and a workspace package
    Click(service, "import { Repo, createRepo }", "Repo", E(repo, "export interface Repo")),
    Click(service, "import type { Order, Draft }", "Order", E(order, "export interface Order")),
    Click(service, "import { OrderStatus, isOpen }", "OrderStatus", E(status, "export enum Status")),
    Click(service, "import * as model", "model", E(service, "import * as model from './model'")),
    Click(service, "import { total }", "total", E(core, "function total(items)")),
    Click(service, "import lodash", "lodash", O("lodash")),
    Click(service, "extends Base<T> {", "Base", E(service, "export class Base<T>")),
    Click(service, "Service<T extends Order>", "Order", E(order, "export interface Order")),
    Click(service, "constructor(private repo: Repo,", "Repo", E(repo, "export interface Repo")),
    // members through this and stated types
    Click(service, "await this.repo.save(o)", "save", E(repo, "save(order: Order): Promise<void>")),
    Click(service, "await this.repo.save(o)", "repo", E(service, "constructor(private repo: Repo")),
    Click(service, "await this.repo.save(o)", "this", E(service, "export class Service<T extends Order>")),
    Click(service, "await this.repo.save(o)", "o)", E(service, "place = async (o: T) => {")),
    Click(service, "this.note(`placed", "note", E(service, "protected note(message: string)")),
    Click(service, "`placed $d{o.id} of", "placed", N),
    Click(service, "`placed $d{o.id} of", "id", E(order, "id: string")),
    Click(service, "of $d{this.name}`", "name", E(service, "constructor(private repo: Repo, readonly name")),
    Click(service, "if (isOpen(o.status)", "isOpen", E(status, "export const isOpen")),
    Click(service, "if (isOpen(o.status)", "status", E(order, "status: Status")),
    Click(service, "!== OrderStatus.Paid", "Paid", E(status, "Paid = 'paid',")),
    Click(service, "!== OrderStatus.Paid", "OrderStatus", E(status, "export enum Status")),
    Click(service, "this.retries--", "retries", E(service, "private retries = 3")),
    Click(service, "return total(o.lines.map(", "total", E(core, "function total(items)")),
    Click(service, "return total(o.lines.map(", "lines", E(order, "lines: Line[]")),
    Click(service, "return total(o.lines.map(", "map", N),
    Click(service, "({ price: line.qty })", "qty", C(1, order)),
    Click(service, "({ price: line.qty })", "line", E(service, "return total(o.lines.map((line)")),
    Click(service, "({ price: line.qty })", "price", N),
    Click(service, "this.log.push(message)", "message", E(service, "protected note(message: string)")),
    Click(service, "this.log.push(message)", "log", E(service, "protected log: string[]")),
    // destructuring, a namespace import, what is outside
    Click(service, "console.log(lodash.pad(id), first, rest.length)", "first", E(service, "const { id, lines: [first, ...rest] } = d")),
    Click(service, "console.log(lodash.pad(id), first, rest.length)", "rest", E(service, "const { id, lines: [first, ...rest] } = d")),
    Click(service, "console.log(lodash.pad(id), first, rest.length)", "id)", E(service, "const { id, lines: [first, ...rest] } = d")),
    Click(service, "console.log(lodash.pad(id), first, rest.length)", "log", O("console")),
    Click(service, "console.log(lodash.pad(id), first, rest.length)", "pad", O("lodash")),
    Click(service, "model.Labels.of(d.status)", "of", E(status, "export function of(status: Status)")),
    Click(service, "model.Labels.of(d.status)", "Labels", E(status, "export namespace Labels")),
    Click(service, "model.Labels.of(d.status)", "status", E(order, "status: Status")),
    Click(service, "draft(d: Draft): string", "Draft", E(order, "export type Draft = Order")),
    Click(service, "const repo = createRepo()", "createRepo", E(repo, "export function createRepo()")),
    Click(service, "Service.instance = new Service(repo)", "instance", E(service, "static instance?: Service<Order>")),
    Click(service, "Service.instance = new Service(repo)", "repo", E(service, "const repo = createRepo()")),
    Click(service, "service.draft({} as Draft)", "draft", C(1, service)),
    Click(service, "const service = Service.boot()", "boot", E(service, "static boot(): Service<Order>")),
    Click(repo, "this.orders.set(order.id, order)", "id", E(order, "id: string")),
    Click(repo, "this.orders.set(order.id, order)", "orders", E(repo, "private orders = new Map")),
    Click(repo, "this.orders.set(order.id, order)", "set", O("Map")),
    Click(repo, "return new MemoryRepo()", "MemoryRepo", E(repo, "export class MemoryRepo implements Repo")),
    Click(status, "status === Status.Open", "Open", E(status, "Open = 'open',")),
    Click(status, "return prefix + status", "prefix", E(status, "export const prefix")),
    Click(order, "lines: Line[]", "Line", E(order, "export type Line")),
    // src/App.tsx: JSX, generics beside it, templates
    Click(app, "<Card>", "Card", E(card, "export default function Card(props)")),
    Click(app, "<Title title={label} />", "Title", E(app, "function Title(")),
    Click(app, "<Title title={label} />", "label", E(app, "const label = overload(")),
    Click(app, "<Title title={label} />", "title", C(1, app)),
    Click(app, "<Button label=\"Save\"", "Button", E(button, "export function Button(")),
    Click(app, "<Button label=\"Save\" onSave", "onSave", C(2, app)),
    Click(app, "props.onSave(); setCount", "onSave", E(app, "type Props = { title: string; onSave: () => void }")),
    Click(app, "props.onSave(); setCount", "props", E(app, "export function App(props: Props)")),
    Click(app, "setCount(count + 1)", "setCount", E(app, "const [count, setCount] = useState")),
    Click(app, "<Check /> saved", "Check", E(icons, "export const Check")),
    Click(app, "<Check /> saved", "saved", N),
    Click(app, "times, main is not", "main", N),
    Click(app, "<p onClick={main}>", "main", E(service, "export default function main()")),
    Click(app, "<p onClick={main}>", "onClick", N),
    Click(app, "<p onClick={main}>", "p", N),
    Click(app, "{Service.instance}", "instance", E(service, "static instance?: Service<Order>")),
    Click(app, "{Service.instance}", "Service", E(service, "export class Service<T extends Order>")),
    Click(app, "theme.color }}", "color", E("packages/ui/src/theme.ts", "export const theme")),
    Click(app, "theme.color }}", "theme", E("packages/ui/src/theme.ts", "export const theme")),
    Click(app, "<h1 style={{ color: theme.color }}>{title}</h1>", "title", E(app, "function Title({ title }")),
    Click(app, "useState<number>(0)", "useState", O("react")),
    Click(app, "count / 2 / identity(1)", "identity", E(app, "const identity = <T,>")),
    Click(app, "count / 2 / identity(1)", "count", E(app, "const [count, setCount]")),
    Click(app, "(value: T): T => value", "T =>", E(app, "const identity = <T,>")),
    Click(app, "const label = overload(", "overload", E(order, "export function overload(value: string): string")),
    Click(app, "`many $d{count}`", "count", E(app, "const [count, setCount]")),
    Click(app, "`many $d{count}`", "many", N),
    Click(app, "$d{ratio > 1 ?", "ratio", E(app, "const ratio = count / 2")),
    Click(app, "type ButtonProps } from", "ButtonProps", E(button, "export interface ButtonProps")),
    Click(app, "import React,", "React", O("react")),
    Click(app, "import main, { Service }", "main", E(service, "export default function main()")),
    Click(button, "onClick={onSave}>{label}{children}", "onSave", E(button, "export function Button({ label, onSave, children }")),
    Click(button, "onClick={onSave}>{label}{children}", "children", E(button, "export function Button({ label, onSave, children }")),
    Click(button, "}: ButtonProps) {", "ButtonProps", E(button, "export interface ButtonProps")),
    Click(card, "{props.children}", "children", C(1, button)),
    // src/legacy.jsx and the CommonJS package it requires
    Click(legacy, "const cart = new Cart('me')", "Cart", E(core, "class Cart {")),
    Click(legacy, "cart.add(items[0]).clear()", "add", E(core, "add(item) {")),
    Click(legacy, "cart.add(items[0]).clear()", "clear", C(1, core)),
    Click(legacy, "sum(items) + core.total(items) + half(2)", "sum", E(core, "function total(items)")),
    Click(legacy, "sum(items) + core.total(items) + half(2)", "total", E(core, "function total(items)")),
    Click(legacy, "sum(items) + core.total(items) + half(2)", "half", E(math, "exports.half = ")),
    Click(legacy, "sum(items) + core.total(items) + half(2)", "core", E(legacy, "const core = require('@acme/core')")),
    Click(legacy, "label={core.format(amount)}", "format", E(core, "module.exports = { total, Cart,")),
    Click(legacy, "label={core.format(amount)}", "amount", E(legacy, "const amount = sum(items)")),
    Click(legacy, "onSave={onSave} />", "onSave}", E(legacy, "export function Legacy({ items, onSave })")),
    Click(legacy, "const { Cart, total: sum }", "total", E(core, "function total(items)")),
    Click(core, "return round(items.reduce(", "round", E(math, "exports.round = function (value)")),
    Click(core, "sum + item.price, 0", "sum", E(core, "return round(items.reduce((sum, item)")),
    Click(core, "sum + item.price, 0", "price", N),
    Click(core, "this.items.push(item)", "items", E(core, "this.items = []")),
    Click(core, "this.owner = owner\n", "owner\n", E(core, "constructor(owner) {")),
    Click(core, "version: helpers.version,", "version,", E(helpers, "const version = '1.0'")),
    Click(core, "helpers.pad(String(value))", "pad", E(helpers, "function pad(text)")),
    Click(core, "helpers.pad(String(value))", "helpers", E(core, "const helpers = require('./helpers')")),
    Click(core, "helpers.pad(String(value))", "String", O("String")),
    Click(math, "return Math.round(value * 100) / 100", "round", O("Math")),
    Click(math, "(value) => value / 2", "value /", E(math, "exports.half = (value)")),
    Click(helpers, "module.exports.ratio = ratio\n", "ratio\n", E(helpers, "const ratio = 10 / 4 / 2")),
    Click(helpers, "const pattern = /ab+c\\/[/\\]]/gi", "ab", N),
    // tests/app.test.ts: through two index files, a .js specifier, node_modules
    Click(tests, "expect(isOpen(OrderStatus.Open)).toBe(true)", "isOpen", E(status, "export const isOpen")),
    Click(tests, "expect(isOpen(OrderStatus.Open)).toBe(true)", "Open)", E(status, "Open = 'open',")),
    Click(tests, "expect(isOpen(OrderStatus.Open)).toBe(true)", "toBe", O("expect")),
    Click(tests, "await service.place({ id: '1'", "place", E(service, "place = async (o: T) => {")),
    Click(tests, "const service: Service<any>", "Service", E(service, "export class Service<T extends Order>")),
    Click(tests, "repo.find('1')", "find", E(repo, "find(id: string): Order | undefined {")),
    Click(tests, "new MemoryRepo()", "MemoryRepo", E(repo, "export class MemoryRepo implements Repo")),
    Click(tests, "describe('service'", "describe", O("describe")),
    Click(tests, "tiny()\n", "tiny", E("node_modules/tiny/index.js", "exports.tiny = function")),
    // N11 (src/subpaths.ts): a package's own `imports`, a folder with a `package.json`, as the compiler resolves them.
    Click(subpaths, "shout(String(", "shout", E("src/util/strings.ts", "export function shout(")),
    Click(subpaths, "import { shout }", "shout", E("src/util/strings.ts", "export function shout(")),
    Click(subpaths, "config.port))", "config", E("src/config.ts", "export const config")),
    Click(subpaths, "config.port))", "port", E("src/config.ts", "export const config")),
    Click(subpaths, "= UiButton", "UiButton", E(button, "export function Button(")),
    Click(subpaths, "legacyThing()\n", "legacyThing", E("src/lib/legacy-pkg/types.d.ts", "export declare function legacyThing")),
    Click(subpaths, "nothing()\n", "nothing", N),
    // A module's specifier: the file it names, at line 1; through paths and an index; a package in no root is outside.
    Click(service, "from './repo'", "repo", E(repo, "import type { Order } from './model'", line = 1)),
    Click(service, "from '@app/model'", "@app", E("src/model/index.ts", "export * from './order'", line = 1)),
    Click(service, "from 'lodash'", "lodash", O("lodash")),
    Click(core, "require('./math')", "math", E(math, "exports.round", line = 1)),
  )

  private val parserOf = { _: String -> TsParser }
  private val shop = indexOfTexts(TS_ROOT, TS_SHOP, parserOf)

  @Test
  fun `the click table`() {
    assertTrue(table.size >= 75, "at least 75 rows")
    assertTrue(table.count { !it.file.endsWith(".ts") } * 2 >= table.size - 20, "a good share of the rows is in .tsx, .jsx and .js")
    val counts = runClicks("ts", listOf(shop), table, TS_SHOP, TsParser, TsRules)
    assertEquals(0, counts["wrong"])
    val code = TS_SHOP.filterKeys { it.endsWith(".ts") || it.endsWith(".tsx") || it.endsWith(".js") || it.endsWith(".jsx") }
    assertTrue(code.all { !TsParser.parse(it.value, it.key).broken }, "every fixture file parses clean")
  }

  @Test
  fun `a module's path is never a local name, and a method called import names no module`() {
    val files = TS_SHOP + ("src/odd.ts" to "const lodash = 1\nimport 'lodash'\nconst loader = { import(p: string) {} }\nloader.import('./repo')\n")
    val view = indexOfTexts(TS_ROOT, files, parserOf)
    val text = files.getValue("src/odd.ts")
    fun at(at: String, on: String) = resolve(listOf(view), "src/odd.ts", TsParser.parse(text, "src/odd.ts"), offsetOf(text, at, on), TsRules, IndexLimits())
    assertEquals(Resolution.Outside("lodash"), at("import 'lodash'", "lodash"))
    assertTrue(at("loader.import('./repo')", "repo") !is Resolution.Exact, "a method's argument is no module")
  }

  @Test
  fun `the generated file and node_modules are not in the index`() {
    assertTrue("src/gen.ts" !in shop.paths())
    assertTrue(shop.paths().none { it.startsWith("node_modules/") })
    assertTrue(shop.named("tiny").isEmpty(), "a vendored name is never among the names")
  }

  @Test
  fun `in a worktree the same clicks land in the worktree, and a changed file is the one seen`() {
    val changed = TS_SHOP.getValue(repo).replace("export interface Repo {", "// Where orders are kept.\nexport interface Repo {")
    val kept = TS_SHOP.filterKeys { it.endsWith(".json") || it.startsWith("node_modules/") }
    val own = indexOfTexts("/w/t1", kept + (repo to changed), parserOf)
    val worktree = OverlayIndex("/w/t1", shop, own, shop.paths().filter { it != repo }.toSet())
    val files = TS_SHOP + (repo to changed)
    val rows = listOf(
      Click(service, "await this.repo.save(o)", "save", E(repo, "save(order: Order): Promise<void>", root = "/w/t1", line = 5)),
      Click(service, "import { total }", "total", E(core, "function total(items)", root = "/w/t1")),
      Click(app, "<Card>", "Card", E(card, "export default function Card(props)", root = "/w/t1")),
      Click(tests, "tiny()\n", "tiny", E("node_modules/tiny/index.js", "exports.tiny = function", root = "/w/t1")),
      Click(app, "<Button label=\"Save\" onSave", "onSave", C(2, app)),
    )
    runClicks("ts", listOf(worktree), rows, files, TsParser, TsRules)
    val text = files.getValue(app)
    val found = resolve(listOf(worktree), app, TsParser.parse(text, app), offsetOf(text, "<Button label=\"Save\" onSave", "onSave"), TsRules, IndexLimits()) as Resolution.Candidates
    assertTrue(found.targets.all { it.root == "/w/t1" }, "no candidate is the main checkout's copy")
  }
}
