package org.grakovne.lissen.content.cache.persistent

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import io.github.rosgardius.qolissen.downloads.DownloadQueue
import io.github.rosgardius.qolissen.downloads.DownloadRun
import io.github.rosgardius.qolissen.downloads.QueuedDownload
import io.github.rosgardius.qolissen.downloads.toTask
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.grakovne.lissen.content.LissenMediaProvider
import org.grakovne.lissen.content.cache.persistent.ContentCachingNotificationService.Companion.NOTIFICATION_ID
import org.grakovne.lissen.domain.CacheStatus
import org.grakovne.lissen.domain.ContentCachingTask
import org.grakovne.lissen.domain.DetailedItem
import timber.log.Timber
import java.io.Serializable
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

@AndroidEntryPoint
class ContentCachingService : LifecycleService() {
  @Inject
  lateinit var contentCachingManager: ContentCachingManager

  @Inject
  lateinit var mediaProvider: LissenMediaProvider

  @Inject
  lateinit var cacheProgressBus: ContentCachingProgress

  @Inject
  lateinit var notificationService: ContentCachingNotificationService

  @Inject
  lateinit var registry: CachingSessionRegistry

  @Inject
  lateinit var downloadQueue: DownloadQueue

  @Inject
  lateinit var downloadRun: DownloadRun

  @Volatile
  private var stopping = false

  // QoLissen: queued books take turns, one at a time; automatic downloads of the playing book take turns of their own
  private val sequentialLock = Mutex()
  private val autoLock = Mutex()

  // QoLissen: queue entries of the books scheduled here, and those to keep because the service was torn down under them
  private val entryKeys = ConcurrentHashMap<String, String>()
  private val keptKeys = ConcurrentHashMap.newKeySet<String>()

  override fun onStartCommand(
    intent: Intent?,
    flags: Int,
    startId: Int,
  ): Int {
    val action = intent?.action ?: return START_NOT_STICKY

    stopping = false

    when {
      startForegroundWithProgress().not() -> {
        rejectStart(intent)
      }

      action == CACHE_ITEM_ACTION -> {
        resumeQueue()
        cacheItem(intent)
      }

      action == RESUME_QUEUE_ACTION -> {
        resumeQueue()
        if (registry.inProgress().not()) finish()
      }
    }

    return super.onStartCommand(intent, flags, startId)
  }

  private fun startForegroundWithProgress(): Boolean {
    val notification = notificationService.updateCachingNotification(registry.notificationItems())

    return attemptForegroundStart("Unable to promote caching service to foreground, rejecting the start") {
      ServiceCompat.startForeground(
        this,
        NOTIFICATION_ID,
        notification,
        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
      )
    }
  }

  private fun rejectStart(intent: Intent) {
    val task = intent.getSerializableExtraCompat<ContentCachingTask>(CACHING_TASK_EXTRA)
    abortCaching(rejectedItemId = task?.itemId)
  }

  private fun abortCaching(rejectedItemId: String? = null) {
    stopping = true
    keepScheduledEntries()

    val interrupted = (registry.drainAll() + listOfNotNull(rejectedItemId)).distinct()

    lifecycleScope.launch {
      interrupted.forEach { cacheProgressBus.emit(it, CacheState(CacheStatus.Error)) }

      if (stopping) {
        finish(errored = interrupted.isNotEmpty())
      }
    }
  }

  private fun cacheItem(intent: Intent) {
    val task = intent.getSerializableExtraCompat<ContentCachingTask>(CACHING_TASK_EXTRA)

    if (task == null) {
      Timber.w("Received caching intent without a task, stopping")

      if (registry.inProgress().not()) {
        finish()
      }
      return
    }

    val entry = downloadQueue.put(task)

    if (entry == null) {
      Timber.d("Skipping automatic caching of ${task.itemId}: the book is already queued")

      if (registry.inProgress().not()) {
        finish()
      }
      return
    }

    schedule(task, entry)
  }

  // QoLissen: queued books the registry does not know of were left by a process that is gone
  private fun resumeQueue() {
    downloadQueue.entries.value
      .filterNot { registry.isScheduled(it.itemId) }
      .forEach { entry ->
        when (val task = entry.toTask()) {
          null -> downloadQueue.remove(entry.key)
          else -> schedule(task, entry)
        }
      }
  }

