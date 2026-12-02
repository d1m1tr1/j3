package j3.grammars

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.diagnostic.logger
import org.jetbrains.plugins.textmate.api.TextMateBundleProvider

/**
 * j3's own grammars (Scala, Elixir, Haskell, Svelte and the rest of [GRAMMARS_RESOURCE]) for the TextMate plugin. They
 * come after the grammars the plugin ships, so an extension that both name (`.erb`, `.blade.php`) is coloured by j3's. The plugin
 * reads a bundle from a folder on a disk, so the bundles are unpacked once into the system folder of the app, in a
 * folder named after their index; the folders of older indexes are then removed. Called off the UI thread, when the plugin reads its bundles.
 */
internal class J3GrammarProvider : TextMateBundleProvider {
  override fun getBundles(): List<TextMateBundleProvider.PluginBundle> = unpacked

  private val unpacked: List<TextMateBundleProvider.PluginBundle> by lazy {
    val loader = J3GrammarProvider::class.java.classLoader
    val index = loader.getResourceAsStream(GRAMMARS_INDEX)?.use { it.readAllBytes() } ?: return@lazy emptyList()
    try {
      val files = parseIndex(index.decodeToString())
      val root = PathManager.getSystemDir().resolve("j3-grammars")
      val folder = unpackGrammars(root, index, files) { path ->
        loader.getResourceAsStream("$GRAMMARS_RESOURCE/$path")?.use { it.readAllBytes() }
      }
      if (folder == null) {
        LOG.warn("j3 grammars: a file is missing or not as its index says; none are used")
        emptyList()
      }
      else {
        // The grammars of an older j3 are not read again: their folders go once this one is whole.
        try {
          removeOlderGrammars(root, folder) { old, e -> LOG.warn("j3 grammars: $old not removed", e) }
        }
        catch (e: UnsupportedOperationException) {
          // The grammars that were unpacked are used all the same.
          LOG.warn("j3 grammars: older folders not removed", e)
        }
        catch (e: SecurityException) {
          LOG.warn("j3 grammars: older folders not removed", e)
        }
        bundleNames(files).map { TextMateBundleProvider.PluginBundle("j3 $it", folder.resolve(it)) }
      }
    }
    catch (e: java.io.IOException) {
      LOG.warn("j3 grammars: not unpacked", e)
      emptyList()
    }
    catch (e: IllegalArgumentException) {
      LOG.warn("j3 grammars: the index cannot be read", e)
      emptyList()
    }
  }

  private companion object {
    val LOG = logger<J3GrammarProvider>()
  }
}
