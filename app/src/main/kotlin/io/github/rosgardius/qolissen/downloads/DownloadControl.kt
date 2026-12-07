package io.github.rosgardius.qolissen.downloads

import android.content.Context
import android.content.Intent
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.grakovne.lissen.content.cache.persistent.CacheState
import org.grakovne.lissen.content.cache.persistent.CachingSessionRegistry
import org.grakovne.lissen.content.cache.persistent.ContentCachingManager
import org.grakovne.lissen.content.cache.persistent.ContentCachingProgress
import org.grakovne.lissen.content.cache.persistent.ContentCachingService
import org.grakovne.lissen.content.cache.persistent.OfflineBookStorageProperties
import org.grakovne.lissen.domain.AllItemsDownloadOption
import org.grakovne.lissen.domain.CacheStatus
import org.grakovne.lissen.domain.ContentCachingTask
import org.grakovne.lissen.domain.LibraryType
import timber.log.Timber
import java.io.File
import java.io.Serializable
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the user does to the queue as a whole or to one book of it: pause, continue, cancel. Called on the main thread,
 * as the registry is. A pause keeps the parts of files for later; a cancel deletes them, the chapters already on disk
 * stay.
 */
@Singleton
class DownloadControl
  @Inject
  constructor(
    @param:ApplicationContext private val context: Context,
    private val queue: DownloadQueue,
    private val registry: CachingSessionRegistry,
    private val progressBus: ContentCachingProgress,
    private val storage: OfflineBookStorageProperties,
    private val notices: DownloadNotices,
    private val tracker: DownloadTracker,
    private val resumeJobs: DownloadResumeJobs,
    private val leftovers: DownloadLeftovers,
    private val manager: ContentCachingManager,
  ) {
    private val endings = mutableMapOf<String, CompletableDeferred<Unit>>()

    /** Where the parts of files are deleted. */
    internal var io: CoroutineDispatcher = Dispatchers.IO

    /** The running service stops the books of the user itself (it follows [DownloadQueue.paused]). */
    fun pause() {
      Timber.d("User action: pause downloads")
      queue.setPaused(true)
      resumeJobs.cancel()

      if (registry.inProgress().not() && queue.userEntries().isNotEmpty()) {
        tracker.reset()
        notices.userPaused()
      }
    }

    /** False when Android did not let the service start: the queue goes on when the app comes to the foreground. */
    fun resume(): Boolean {
      Timber.d("User action: continue downloads")
      queue.setPaused(false)

      val intent =
        Intent(context, ContentCachingService::class.java).apply {
          action = ContentCachingService.RESUME_QUEUE_ACTION
        }

      return ContentCachingService.requestStart(context, intent)
    }

    /** The whole book: a book partly on the device fetches only the chapters it misses. False when Android refused. */
    fun download(
      itemId: String,
      title: String,
      libraryType: LibraryType?,
    ): Boolean {
      Timber.d("User action: download $itemId whole")

      return start(
        ContentCachingTask(
          itemId = itemId,
          options = AllItemsDownloadOption,
          currentPosition = 0.0,
          libraryType = libraryType,
          title = title,
        ),
      )
    }

    /** False when Android refused to start the service. */
    fun start(task: ContentCachingTask): Boolean {
      val intent =
        Intent(context, ContentCachingService::class.java).apply {
          action = ContentCachingService.CACHE_ITEM_ACTION
          putExtra(ContentCachingService.CACHING_TASK_EXTRA, task as Serializable)
        }

      return ContentCachingService.requestStart(context, intent)
    }

    /** A queued book is cancelled first: its files are written until its download winds down. */
    suspend fun delete(itemId: String) {
      Timber.d("User action: delete the download of $itemId")
      if (queue.contains(itemId)) cancel(itemId)
      manager.dropCache(itemId)
    }

    suspend fun cancel(itemId: String) = cancel(listOf(itemId))

    /**
     * The book and, when it was queued as part of a series, the rest of the series: as the registry of the running
     * service groups them, and as the queue does when the service does not run.
     */
    suspend fun cancelGroupOf(itemId: String): List<String> {
      val seriesId =
        queue.entries.value
          .find { it.itemId == itemId }
          ?.seriesId
      val queued =
        listOf(itemId) +
          queue.entries.value
            .filter { seriesId != null && it.seriesId == seriesId }
            .map { it.itemId }
      val waits = watchEndings(queued)
      val targets = (queued + registry.cancelGroupOf(itemId)).distinct()

      finishCancel(targets, waits)
      return targets
    }

    suspend fun cancelAll() {
      Timber.d("User action: cancel all downloads")
      queue.setPaused(false)
      cancel(queue.userEntries().map { it.itemId })
    }

    /** The job of [itemId] in the service is over. */
    fun ended(itemId: String) {
      endings.remove(itemId)?.complete(Unit)
    }

    private suspend fun cancel(itemIds: List<String>) {
      if (itemIds.isEmpty()) return
      finishCancel(itemIds, watchEndings(itemIds))
    }

    // before the jobs are cancelled: a cancelled one is no longer scheduled
    private fun watchEndings(itemIds: List<String>): Map<String, CompletableDeferred<Unit>> =
      itemIds
        .distinct()
        .filter { registry.isScheduled(it) }
        .associateWith { id -> CompletableDeferred<Unit>().also { endings[id] = it } }

    private suspend fun finishCancel(
      itemIds: List<String>,
      waits: Map<String, CompletableDeferred<Unit>>,
    ) {
      Timber.d("User action: cancel downloads of $itemIds")

      itemIds.forEach { registry.cancel(it) }
      queue.removeItems(itemIds)
      itemIds.forEach { progressBus.emit(it, CacheState(CacheStatus.Idle)) }

      // the files are written until the job winds down
      if (withTimeoutOrNull(JOB_END_TIMEOUT_MS) { waits.values.awaitAll() } == null) {
        Timber.w("Cancelled downloads did not end in time: ${waits.keys}")
      }
      waits.keys.forEach { endings.remove(it) }

      withContext(io) { itemIds.forEach { dropParts(storage.provideBookCache(it)) } }

      if (registry.inProgress().not() && queue.userEntries().isEmpty()) {
        queue.setPaused(false)
        resumeJobs.cancel()
        tracker.reset()
        notices.cancel()
        leftovers.sweepLater()
      }
    }

    companion object {
      private const val JOB_END_TIMEOUT_MS = 10_000L

      /** Parts of files and their ETags; complete files stay. */
      internal fun dropParts(bookDir: File) {
        bookDir
          .listFiles { file -> file.name.endsWith(".part") || file.name.endsWith(".etag") }
          ?.forEach { it.delete() }
      }
    }
  }
