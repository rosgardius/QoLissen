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
import io.github.rosgardius.qolissen.downloads.DownloadControl
import io.github.rosgardius.qolissen.downloads.DownloadLeftovers
import io.github.rosgardius.qolissen.downloads.DownloadLocks
import io.github.rosgardius.qolissen.downloads.DownloadNotices
import io.github.rosgardius.qolissen.downloads.DownloadParallelism
import io.github.rosgardius.qolissen.downloads.DownloadPause
import io.github.rosgardius.qolissen.downloads.DownloadPlanner
import io.github.rosgardius.qolissen.downloads.DownloadPriority
import io.github.rosgardius.qolissen.downloads.DownloadProgress
import io.github.rosgardius.qolissen.downloads.DownloadQueue
import io.github.rosgardius.qolissen.downloads.DownloadResumeJobs
import io.github.rosgardius.qolissen.downloads.DownloadRun
import io.github.rosgardius.qolissen.downloads.DownloadStopped
import io.github.rosgardius.qolissen.downloads.DownloadStops
import io.github.rosgardius.qolissen.downloads.DownloadTracker
import io.github.rosgardius.qolissen.downloads.QueuedDownload
import io.github.rosgardius.qolissen.downloads.StopReason
import io.github.rosgardius.qolissen.downloads.toTask
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.isActive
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

  @Inject
  lateinit var downloadPause: DownloadPause

  @Inject
  lateinit var downloadLocks: DownloadLocks

  @Inject
  lateinit var downloadNotices: DownloadNotices

  @Inject
  lateinit var resumeJobs: DownloadResumeJobs

  @Inject
  lateinit var tracker: DownloadTracker

  @Inject
  lateinit var planner: DownloadPlanner

  @Inject
  lateinit var parallelism: DownloadParallelism

  @Inject
  lateinit var control: DownloadControl

  @Inject
  lateinit var leftovers: DownloadLeftovers

  @Volatile
  private var stopping = false

  // QoLissen: queued books take turns, one at a time; automatic downloads of the playing book take turns of their own
  private val sequentialLock = Mutex()
  private val autoLock = Mutex()

  // QoLissen: queue entries of the books scheduled here, and those to keep because the service was torn down under them
  private val entryKeys = ConcurrentHashMap<String, String>()
  private val keptKeys = ConcurrentHashMap.newKeySet<String>()

  override fun onCreate() {
    super.onCreate()

    // QoLissen: the notification follows the tracker, at most once a second
    lifecycleScope.launch { downloadPause.reason.collect { tracker.paused(it) } }

    // QoLissen: a pause of the user stops the books of the queue; automatic downloads go on
    lifecycleScope.launch { downloadQueue.paused.collect { if (it) pauseUserBooks() } }

    lifecycleScope.launch {
      while (isActive) {
        tracker.tick()
        // QoLissen: how many files go at once follows the total speed
        parallelism.tick(tracker.receivedBytes, downloadPause.reason.value != null)
        delay(TICK_MS)
      }
    }

    lifecycleScope.launch {
      tracker.progress.collect { progress ->
        if (stopping || progress == null || progress.state == DownloadProgress.State.Waiting) return@collect
        downloadNotices.progress(progress)
        delay(TICK_MS)
      }
    }
  }

  override fun onStartCommand(
    intent: Intent?,
    flags: Int,
    startId: Int,
  ): Int {
    // QoLissen: a restart after the process was killed brings no intent, and may still start in the foreground
    val action = intent?.action ?: RESUME_QUEUE_ACTION

    // QoLissen: Continue of the notification, and a new download of the user, end a pause
    val task = intent?.takeIf { action == CACHE_ITEM_ACTION }?.getSerializableExtraCompat<ContentCachingTask>(CACHING_TASK_EXTRA)
    if (action == CONTINUE_QUEUE_ACTION || task?.auto == false) downloadQueue.setPaused(false)

    // QoLissen: a run starts anew when nothing runs
    if (registry.inProgress().not()) {
      tracker.reset()
      parallelism.reset()
    }

    stopping = false
    resumeJobs.cancel()

    when {
      startForegroundWithProgress().not() -> {
        rejectStart(intent)
      }

      action == CACHE_ITEM_ACTION && intent != null -> {
        resumeQueue()
        cacheItem(intent)
      }

      action == RESUME_QUEUE_ACTION || action == CONTINUE_QUEUE_ACTION -> {
        resumeQueue()
        if (registry.inProgress().not()) finish()
      }
    }

    return super.onStartCommand(intent, flags, startId)
  }

  private fun startForegroundWithProgress(): Boolean {
    val notification = downloadNotices.progress(tracker.progress.value)

    return attemptForegroundStart("Unable to promote caching service to foreground, rejecting the start") {
      ServiceCompat.startForeground(
        this,
        NOTIFICATION_ID,
        notification,
        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
      )
    }
  }

  private fun rejectStart(intent: Intent?) {
    val task = intent?.getSerializableExtraCompat<ContentCachingTask>(CACHING_TASK_EXTRA)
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

  // QoLissen: queued books the registry does not know of were left by a process that is gone, or paused
  private fun resumeQueue() {
    val paused = downloadQueue.paused.value

    downloadQueue.entries.value
      .filterNot { registry.isScheduled(it.itemId) }
      .filter { it.auto || paused.not() }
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

    // QoLissen: books of the queue are sized ahead of their turn; automatic downloads count in the speed only
    if (task.auto.not()) {
      tracker.queued(task.itemId, entry.key)
      planner.plan(lifecycleScope, task, entry.key)
    }

    val job =
      lifecycleScope.launch(DownloadPriority(task.auto), start = CoroutineStart.LAZY) {
        when (task.auto) {
          true -> autoLock.withLock { fetchAndCache(task) }
          false -> sequentialLock.withLock { fetchAndCache(task) }
        }
      }

    registry.register(task.itemId, job, task.seriesId)

    // a book paused before is run again under the same entry
    keptKeys.remove(entry.key)

    // a queued sequential task has no progress of its own yet, so the sheet would hide its stop control
    lifecycleScope.launch { cacheProgressBus.emit(task.itemId, CacheState(CacheStatus.Caching)) }

    entryKeys[task.itemId] = entry.key

    job.invokeOnCompletion {
      // a torn down service leaves the book queued for the next run; a finished or cancelled one leaves the queue
      if (keptKeys.contains(entry.key).not()) {
        downloadQueue.remove(entry.key)
      }

      tracker.ended(task.itemId, entry.key)
      planner.forget(task.itemId, entry.key)
      if (task.auto) tracker.autoEnded(task.itemId)
      control.ended(task.itemId)

      if (stopping.not() && registry.inProgress().not()) {
        finish()
      }
    }

    job.start()
  }

  // QoLissen: a lost network or server is waited out and the book tried again, from the bytes already on disk
  private suspend fun fetchAndCache(task: ContentCachingTask) {
    val job = currentCoroutineContext().job

    try {
      val stop = downloadPause.retrying { downloadLocks.holding { attemptCaching(task) } }

      when {
        stop == null -> {
          Unit
        }

        stop.transient || stop.stopsQueue -> {
          stopKeepingQueue(stop)
        }

        else -> {
          registry.markError()
          tracker.failed(task.itemId)
          cacheProgressBus.emit(task.itemId, CacheState(CacheStatus.Error))
        }
      }
    } finally {
      registry.settle(task.itemId, job)
    }
  }

  private suspend fun attemptCaching(task: ContentCachingTask) {
    // QoLissen: the first attempt takes the item the planner fetched; a retry fetches it again, refreshing the login
    planner.take(task.itemId)?.let { return cacheFetchedItem(it, task) }

    mediaProvider
      .fetchBook(task.itemId, task.libraryType)
      .foldAsync(
        onSuccess = { item -> cacheFetchedItem(item, task) },
        onFailure = {
          val reason = DownloadStops.ofApi(it.code, downloadPause.hasNetwork())
          throw DownloadStopped(reason, "Unable to fetch book ${task.itemId} for caching: ${it.code}")
        },
      )
  }

  private suspend fun cacheFetchedItem(
    item: DetailedItem,
    task: ContentCachingTask,
  ) {
    if (task.auto) tracker.autoStarted(item.id, item.title)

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
        if (error is DownloadStopped) throw error

        Timber.e(error, "Caching failed for ${item.id}, emitting error state")
        emit(CacheState(CacheStatus.Error))
      }.collect { progress ->
        registry.updateStatus(item, progress)
        cacheProgressBus.emit(item.id, progress)

        Timber.d("Caching progress updated: $progress")

        when (progress.status) {
          CacheStatus.Completed -> tracker.completed(item.id)
          CacheStatus.Error -> tracker.failed(item.id)
          else -> Unit
        }
      }
  }

  // QoLissen: the books of the user stay queued with their parts; the service finishes when nothing else runs
  private fun pauseUserBooks() {
    val entries = downloadQueue.userEntries().filter { registry.isScheduled(it.itemId) }
    if (entries.isEmpty()) return

    Timber.d("Pausing downloads of ${entries.map { it.itemId }}")
    keptKeys.addAll(entries.map { it.key })
    entries.forEach { registry.cancel(it.itemId) }
    // a book that waited for the network leaves its reason behind; the automatic download sets its own again
    downloadPause.reset()

    lifecycleScope.launch { entries.forEach { cacheProgressBus.emit(it.itemId, CacheState(CacheStatus.Idle)) } }
  }

  override fun onTimeout(
    startId: Int,
    fgsType: Int,
  ) {
    Timber.w("Time limit for the foreground service is exhausted, interrupting caching")
    stopKeepingQueue(null)
  }

  /**
   * QoLissen: stops with the queue kept for the next start: Android's time limit ([reason] null), waiting that gave
   * up, or a failure of the whole queue. After waiting for the server, a job tells when it answers again.
   */
  private fun stopKeepingQueue(reason: StopReason?) {
    if (stopping) return

    Timber.w("Stopping downloads, the queue stays: ${reason ?: "time limit"}")
    stopping = true
    keepScheduledEntries()
    downloadRun.reset()
    downloadPause.reset()
    planner.clear()
    tracker.waiting()

    val interrupted = registry.drainAll()

    stopForeground(STOP_FOREGROUND_REMOVE)
    downloadNotices.stopped(reason)

    if (reason?.transient == true) {
      resumeJobs.schedule(attempt = if (reason == StopReason.NO_NETWORK) 0 else 1)
    }

    lifecycleScope.launch {
      interrupted.forEach { cacheProgressBus.emit(it, CacheState(CacheStatus.Idle)) }
      stopSelf()
    }
  }

  override fun onDestroy() {
    stopping = true
    keepScheduledEntries()
    downloadRun.reset()
    downloadPause.reset()
    planner.clear()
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
    downloadPause.reset()
    planner.clear()
    tracker.reset()
    // QoLissen: what failed or died before a chapter was ready
    leftovers.sweepLater()

    when {
      // QoLissen: the user paused the queue
      downloadQueue.paused.value && downloadQueue.userEntries().isNotEmpty() -> {
        stopForeground(STOP_FOREGROUND_REMOVE)
        downloadNotices.userPaused()
      }

      errored -> {
        // QoLissen: on the download channel of the fork
        downloadNotices.failed()
        stopForeground(STOP_FOREGROUND_DETACH)
      }

      else -> {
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

    // QoLissen: Continue of the user, which also ends a pause
    const val CONTINUE_QUEUE_ACTION = "io.github.rosgardius.qolissen.CONTINUE_DOWNLOAD_QUEUE"

    private const val TICK_MS = 1_000L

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
