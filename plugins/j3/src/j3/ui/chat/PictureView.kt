package j3.ui.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import j3.ui.kit.Kit
import j3.ui.kit.KitRadius
import j3.ui.kit.KitSpace
import j3.ui.kit.KitSpace.dp as S
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.markdown.MarkdownBlock
import org.jetbrains.jewel.markdown.extensions.MarkdownBlockRendererExtension
import org.jetbrains.jewel.markdown.extensions.MarkdownRendererExtension
import org.jetbrains.jewel.markdown.rendering.InlineMarkdownRenderer
import org.jetbrains.jewel.markdown.rendering.MarkdownBlockRenderer
import org.jetbrains.jewel.ui.component.Text

/** The picture icon of board `Markdown` and `Viewers`. */
internal val PICTURE_ICON = listOf("M3.5 3h9A1.5 1.5 0 0 1 14 4.5v7A1.5 1.5 0 0 1 12.5 13h-9A1.5 1.5 0 0 1 2 11.5v-7A1.5 1.5 0 0 1 3.5 3Z", "M7.2 6.5a1.2 1.2 0 1 1-2.4 0a1.2 1.2 0 1 1 2.4 0Z", "M14 11l-3.5-3.5L4 13")

/** The highest a picture is drawn in a message; it is never wider than the message. */
const val PICTURE_MAX_HEIGHT = 480

/** Pictures drawn this session, by where they came from, held to 64 MB of pixels: a long thread is scrolled up and down. */
internal val PictureCache: SizedCache<Picture> = SizedCache(64L * 1024 * 1024) { it.width.toLong() * it.height * 4 }

/** The fetches of the app: one at a time per address is enough. */
internal val SharedPictureFetch: PictureFetch by lazy { PictureFetch() }

/** Draws a [PictureBlock]: see [PictureView]. */
@OptIn(ExperimentalJewelApi::class)
internal object PictureRenderer : MarkdownRendererExtension {
  override val blockRenderer: MarkdownBlockRendererExtension = object : MarkdownBlockRendererExtension {
    override fun canRender(block: MarkdownBlock.CustomBlock): Boolean = block is PictureBlock

    @Composable
    override fun RenderCustomBlock(
      block: MarkdownBlock.CustomBlock, blockRenderer: MarkdownBlockRenderer, inlineRenderer: InlineMarkdownRenderer, enabled: Boolean, modifier: Modifier, onUrlClick: (String) -> Unit,
    ) {
      PictureView(block as PictureBlock, modifier)
    }
  }
}

/**
 * A picture of the text (plan 2026-12-01, ruling 1): one of the folder drawn at once, one of the web as the board's
 * card until the user loads it or its host is remembered, anything else as its words.
 */
@Composable
internal fun PictureView(block: PictureBlock, modifier: Modifier = Modifier) {
  // A `<picture>`'s source for the dark theme, in the dark; else its own. Each under the same rules of pictures.
  val dark = org.jetbrains.jewel.foundation.theme.JewelTheme.isDark
  val chosen = if (dark && block.dark != null) block.copy(address = block.dark) else block
  // The size an `<img>` asks is the most it is drawn at.
  val sized = modifier
    .then(chosen.width?.let { Modifier.widthIn(max = it.dp) } ?: Modifier)
    .then(chosen.height?.let { Modifier.heightIn(max = it.dp) } ?: Modifier)
  val side = when (chosen.align) {
    HtmlAlign.CENTER -> Alignment.TopCenter
    HtmlAlign.RIGHT -> Alignment.TopEnd
    else -> null
  }
  if (side == null) PictureOf(chosen, sized)
  else androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth(), contentAlignment = side) { PictureOf(chosen, sized) }
}

@Composable
private fun PictureOf(block: PictureBlock, modifier: Modifier) {
  val place = LocalMarkdownPlace.current
  val source = remember(block.address, place) { pictureSource(block.address, place?.folder, place?.base) }
  when (source) {
    is PictureSource.Local -> LocalPicture(block, source, place!!, modifier)
    is PictureSource.Web -> WebPicture(block, source, place, modifier)
    PictureSource.None -> {
      val path = place?.externalPath(block.address)
      if (path == null) PictureWords(block, modifier)
      else androidx.compose.runtime.key(path) { ExternalPicture(block, path, place, modifier) }
    }
  }
}