  private fun schedule(
    task: ContentCachingTask,
    entry: QueuedDownload,
  ) {
    Timber.d("Starting caching for ${task.itemId}: option=${task.options}")

    val job =
      lifecycleScope.launch(start = CoroutineStart.LAZY) {
        when (task.auto) {
          true -> autoLock.withLock { fetchAndCache(task) }
          false -> sequentialLock.withLock { fetchAndCache(task) }
        }
      }

    registry.register(task.itemId, job, task.seriesId)

    // a queued sequential task has no progress of its own yet, so the sheet would hide its stop control
    lifecycleScope.launch { cacheProgressBus.emit(task.itemId, CacheState(CacheStatus.Caching)) }

    entryKeys[task.itemId] = entry.key

    job.invokeOnCompletion {
      // a torn down service leaves the book queued for the next run; a finished or cancelled one leaves the queue
      if (keptKeys.contains(entry.key).not()) {
        downloadQueue.remove(entry.key)
      }

      if (stopping.not() && registry.inProgress().not()) {
        finish()
      }
    }

    job.start()
  }

  private suspend fun fetchAndCache(task: ContentCachingTask) {
    mediaProvider
      .fetchBook(task.itemId, task.libraryType)
      .foldAsync(
        onSuccess = { item -> cacheFetchedItem(item, task) },
        onFailure = {
          Timber.e("Unable to fetch book ${task.itemId} for caching: ${it.code}")
          registry.markError()
          registry.settle(task.itemId, currentCoroutineContext().job)
          cacheProgressBus.emit(task.itemId, CacheState(CacheStatus.Error))
        },
      )
  }

  private suspend fun cacheFetchedItem(
    item: DetailedItem,
    task: ContentCachingTask,
  ) {
    val executor =
      ContentCachingExecutor(
        item = item,
        options = task.options,
        position = task.currentPosition,
        contentCachingManager = contentCachingManager,
      )

    executor
      .run(mediaProvider.provideChannelFor(item.libraryType))
      .catch { error ->
        Timber.e(error, "Caching failed for ${item.id}, emitting error state")
        emit(CacheState(CacheStatus.Error))
      }.onCompletion {
        registry.settle(item.id, currentCoroutineContext().job)
      }.collect { progress ->
        registry.updateStatus(item, progress)
        cacheProgressBus.emit(item.id, progress)

        Timber.d("Caching progress updated: $progress")

        if (registry.inProgress()) {
          notificationService.updateCachingNotification(registry.notificationItems())
        }
      }
  }

  override fun onTimeout(
    startId: Int,
    fgsType: Int,
  ) {
    Timber.w("Time limit for the foreground service is exhausted, interrupting caching")
    abortCaching()
  }

  override fun onDestroy() {
    stopping = true
    keepScheduledEntries()
    downloadRun.reset()
    val leftovers = registry.drainAll()

    if (leftovers.isNotEmpty()) {
      Timber.w("Caching service destroyed with unfinished sessions: $leftovers")
    }

    super.onDestroy()
  }

  // a book the user cancelled is no longer scheduled, though its coroutine may still be winding down
  private fun keepScheduledEntries() {
    entryKeys
      .filterKeys { registry.isScheduled(it) }
      .values
      .let { keptKeys.addAll(it) }
  }

  private fun finish(errored: Boolean = registry.hasErrors()) {
    downloadRun.reset()

    when (errored) {
      true -> {
        notificationService.updateErrorNotification()
        stopForeground(STOP_FOREGROUND_DETACH)
      }

      false -> {
        stopForeground(STOP_FOREGROUND_REMOVE)
        notificationService.cancel()
      }
    }

    stopSelf()
    Timber.d("All tasks finished, stopping foreground service")
  }

  companion object {
    const val CACHE_ITEM_ACTION = "org.grakovne.lissen.CACHE_ITEM_ACTION"

    const val CACHING_TASK_EXTRA = "CACHING_TASK_EXTRA"

    const val RESUME_QUEUE_ACTION = "io.github.rosgardius.qolissen.RESUME_DOWNLOAD_QUEUE"

    fun requestStart(
      context: Context,
      intent: Intent,
    ): Boolean =
      attemptForegroundStart("Unable to start caching service: foreground start not allowed") {
        context.startForegroundService(intent)
      }

    private inline fun attemptForegroundStart(
      deniedMessage: String,
      block: () -> Unit,
    ): Boolean =
      try {
        block()
        true
      } catch (ex: Exception) {
        when {
          deniedForegroundStart(ex) -> {
            Timber.w(ex, deniedMessage)
            false
          }

          else -> {
            throw ex
          }
        }
      }

    private fun deniedForegroundStart(ex: Exception): Boolean =
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && ex is ForegroundServiceStartNotAllowedException
  }
}

@Suppress("DEPRECATION")
private inline fun <reified T : Serializable> Intent.getSerializableExtraCompat(key: String): T? =
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
    getSerializableExtra(key, T::class.java)
  } else {
    getSerializableExtra(key) as? T
  }
