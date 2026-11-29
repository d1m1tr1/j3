package j3.ui.chat

/** Waits until the view model has read its thread for the first time ([ChatState.loading] is over). */
fun ChatViewModel.loaded(): ChatViewModel {
  val end = System.currentTimeMillis() + 10_000
  while (state.value.loading) {
    check(System.currentTimeMillis() < end) { "The view model did not read its thread." }
    Thread.sleep(5)
  }
  return this
}
