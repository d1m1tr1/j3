package j3.ui.web

import java.text.MessageFormat
import java.util.ResourceBundle

private val browserWords by lazy { ResourceBundle.getBundle("messages.J3Browser") }

/** The text [key] of the browser, with [args]. An apostrophe is written twice in a text that has parts. */
internal fun browserWord(key: String, vararg args: Any): String =
  if (args.isEmpty()) browserWords.getString(key) else MessageFormat.format(browserWords.getString(key), *args)
