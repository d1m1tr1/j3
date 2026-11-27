package j3.agents

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * Runs an agent test in real time. The agent side runs on real threads and some tests depend on it being slow,
 * so virtual-time `runTest` would make them meaningless. [block] receives a background scope that is cancelled afterwards.
 */
fun agentTest(block: suspend CoroutineScope.(background: CoroutineScope) -> Unit) = runBlocking {
  val background = CoroutineScope(Dispatchers.Default + SupervisorJob())
  try {
    withTimeout(30_000) { block(background) }
  }
  finally {
    background.cancel()
    // What was cut off is waited for, for a while: a git command it ran writes no more into folders the test removes next.
    withContext(NonCancellable) { withTimeoutOrNull(10_000) { background.coroutineContext[Job]?.join() } }
  }
}
