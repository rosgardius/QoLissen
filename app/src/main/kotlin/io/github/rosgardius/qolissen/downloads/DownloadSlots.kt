package io.github.rosgardius.qolissen.downloads

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Marks the coroutine of a download: files of the automatic download of the playing book take free slots first. */
class DownloadPriority(
  val auto: Boolean,
) : AbstractCoroutineContextElement(Key) {
  companion object Key : CoroutineContext.Key<DownloadPriority>
}

/**
 * The files fetched at once, by every download together. Waiting files get a slot in the order they asked, files of
 * automatic downloads before those of the queue. Lowering [limit] lets the files in flight finish.
 */
@Singleton
class DownloadSlots internal constructor(
  initialLimit: Int,
) {
  @Inject
  constructor() : this(ParallelismRegulator.START)

  private val autoWaiters = ArrayDeque<CompletableDeferred<Unit>>()
  private val queueWaiters = ArrayDeque<CompletableDeferred<Unit>>()
  private var busy = 0

  var limit: Int = initialLimit
    @Synchronized get

    @Synchronized set(value) {
      field = value
      grant()
    }

  /** Every slot is taken: the speed now is the speed of [limit] files. */
  val saturated: Boolean
    @Synchronized get() = busy >= limit

  suspend fun <T> withSlot(block: suspend () -> T): T {
    acquire(currentCoroutineContext()[DownloadPriority]?.auto == true)
    try {
      return block()
    } finally {
      release()
    }
  }

  private suspend fun acquire(auto: Boolean) {
    val waiter = CompletableDeferred<Unit>()

    synchronized(this) {
      if (busy < limit && autoWaiters.isEmpty() && (auto || queueWaiters.isEmpty())) {
        busy++
        return
      }
      (if (auto) autoWaiters else queueWaiters).addLast(waiter)
    }

    try {
      waiter.await()
    } catch (cancelled: CancellationException) {
      synchronized(this) {
        // a slot granted just before the cancellation goes back
        if (!autoWaiters.remove(waiter) && !queueWaiters.remove(waiter)) release()
      }
      throw cancelled
    }
  }

  @Synchronized
  private fun release() {
    busy--
    grant()
  }

  private fun grant() {
    while (busy < limit) {
      val waiter = autoWaiters.removeFirstOrNull() ?: queueWaiters.removeFirstOrNull() ?: return
      busy++
      waiter.complete(Unit)
    }
  }
}
