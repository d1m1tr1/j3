package j3.ui.windows

import java.util.ResourceBundle

private val words by lazy { ResourceBundle.getBundle("messages.J3BottomWindows") }

internal fun bottomWords(key: String): String = words.getString(key)