/** A chat image outside the project is read only when the user asks to preview this path. */
@Composable
private fun ExternalPicture(block: PictureBlock, path: java.nio.file.Path, place: MarkdownPlace, modifier: Modifier) {
  val scope = rememberCoroutineScope()
  var loading by remember { mutableStateOf(false) }
  var failed by remember { mutableStateOf(false) }
  var picture by remember { mutableStateOf<Picture?>(null) }
  // The size an `<img>` asks is for the picture alone: the path and the buttons always have their room.
  Column(verticalArrangement = Arrangement.spacedBy(S.s1)) {
    val shown = picture
    if (shown != null) Drawn(shown, block.alt, modifier.clickable { place.follow(block.address) })
    else Text(pictureWords(block.alt, block.address), style = Kit.type.bodyStrong)
    Text(path.toString(), style = Kit.type.secondary, color = Kit.colors.inkMuted)
    if (failed) Text(chatWords.getString("picture.failed"), color = Kit.colors.warning)
    Row(horizontalArrangement = Arrangement.spacedBy(S.s2)) {
      if (loading) Text(chatWords.getString("picture.loading"))
      else CardButton(chatWords.getString(if (shown == null) "picture.preview" else "picture.reload")) {
        loading = true
        failed = false
        scope.launch {
          try {
            picture = withContext(Dispatchers.IO) { readExternalPicture(path)?.let(::decodePicture) }
            failed = picture == null
          }
          finally {
            loading = false
          }
        }
      }
      CardButton(chatWords.getString("picture.show")) { place.follow(block.address) }
    }
  }
}

/** A picture shown as its words, in the colour of a link; a click on one of the web opens it in the browser. */
@Composable
private fun PictureWords(block: PictureBlock, modifier: Modifier) {
  val words = pictureWords(block.alt, block.address)
  val web = opensInBrowser(block.address.trim())
  Text(words, color = if (web) Kit.colors.link else Kit.colors.inkMuted, modifier = if (web) modifier.clickable { com.intellij.ide.BrowserUtil.browse(block.address.trim()) } else modifier)
}

/** A picture of the folder: read off the UI thread, drawn at its size within the message and 480 high; a click opens its file. */
@Composable
private fun LocalPicture(block: PictureBlock, source: PictureSource.Local, place: MarkdownPlace, modifier: Modifier) {
  val key = "file:" + place.folder.resolve(source.target.path)
  // Made again for another file: a picture read for the address before is never shown for this one.
  androidx.compose.runtime.key(key) {
    val picture by produceState(PictureCache.get(key)) {
      if (value == null) value = withContext(Dispatchers.IO) {
        try {
          readLocalPicture(place.folder, source.target.path)?.let(::decodePicture)?.also { PictureCache.put(key, it) }
        }
        catch (e: kotlinx.coroutines.CancellationException) {
          throw e
        }
        catch (e: Exception) {
          // A picture that cannot be read is shown as its words.
          null
        }
      }
    }
    val shown = picture
    if (shown == null) PictureWords(block, modifier.clickable { place.open(source.target) })
    else Drawn(shown, block.alt, modifier.clickable { place.open(source.target) })
  }
}

/** A drawn picture: as wide as it is, never wider than its room or higher than [PICTURE_MAX_HEIGHT]; a frame 6 round. */
@Composable
private fun Drawn(picture: Picture, alt: String, modifier: Modifier) {
  val shape = RoundedCornerShape(KitRadius.dp.card)
  Image(
    picture.bitmap, contentDescription = alt.ifEmpty { null }, contentScale = ContentScale.Fit,
    modifier = modifier.widthIn(max = picture.width.dp).heightIn(max = minOf(picture.height, PICTURE_MAX_HEIGHT).dp)
      .clip(shape).border(KitSpace.stroke, Kit.colors.border, shape),
  )
}

/** What the card of a picture of the web says while it is not drawn. */
private sealed interface WebState {
  data object Asking : WebState
  data object Loading : WebState
  data class Failed(val why: String) : WebState
  class Shown(val picture: Picture) : WebState
}

/**
 * A picture of the web: the board's card until the user presses `Load` (that one picture) or `Always from <host>`
 * (remembered for the project, then this one). A host remembered before loads at once. Nothing is fetched otherwise.
 */
