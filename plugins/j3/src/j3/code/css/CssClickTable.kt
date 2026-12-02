package j3.code.css

import j3.code.C
import j3.code.Click
import j3.code.E
import j3.code.N
import j3.code.O

private const val D = "$"

internal const val CSS_BASE = "styles/base.css"
internal const val CSS_THEME = "styles/theme.scss"
internal const val CSS_MIXINS = "styles/_mixins.scss"
internal const val CSS_VARS = "styles/_vars.scss"
internal const val CSS_LESS = "styles/legacy.less"
internal const val CSS_MODULE = "src/Card.module.css"
internal const val CSS_APP = "src/App.tsx"
internal const val CSS_HTML = "public/index.html"
internal const val CSS_VUE = "src/Widget.vue"
internal const val CSS_PANEL = "src/Panel.vue"
internal const val CSS_LIST = "src/List.tsx"

/** The click table of CSS over [CSS_WEB]: the test `CssClicksTest` and the dev command `code-css` run it. */
internal val CSS_CLICKS: List<Click> = listOf(
  // styles/base.css: custom properties, keyframes, a font, declarations themselves
  Click(CSS_BASE, "padding: var(--gap)", "--gap", E(CSS_BASE, "--gap: 8px;")),
  Click(CSS_BASE, "color: var(--brand)", "--brand", C(2, CSS_BASE)),
  Click(CSS_BASE, "animation: spin 1s", "spin", E(CSS_BASE, "@keyframes spin")),
  Click(CSS_BASE, "\"Inter\", sans", "Inter", E(CSS_BASE, "font-family: \"Inter\";")),
  Click(CSS_BASE, ".card {\n  padding", "card", E(CSS_BASE, ".card {")),
  Click(CSS_BASE, "#main > .card .title", "main", E(CSS_BASE, "#main > .card .title {")),
  Click(CSS_BASE, "#main > .card .title", "title", E(CSS_BASE, "#main > .card .title {")),
  Click(CSS_BASE, ".dark {", "dark", E(CSS_BASE, ".dark {")),
  Click(CSS_BASE, "--brand: #3366ff", "--brand", E(CSS_BASE, "--brand: #3366ff;")),
  Click(CSS_BASE, "linear infinite", "infinite", N),
  Click(CSS_BASE, "/* .ghost is not", "ghost", N),
  Click(CSS_BASE, "rotate(360deg)", "rotate", N),
  Click(CSS_BASE, ".card:hover", "hover", N),
  Click(CSS_BASE, "src: url(\"inter.woff2\")", "inter", N),
  // styles/theme.scss: variables, a mixin, a placeholder, imports, a block's own variable, `&` names
  Click(CSS_THEME, "border-radius: ${D}radius;", "${D}radius", E(CSS_THEME, "${D}radius: 4px;")),
  Click(CSS_THEME, "@include rounded(${D}radius)", "rounded", E(CSS_MIXINS, "@mixin rounded(")),
  Click(CSS_THEME, "@include rounded(${D}radius)", "${D}radius", E(CSS_THEME, "${D}radius: 4px;")),
  Click(CSS_THEME, "@extend %panel", "%panel", E(CSS_THEME, "%panel {")),
  Click(CSS_THEME, "@extend %panel", "extend", N),
  Click(CSS_THEME, "margin: ${D}local", "${D}local", E(CSS_THEME, "${D}local: 2px;")),
  Click(CSS_THEME, "width: ${D}size", "${D}size", E(CSS_VARS, "${D}size: 16px;")),
  Click(CSS_THEME, "background: var(--brand)", "--brand", C(2, CSS_BASE)),
  Click(CSS_THEME, "@import \"mixins\"", "mixins", E(CSS_MIXINS, "@mixin rounded(", line = 1)),
  Click(CSS_THEME, "@import \"./vars\"", "./vars", E(CSS_VARS, "${D}size: 16px;", line = 1)),
  Click(CSS_THEME, "@use \"sass:math\"", "sass:math", O("sass:math")),
  Click(CSS_THEME, "&__icon {", "icon", E(CSS_THEME, "&__icon {")),
  Click(CSS_THEME, ".button {", "button", E(CSS_THEME, ".button {")),
  Click(CSS_MIXINS, "border-radius: ${D}r", "${D}r", E(CSS_MIXINS, "@mixin rounded(${D}r)")),
  // styles/legacy.less: variables and a mixin
  Click(CSS_LESS, "solid @accent", "@accent", E(CSS_LESS, "@accent: #f60;")),
  Click(CSS_LESS, "color: @accent", "@accent", E(CSS_LESS, "@accent: #f60;")),
  Click(CSS_LESS, ".bordered();", "bordered", E(CSS_LESS, ".bordered() {")),
  Click(CSS_LESS, ".box {", "box", E(CSS_LESS, ".box {")),
  // src/App.tsx: classes and an id in JSX, a CSS module
  Click(CSS_APP, "className=\"card active\"", "card", C(5, CSS_BASE)),
  Click(CSS_APP, "className=\"card active\"", "active", E(CSS_BASE, ".card.active {")),
  Click(CSS_APP, "id=\"main\"", "main", E(CSS_BASE, "#main > .card .title {")),
  Click(CSS_APP, "styles.badge", "badge", E(CSS_MODULE, ".badge {")),
  // A CSS module's import names its file: the click opens it at line 1.
  Click(CSS_APP, "'./Card.module.css'", "Card", E(CSS_MODULE, ".badge {", line = 1)),
  Click(CSS_LIST, "'./Card.module.css'", "./", E(CSS_MODULE, ".badge {", line = 1)),
  Click(CSS_APP, "\"button__icon title\"", "button__icon", E(CSS_THEME, "&__icon {")),
  Click(CSS_APP, "\"button__icon title\"", "title", E(CSS_BASE, "#main > .card .title {")),
  Click(CSS_APP, "className=\"ghost\"", "ghost", N),
  // public/index.html and a Vue template
  Click(CSS_HTML, "id=\"main\"", "main", E(CSS_BASE, "#main > .card .title {")),
  Click(CSS_HTML, "class=\"card\"", "card", C(5, CSS_BASE)),
  Click(CSS_HTML, "\"button button--primary\"", "button", E(CSS_THEME, ".button {")),
  Click(CSS_HTML, "\"button button--primary\"", "button--primary", E(CSS_THEME, "&--primary {")),
  Click(CSS_HTML, "<!-- <p class=\"dark\"> -->", "dark", N),
  Click(CSS_HTML, "const card = ", "card", N),
  Click(CSS_VUE, "class=\"box\"", "box", E(CSS_LESS, ".box {")),
  // N13: a component's own styles, bound classes, class helpers, template literals, a CSS module's camelCase
  Click(CSS_PANEL, "class=\"panel\"", "panel", E(CSS_PANEL, ".panel { padding")),
  Click(CSS_PANEL, "{ open: isOpen", "open", E(CSS_PANEL, ".open {")),
  Click(CSS_PANEL, "'is-wide': wide", "is-wide", E(CSS_PANEL, ".is-wide {")),
  Click(CSS_PANEL, "['panel-title'", "panel-title", E(CSS_PANEL, ".panel-title {")),
  Click(CSS_PANEL, "? 'large'", "large", E(CSS_PANEL, ".large {")),
  Click(CSS_PANEL, ": 'small'", "small", N),
  Click(CSS_PANEL, "{ open: isOpen", "isOpen", N),
  Click(CSS_PANEL, "class=\"card\"", "card", C(5, CSS_BASE)),
  Click(CSS_PANEL, "margin: ${D}pad", "${D}pad", E(CSS_PANEL, "${D}pad: 2px;")),
  Click("src/Other.vue", "class=\"panel\"", "panel", N),
  Click("src/Badge.svelte", "class=\"badge-dot\"", "badge-dot", E("src/Badge.svelte", ".badge-dot {")),
  Click(CSS_LIST, "cx('card'", "card", C(5, CSS_BASE)),
  Click(CSS_LIST, "{ active: on }", "active", E(CSS_BASE, ".card.active {")),
  Click(CSS_LIST, "`title ", "title", E(CSS_BASE, "#main > .card .title {")),
  Click(CSS_LIST, "'dark'", "dark", E(CSS_BASE, ".dark {")),
  Click(CSS_LIST, "t('ghost')", "ghost", N),
  Click(CSS_LIST, "styles.badgeDot", "badgeDot", E(CSS_MODULE, ".badge-dot {")),
)
