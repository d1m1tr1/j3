package j3.ui.files

import com.intellij.icons.AllIcons
import com.intellij.openapi.util.IconLoader
import com.intellij.ui.JBColor
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import j3.ui.J3Palette
import j3.ui.Shade
import java.awt.Component
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.util.concurrent.ConcurrentHashMap
import javax.swing.Icon

/** The picture of a type of file. */
sealed interface FilePicture {
  /** A file of `expui/fileTypes`, without its ending. */
  data class Ship(val name: String) : FilePicture

  /** Letters in a colour, for a type that the icon set has no picture of. */
  data class Letters(val text: String, val shade: Shade) : FilePicture
}

/** The pictures of whole names, in small letters. */
private val BY_NAME = mapOf(
  "dockerfile" to "docker", "containerfile" to "docker", ".dockerignore" to "ignored", ".gitignore" to "ignored", ".gitattributes" to "config",
  "makefile" to "shell", "gnumakefile" to "shell", "jenkinsfile" to "jenkins", ".editorconfig" to "editorConfig",
  "build" to "bazel", "build.bazel" to "bazel", "workspace" to "bazel", "workspace.bazel" to "bazel", "module.bazel" to "bazel",
  "license" to "text", "licence" to "text", "copying" to "text", "notice" to "text", "readme" to "text", "authors" to "text",
)

/** The pictures of endings, in small letters. */
private val BY_ENDING = mapOf(
  "md" to "markdown", "markdown" to "markdown", "json" to "json", "jsonc" to "json", "json5" to "json", "yml" to "yaml", "yaml" to "yaml",
  "png" to "image", "jpg" to "image", "jpeg" to "image", "gif" to "image", "webp" to "image", "bmp" to "image", "ico" to "image", "svg" to "image",
  "txt" to "text", "text" to "text", "log" to "text", "sh" to "shell", "bash" to "shell", "zsh" to "shell", "fish" to "shell", "sql" to "sql",
  "ts" to "typeScript", "tsx" to "typeScript", "mts" to "typeScript", "cts" to "typeScript",
  "js" to "javaScript", "jsx" to "javaScript", "mjs" to "javaScript", "cjs" to "javaScript",
  "css" to "css", "scss" to "css", "sass" to "css", "less" to "css", "html" to "html", "htm" to "html", "xhtml" to "xhtml", "xml" to "xml", "xsd" to "xsd",
  "toml" to "toml", "csv" to "csv", "tsv" to "csv", "java" to "java", "c" to "c", "h" to "h", "cpp" to "cpp", "cc" to "cpp", "cxx" to "cpp", "hpp" to "h",
  "cs" to "Csharp", "swift" to "swiftLang", "groovy" to "groovy", "gradle" to "gradle", "graphql" to "graphql", "gql" to "graphql",
  "pl" to "perl", "pm" to "perl", "properties" to "properties", "tf" to "terraform", "tfvars" to "terraform", "ipynb" to "jupyter", "vue" to "vue",
  "zip" to "archive", "jar" to "archive", "tar" to "archive", "gz" to "archive", "tgz" to "archive", "7z" to "archive", "rar" to "archive",
  "bz2" to "archive", "xz" to "archive", "ttf" to "font", "otf" to "font", "woff" to "font", "woff2" to "font", "patch" to "patch", "diff" to "patch",
  "http" to "http", "rest" to "http", "rst" to "rst", "bzl" to "bazel", "bazel" to "bazel", "ini" to "config", "cfg" to "config", "conf" to "config",
  "dockerfile" to "docker",
)

/** The letters of the types that the icon set has no picture of. */
private val LETTERS = mapOf(
  "go" to FilePicture.Letters("GO", J3Palette.goLetters),
  "kt" to FilePicture.Letters("K", J3Palette.kotlinLetters), "kts" to FilePicture.Letters("K", J3Palette.kotlinLetters),
  "py" to FilePicture.Letters("PY", J3Palette.pythonLetters), "pyi" to FilePicture.Letters("PY", J3Palette.pythonLetters),
  "rs" to FilePicture.Letters("RS", J3Palette.rustLetters), "rb" to FilePicture.Letters("RB", J3Palette.rubyLetters),
  "php" to FilePicture.Letters("PHP", J3Palette.phpLetters),
)

/** Every picture of the icon set that [filePicture] can give. */
internal val SHIPPED_PICTURES: Set<String> = (BY_NAME.values + BY_ENDING.values + "anyType").toSet()

/** The picture of the file called [name]: by its whole name first, then by its longest ending. Capitals do not count. */
fun filePicture(name: String): FilePicture {
  val small = name.lowercase()
  BY_NAME[small]?.let { return FilePicture.Ship(it) }
  if (small.startsWith("dockerfile.")) return FilePicture.Ship("docker")
  // A name that only starts with a dot has no ending: `.env`.
  var dot = small.indexOf('.', 1)
  while (dot in 1 until small.length - 1) {
    val ending = small.substring(dot + 1)
    LETTERS[ending]?.let { return it }
    BY_ENDING[ending]?.let { return FilePicture.Ship(it) }
    dot = small.indexOf('.', dot + 1)
  }
  return FilePicture.Ship("anyType")
}

/** The icons of [filePicture], 16 by 16. */
internal object FilePictures {
  private val icons = ConcurrentHashMap<FilePicture, Icon>()

  /** The plain folder of the icon set. */
  val folder: Icon by lazy { IconLoader.getIcon("expui/nodes/folder.svg", AllIcons::class.java.classLoader) }

  fun of(name: String): Icon = icons.computeIfAbsent(filePicture(name)) { picture ->
    when (picture) {
      is FilePicture.Ship -> IconLoader.getIcon("expui/fileTypes/${picture.name}.svg", AllIcons::class.java.classLoader)
      is FilePicture.Letters -> LettersIcon(picture)
    }
  }
}

/** Letters in their colour, bold, in a square of 16: 13 px for one letter, 10 px for more. */
internal class LettersIcon(private val picture: FilePicture.Letters) : Icon {
  private val ink = JBColor(picture.shade.light, picture.shade.dark)

  override fun getIconWidth(): Int = JBUI.scale(16)

  override fun getIconHeight(): Int = JBUI.scale(16)

  override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
    val g2 = g.create() as Graphics2D
    try {
      g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
      var font = JBFont.label().deriveFont(Font.BOLD, JBUI.scale(if (picture.text.length > 1) 10 else 13).toFloat())
      // Three letters can be wider than the square: the letters shrink until they fit in it.
      while (g2.getFontMetrics(font).stringWidth(picture.text) > iconWidth && font.size2D > 6f) font = font.deriveFont(font.size2D - 0.5f)
      g2.font = font
      g2.color = ink
      val metrics = g2.fontMetrics
      val width = metrics.stringWidth(picture.text)
      g2.drawString(picture.text, x + (iconWidth - width) / 2, y + (iconHeight - metrics.height) / 2 + metrics.ascent)
    }
    finally {
      g2.dispose()
    }
  }

  override fun equals(other: Any?): Boolean = other is LettersIcon && other.picture == picture

  override fun hashCode(): Int = picture.hashCode()

  override fun toString(): String = "LettersIcon(${picture.text})"
}

/** The picture of [name] in words, for a dev run: the name of the icon, or the letters. */
fun pictureSaid(name: String): String = when (val picture = filePicture(name)) {
  is FilePicture.Ship -> picture.name
  is FilePicture.Letters -> picture.text
}
