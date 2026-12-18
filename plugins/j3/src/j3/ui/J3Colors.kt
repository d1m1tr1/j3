package j3.ui

/** One colour of j3 in both themes, as `0xRRGGBB`. */
data class Shade(val light: Int, val dark: Int) {
  /** The shade of the theme, opaque, as `0xAARRGGBB`. */
  fun argb(dark: Boolean): Long = 0xFF000000L or (if (dark) this.dark else light).toLong()
}
