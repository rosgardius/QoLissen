package io.github.rosgardius.qolissen.downloads

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.grakovne.lissen.content.LissenMediaProvider
import org.grakovne.lissen.content.cache.persistent.ContentCachingManager
import org.grakovne.lissen.domain.ContentCachingTask
import org.grakovne.lissen.domain.DetailedItem
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fetches the queued books ahead of their turn, [MAX_PARALLEL] at a time, so that the tracker knows the size of the
 * queue. A book whose turn comes soon after takes the fetched item instead of asking the server again.
 */
@Singleton
class DownloadPlanner
  @Inject
  constructor(
    private val mediaProvider: LissenMediaProvider,
    private val manager: ContentCachingManager,
    private val tracker: DownloadTracker,
  ) {
    private class Plan(
      val key: String,
      val item: Deferred<Fetched?>,
    )

    private class Fetched(
      val item: DetailedItem,
      val at: Long,
    )

    private val permits = Semaphore(MAX_PARALLEL)
    private val plans = ConcurrentHashMap<String, Plan>()

    fun plan(
      scope: CoroutineScope,
      task: ContentCachingTask,
      key: String,
    ) {
      val item = scope.async { permits.withPermit { fetch(task, key) } }
      plans.put(task.itemId, Plan(key, item))?.item?.cancel()
    }

    /**
     * The item fetched for the book, once, if it is fresh: an older one would carry an outdated listening progress.
     * Null means fetching it again.
     */
    suspend fun take(itemId: String): DetailedItem? {
      val plan = plans.remove(itemId) ?: return null

      val fetched =
        try {
          plan.item.await()
        } catch (error: Exception) {
          // the plan was cancelled or failed; this book still goes on, unless it is cancelled itself
          currentCoroutineContext().ensureActive()
          Timber.d(error, "No item fetched ahead for $itemId")
          null
        }

      return fetched?.takeIf { SystemClock.elapsedRealtime() - it.at <= FRESH_MS }?.item
    }

    fun forget(
      itemId: String,
      key: String,
    ) {
      plans[itemId]?.takeIf { it.key == key }?.let { plan ->
        plans.remove(itemId, plan)
        plan.item.cancel()
      }
    }

    fun clear() {
      plans.values.forEach { it.item.cancel() }
      plans.clear()
    }

    private suspend fun fetch(
      task: ContentCachingTask,
      key: String,
    ): Fetched? =
      mediaProvider
        .fetchBook(task.itemId, task.libraryType)
        .foldAsync(
          onSuccess = { item ->
            tracker.sized(task.itemId, key, item.title, manager.missingBytes(item, task.options, task.currentPosition))
            Fetched(item, SystemClock.elapsedRealtime())
          },
          onFailure = {
            Timber.d("Unable to size ${task.itemId} ahead of its turn: ${it.code}")
            null
          },
        )

    private companion object {
      const val MAX_PARALLEL = 4
      const val FRESH_MS = 5 * 60 * 1000L
    }
  }
