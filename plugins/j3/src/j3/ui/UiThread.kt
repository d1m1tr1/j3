package j3.ui

/**
 * Does [block] on the UI thread. When this is that thread ([onUi]) it is done at once. Otherwise it goes whole to
 * [later], which hands it to that thread: nothing of the UI thread comes between the steps of [block].
 */
internal fun onUi(onUi: Boolean, later: (() -> Unit) -> Unit, block: () -> Unit) {
  if (onUi) block() else later(block)
}
