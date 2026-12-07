package io.github.rosgardius.qolissen.downloads

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.grakovne.lissen.content.cache.common.toFileKey
import org.grakovne.lissen.content.cache.persistent.LocalCacheStorage
import org.grakovne.lissen.content.cache.persistent.OfflineBookStorageProperties
import timber.log.Timber
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Deletes the folders of books that neither the cache nor the queue knows: a book that failed before a chapter of it
 * was ready, files left by a process that died before a cancel cleaned up. They are invisible on the downloads screen.
 *
 * A download passes [beforeWriting] once its entry is in the queue: a sweep that runs then has seen the entry, one that
 * started earlier ends first.
 */
@Singleton
class DownloadLeftovers internal constructor(
  private val storage: () -> File,
  private val cachedIds: suspend () -> Set<String>,
  private val queue: DownloadQueue,
) {
  @Inject
  constructor(
    properties: OfflineBookStorageProperties,
    database: LocalCacheStorage,
    queue: DownloadQueue,
  ) : this(properties::provideActiveStorage, { database.bookIds() }, queue)

  private val lock = Mutex()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  /** When nothing downloads: the run is over or the last book was cancelled. */
  fun sweepLater() {
    scope.launch { sweep() }
  }

  suspend fun beforeWriting() = lock.withLock {}

  internal suspend fun sweep() =
    lock.withLock {
      try {
        val known = (cachedIds() + queue.entries.value.map { it.itemId }).mapTo(HashSet()) { it.toFileKey() }

        leftovers(storage(), known).forEach { folder ->
          Timber.d("Deleting the leftovers of a download: ${folder.name}")
          folder.deleteRecursively()
        }
      } catch (error: Exception) {
        Timber.w(error, "Unable to sweep download leftovers")
      }
    }

  companion object {
    private val BOOK_FOLDER = Regex("[0-9a-f]{64}")

    /** Folders of books, named by the key of their id, that are not [known]; other files and folders stay. */
    internal fun leftovers(
      root: File,
      known: Set<String>,
    ): List<File> =
      root
        .listFiles { file -> file.isDirectory && BOOK_FOLDER.matches(file.name) && file.name !in known }
        ?.toList()
        .orEmpty()

    private fun LocalCacheStorage.bookIds(): Set<String> =
      query("SELECT id FROM detailed_books", null).use { cursor ->
        buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
      }
  }
}