@Composable
private fun WebPicture(block: PictureBlock, source: PictureSource.Web, place: MarkdownPlace?, modifier: Modifier) {
  val key = "web:" + source.url
  var state by remember(key) { mutableStateOf<WebState>(PictureCache.get(key)?.let { WebState.Shown(it) } ?: WebState.Asking) }
  val scope = rememberCoroutineScope()
  val project = place?.project
  val remembered by PictureHosts.shared.changes.collectAsState()
  fun load() {
    if (state == WebState.Loading || state is WebState.Shown) return
    state = WebState.Loading
    scope.launch {
      state = when (val got = SharedPictureFetch.fetch(source.url)) {
        is Fetched.Failed -> WebState.Failed(got.why)
        is Fetched.Picture -> withContext(Dispatchers.Default) { decodePicture(got.bytes) }?.let { PictureCache.put(key, it); WebState.Shown(it) } ?: WebState.Failed("it could not be read")
      }
    }
  }
  // A host the user named for the project: loaded at once. The list is read off the UI thread.
  LaunchedEffect(key, project, remembered) {
    if (project == null || state != WebState.Asking) return@LaunchedEffect
    if (withContext(Dispatchers.IO) { source.host in PictureHosts.shared.hosts(project) }) load()
  }
  when (val now = state) {
    is WebState.Shown -> Drawn(now.picture, block.alt, modifier)
    else -> WebCard(block, source, now, onLoad = ::load, onAlways = project?.let { name -> { scope.launch(Dispatchers.IO) { PictureHosts.shared.remember(name, source.host) }; load() } }, modifier)
  }
}

/** The card of board `Markdown`: 360 wide, a dashed frame, the host, what it is, and the two buttons. */
@Composable
private fun WebCard(block: PictureBlock, source: PictureSource.Web, state: WebState, onLoad: () -> Unit, onAlways: (() -> Unit)?, modifier: Modifier) {
  val dim = Kit.colors.inkMuted
  val line = Kit.colors.borderStrong
  Column(
    modifier.width((ChatLook.COLUMN / 2).dp).drawBehind {
      val one = KitSpace.stroke.toPx()
      drawRoundRect(line, Offset(one / 2, one / 2), Size(size.width - one, size.height - one), CornerRadius(KitRadius.dp.card.toPx()), style = Stroke(one, pathEffect = PathEffect.dashPathEffect(floatArrayOf(S.s1.toPx(), S.s0_5.toPx()))))
    }.padding(horizontal = S.s3, vertical = S.s2),
    verticalArrangement = Arrangement.spacedBy(S.s2),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      LineIcon(PICTURE_ICON, dim)
      Spacer(Modifier.width(S.s2))
      Text("Picture from ")
      Text(source.host, fontWeight = FontWeight.Bold)
    }
    val what = block.alt.takeIf { it.isNotBlank() }?.let { "«$it» · " }.orEmpty()
    val said = when (state) {
      WebState.Loading -> "${what}loading…"
      is WebState.Failed -> "${what}not loaded: ${state.why}."
      else -> "${what}not loaded: j3 asks no server for a picture until you say so."
    }
    Text(said, color = dim, style = Kit.type.secondary)
    if (state != WebState.Loading) Row(horizontalArrangement = Arrangement.spacedBy(S.s2)) {
      CardButton("Load", onLoad)
      if (onAlways != null) CardButton("Always from ${source.host}", onAlways)
    }
  }
}

/** A button of the card: its words in a frame 6 round, 10 beside and 2 above them. */
@Composable
private fun CardButton(words: String, onClick: () -> Unit) {
  val shape = RoundedCornerShape(KitRadius.dp.card)
  Text(words, modifier = Modifier.clip(shape).border(KitSpace.stroke, Kit.colors.borderStrong, shape).clickable(onClick = onClick).padding(horizontal = S.s2, vertical = S.s0_5))
}

/** Values by key, most recently used last, held to [maxBytes] by [weight]. A value heavier than all of it is not kept. */
class SizedCache<T>(private val maxBytes: Long, private val weight: (T) -> Long) {
  private val entries = LinkedHashMap<String, T>(16, 0.75f, true)

  /** What is held, by [weight]. */
  var held = 0L
    private set

  @Synchronized
  fun get(key: String): T? = entries[key]

  @Synchronized
  fun put(key: String, value: T) {
    entries.remove(key)?.let { held -= weight(it) }
    val heavy = weight(value)
    if (heavy > maxBytes) return
    entries[key] = value
    held += heavy
    val eldest = entries.entries.iterator()
    while (held > maxBytes && eldest.hasNext()) {
      val entry = eldest.next()
      if (entry.key == key) continue
      held -= weight(entry.value)
      eldest.remove()
    }
  }
}
