package j3.code.css

/** The root of the stylesheet fixture project. */
internal const val CSS_ROOT = "/p/web"

private const val D = "$"

/**
 * The fixture project: path to text, so no test reads the disk. Plain CSS, SCSS with partials, Less, a CSS module,
 * and markup that names the classes: TSX, HTML and a Vue template.
 */
internal val CSS_WEB: Map<String, String> = mapOf(
  "package.json" to "{\"name\": \"web\"}\n",

  "styles/base.css" to """
    :root {
      --brand: #3366ff;
      --gap: 8px;
    }

    .dark {
      --brand: #99bbff;
    }

    @font-face {
      font-family: "Inter";
      src: url("inter.woff2");
    }

    @keyframes spin {
      from { transform: rotate(0deg); }
      to { transform: rotate(360deg); }
    }

    .card {
      padding: var(--gap);
      color: var(--brand);
      font-family: "Inter", sans-serif;
    }

    .card:hover,
    .card.active {
      animation: spin 1s linear infinite;
    }

    #main > .card .title {
      margin: 0;
    }

    @media (max-width: 600px) {
      .card { padding: 0; }
    }

    /* .ghost is not styled here */
  """.trimIndent() + "\n",

  "styles/theme.scss" to """
    @use "sass:math";
    @import "mixins";
    @import "./vars";

    ${D}radius: 4px;

    %panel {
      border-radius: ${D}radius;
    }

    .button {
      @include rounded(${D}radius);
      @extend %panel;
      ${D}local: 2px;
      margin: ${D}local;
      &__icon {
        width: ${D}size;
      }
      &--primary {
        background: var(--brand);
      }
    }
  """.trimIndent() + "\n",

  "styles/_mixins.scss" to "@mixin rounded(${D}r) {\n  border-radius: ${D}r;\n}\n",
  "styles/_vars.scss" to "${D}size: 16px;\n",

  "styles/legacy.less" to """
    @accent: #f60;

    .bordered() {
      border: 1px solid @accent;
    }

    .box {
      .bordered();
      color: @accent;
    }
  """.trimIndent() + "\n",

  "src/Card.module.css" to ".badge {\n  color: red;\n}\n\n.badge-dot {\n  width: 4px;\n}\n",

  "src/App.tsx" to """
    import styles from './Card.module.css'

    export function App() {
      return (
        <div id="main" className="card active">
          <span className={styles.badge}>x</span>
          <i className="button__icon title" />
          <p className="ghost">no style</p>
        </div>
      )
    }
  """.trimIndent() + "\n",

  "public/index.html" to """
    <!doctype html>
    <html>
    <body>
      <main id="main" class="card">
        <button class="button button--primary">Go</button>
      </main>
      <!-- <p class="dark"> -->
      <script>const card = "class='card'"</script>
    </body>
    </html>
  """.trimIndent() + "\n",

  // N13: a component's own `<style>` (scoped in Vue, always in Svelte), bound classes, class helpers and template literals.
  "src/Panel.vue" to """
    <template>
      <div class="panel" :class="{ open: isOpen, 'is-wide': wide }">
        <span :class="['panel-title', big ? 'large' : 'small']">t</span>
        <b class="card">x</b>
      </div>
    </template>
    <script>
    export default { data: () => ({ isOpen: true, wide: false, big: true }) }
    </script>
    <style scoped>
    .panel { padding: 4px; }
    .open { color: red; }
    .panel-title { font-weight: bold; }
    </style>
    <style lang="scss">
    ${D}pad: 2px;
    .is-wide { margin: ${D}pad; }
    .large { font-size: 2em; }
    </style>
  """.trimIndent() + "\n",

  "src/Other.vue" to "<template>\n  <p class=\"panel\">x</p>\n</template>\n",

  "src/Badge.svelte" to "<span class=\"badge-dot\">.</span>\n<style>\n  .badge-dot { width: 4px; }\n</style>\n",

  "src/List.tsx" to """
    import cx from 'classnames'
    import styles from './Card.module.css'

    export function List({ on }: { on: boolean }) {
      return (
        <ul className={cx('card', { active: on })}>
          <li className={`title ${D}{on ? 'dark' : ''}`}>{styles.badgeDot}</li>
          <li className={t('ghost')} />
        </ul>
      )
    }
  """.trimIndent() + "\n",

  "src/Widget.vue" to """
    <template>
      <div class="box">hi</div>
    </template>
    <script>
    export default {}
    </script>
  """.trimIndent() + "\n",
)
