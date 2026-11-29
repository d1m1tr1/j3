package j3.ui.chat

/** Answers a request that was drawn as first asked: for a test that is not about a request that changes under its answer. */
internal fun ChatViewModel.answer(permissionKey: String, choiceId: String?) = answer(permissionKey, choiceId, 0)
