package j3.code.ts

/** The root of the TypeScript and JavaScript fixture project. */
internal const val TS_ROOT = "/p/shop"

private const val D = "$"

/** The fixture project: path to text, so no test reads the disk. Two workspace packages, a `tsconfig` with `paths`, `.ts`, `.tsx`, `.js` and `.jsx`. */
internal val TS_SHOP: Map<String, String> = mapOf(
  "package.json" to """
    {"name": "shop", "private": true, "workspaces": ["packages/*"],
     "imports": {"#util/*": "./src/util/*.ts", "#config": {"types": "./src/config.ts", "default": "./src/config.js"}, "#ui": "@acme/ui"}}
  """.trimIndent() + "\n",
  "tsconfig.json" to """
    {
      // paths of the app
      "extends": "./tsconfig.base.json",
      "compilerOptions": { "baseUrl": ".", "paths": { "@app/*": ["src/*"], }, },
    }
  """.trimIndent() + "\n",
  "tsconfig.base.json" to "{ \"compilerOptions\": { \"strict\": true } }\n",

  "packages/ui/package.json" to """
    {"name": "@acme/ui", "exports": {".": {"types": "./src/index.ts", "default": "./dist/index.js"}, "./theme": "./src/theme.ts"}}
  """.trimIndent() + "\n",
  "packages/ui/src/index.ts" to """
    export { Button } from './Button'
    export type { ButtonProps } from './Button'
    export * from './icons'
    export { default as Card } from './Card'
  """.trimIndent() + "\n",
  "packages/ui/src/Button.tsx" to """
    import type { ReactNode } from 'react'

    export interface ButtonProps {
      label: string
      onSave?: () => void
      children?: ReactNode
    }

    export function Button({ label, onSave, children }: ButtonProps) {
      return <button className="btn" onClick={onSave}>{label}{children}</button>
    }
  """.trimIndent() + "\n",
  "packages/ui/src/Card.tsx" to """
    export default function Card(props) {
      return <div className="card">{props.children}</div>
    }
  """.trimIndent() + "\n",
  "packages/ui/src/icons.ts" to "export const Check = () => 'yes'\nexport const Cross = () => 'no'\n",
  "packages/ui/src/theme.ts" to "export const theme = { color: 'red', size: 2 }\n",

  "packages/core/package.json" to "{\"name\": \"@acme/core\", \"main\": \"lib/index.js\"}\n",
  "packages/core/lib/index.js" to """
    const { round } = require('./math')
    const helpers = require('./helpers')

    function total(items) {
      return round(items.reduce((sum, item) => sum + item.price, 0))
    }

    class Cart {
      constructor(owner) {
        this.owner = owner
        this.items = []
      }

      add(item) {
        this.items.push(item)
        return this
      }

      get size() { return this.items.length }
    }

    Cart.prototype.clear = function () {
      this.items = []
    }

    module.exports = { total, Cart, version: helpers.version, format(value) { return helpers.pad(String(value)) } }
  """.trimIndent() + "\n",
  "packages/core/lib/math.js" to """
    exports.round = function (value) {
      return Math.round(value * 100) / 100
    }

    exports.half = (value) => value / 2
  """.trimIndent() + "\n",
  "packages/core/lib/helpers.js" to """
    function pad(text) {
      return text.padStart(8, ' ')
    }

    const version = '1.0'
    const ratio = 10 / 4 / 2
    const pattern = /ab+c\/[/\]]/gi

    module.exports.pad = pad
    module.exports.version = version
    module.exports.ratio = ratio
  """.trimIndent() + "\n",

  "src/index.ts" to "export * from './model'\nexport { Service } from './service'\n",
  "src/repo.ts" to """
    import type { Order } from './model'

    export interface Repo {
      save(order: Order): Promise<void>
      find(id: string): Order | undefined
    }

    export class MemoryRepo implements Repo {
      private orders = new Map<string, Order>()

      async save(order: Order): Promise<void> {
        this.orders.set(order.id, order)
      }

      find(id: string): Order | undefined {
        return this.orders.get(id)
      }
    }

    export function createRepo(): Repo {
      return new MemoryRepo()
    }
  """.trimIndent() + "\n",
  "src/model/index.ts" to "export * from './order'\nexport { Status as OrderStatus, isOpen, Labels } from './status'\n",
  "src/model/order.ts" to """
    import { Status } from './status'

    export interface Order {
      id: string
      status: Status
      lines: Line[]
    }

    export type Line = { sku: string; qty: number }

    export type Draft = Order

    export function overload(value: string): string
    export function overload(value: number): number
    export function overload(value: any): any {
      return value
    }
  """.trimIndent() + "\n",
  "src/model/status.ts" to """
    export enum Status {
      Open = 'open',
      Paid = 'paid',
    }

    export const isOpen = (status: Status): boolean => status === Status.Open

    export namespace Labels {
      export const prefix = 'status: '
      export function of(status: Status): string {
        return prefix + status
      }
    }
  """.trimIndent() + "\n",
  "src/service.ts" to """
    import { Repo, createRepo } from './repo'
    import type { Order, Draft } from '@app/model'
    import { OrderStatus, isOpen } from './model/index.js'
    import * as model from './model'
    import { total } from '@acme/core'
    import lodash from 'lodash'

    export class Base<T> {
      protected log: string[] = []

      protected note(message: string): void {
        this.log.push(message)
      }
    }

    export class Service<T extends Order> extends Base<T> {
      static instance?: Service<Order>
      private retries = 3

      constructor(private repo: Repo, readonly name = 'main') {
        super()
      }

      place = async (o: T) => {
        await this.repo.save(o)
        this.note(`placed $D{o.id} of $D{this.name}`)
        if (isOpen(o.status) && o.status !== OrderStatus.Paid) {
          this.retries--
        }
        return total(o.lines.map((line) => ({ price: line.qty })))
      }

      draft(d: Draft): string {
        const { id, lines: [first, ...rest] } = d
        const label = model.Labels.of(d.status)
        console.log(lodash.pad(id), first, rest.length)
        return label
      }

      static boot(): Service<Order> {
        const repo = createRepo()
        Service.instance = new Service(repo)
        return Service.instance
      }
    }

    export default function main(): void {
      const service = Service.boot()
      service.draft({} as Draft)
    }
  """.trimIndent() + "\n",
  "src/App.tsx" to """
    import React, { useState } from 'react'
    import { Button, Card, Check, type ButtonProps } from '@acme/ui'
    import { theme } from '@acme/ui/theme'
    import main, { Service } from './service'
    import { overload } from '@app/model'

    type Props = { title: string; onSave: () => void }

    const identity = <T,>(value: T): T => value

    function Title({ title }: { title: string }) {
      return <h1 style={{ color: theme.color }}>{title}</h1>
    }

    export function App(props: Props) {
      const [count, setCount] = useState<number>(0)
      const ratio = count / 2 / identity(1)
      const label = overload(`total $D{count} of $D{ratio > 1 ? `many $D{count}` : 'few'}`)
      return (
        <Card>
          <Title title={label} />
          <Button label="Save" onSave={() => { props.onSave(); setCount(count + 1) }}>
            <Check /> saved {count} times, main is not {'code'} here
          </Button>
          <p onClick={main}>{Service.instance}</p>
        </Card>
      )
    }
  """.trimIndent() + "\n",
  "src/legacy.jsx" to """
    import { Button } from '@acme/ui'
    const core = require('@acme/core')
    const { Cart, total: sum } = require('@acme/core')
    const half = require('../packages/core/lib/math').half

    export function Legacy({ items, onSave }) {
      const cart = new Cart('me')
      cart.add(items[0]).clear()
      const amount = sum(items) + core.total(items) + half(2)
      return <Button label={core.format(amount)} onSave={onSave} />
    }
  """.trimIndent() + "\n",
  "tests/app.test.ts" to """
    import { isOpen, Service, OrderStatus } from '../src'
    import { MemoryRepo } from '../src/repo.js'
    import { tiny } from 'tiny'

    describe('service', () => {
      it('places', async () => {
        const repo = new MemoryRepo()
        const service: Service<any> = new Service(repo)
        await service.place({ id: '1', status: OrderStatus.Open, lines: [] })
        expect(isOpen(OrderStatus.Open)).toBe(true)
        repo.find('1')
        tiny()
      })
    })
  """.trimIndent() + "\n",
  "src/gen.ts" to "// @generated by a tool\nexport const generated = 1\n",
  // N11: what the compiler's module resolution finds that j3 did not: a package's own `imports` (`#…`), a folder with a `package.json`.
  "src/util/strings.ts" to "export function shout(text: string): string { return text.toUpperCase() }\n",
  "src/config.ts" to "export const config = { port: 8080 }\n",
  "src/lib/legacy-pkg/package.json" to "{\"types\": \"./types.d.ts\", \"main\": \"./main.js\"}\n",
  "src/lib/legacy-pkg/types.d.ts" to "export declare function legacyThing(): void\n",
  "src/lib/legacy-pkg/main.js" to "exports.legacyThing = function () {}\n",
  "src/subpaths.ts" to """
    import { shout } from '#util/strings'
    import { config } from '#config'
    import { Button as UiButton } from '#ui'
    import { legacyThing } from './lib/legacy-pkg'
    import { nothing } from '#missing'

    export const loud = shout(String(config.port))
    legacyThing()
    nothing()
    export const button = UiButton
  """.trimIndent() + "\n",
  "node_modules/tiny/package.json" to "{\"name\": \"tiny\", \"main\": \"index.js\"}\n",
  "node_modules/tiny/index.js" to "exports.tiny = function () {}\n",
)
