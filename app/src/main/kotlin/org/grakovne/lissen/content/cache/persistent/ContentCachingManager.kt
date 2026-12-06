package org.grakovne.lissen.content.cache.persistent

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.rosgardius.qolissen.covers.CoverImages
import io.github.rosgardius.qolissen.downloads.DownloadPause
import io.github.rosgardius.qolissen.downloads.DownloadQueue
import io.github.rosgardius.qolissen.downloads.DownloadRun
import io.github.rosgardius.qolissen.downloads.DownloadStopped
import io.github.rosgardius.qolissen.downloads.ReadyChapters
import io.github.rosgardius.qolissen.downloads.ResumableDownload
import io.github.rosgardius.qolissen.downloads.StopReason
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import org.grakovne.lissen.channel.common.MediaChannel
import org.grakovne.lissen.content.cache.common.findRelatedFiles
import org.grakovne.lissen.content.cache.persistent.api.CachedBookRepository
import org.grakovne.lissen.content.cache.persistent.api.CachedLibraryRepository
import org.grakovne.lissen.domain.BookFile
import org.grakovne.lissen.domain.CacheStatus
import org.grakovne.lissen.domain.DetailedItem
import org.grakovne.lissen.domain.DownloadOption
import org.grakovne.lissen.domain.PlayingChapter
import timber.log.Timber
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

@Singleton
class ContentCachingManager
  @Inject
  constructor(
    @param:ApplicationContext private val context: Context,
    private val bookRepository: CachedBookRepository,
    private val libraryRepository: CachedLibraryRepository,
    private val properties: OfflineBookStorageProperties,
    private val registry: CachingSessionRegistry,
    private val progress: ContentCachingProgress,
    private val downloadQueue: DownloadQueue,
    private val downloadRun: DownloadRun,
    private val downloadPause: DownloadPause,
  ) {
    fun cacheMediaItem(
      mediaItem: DetailedItem,
      option: DownloadOption,
      channel: MediaChannel,
      currentTotalPosition: Double,
    ) = flow {
      Timber.d("Caching media item ${mediaItem.id}: option=$option, position=${currentTotalPosition.toInt()}s")
      val context = coroutineContext

      val requestedChapters =
        calculateRequestedChapters(
          book = mediaItem,
          option = option,
          currentTotalPosition = currentTotalPosition,
        )

      // compare by id: the cached item is canonical, while the playing one may be reordered with different bounds
      val existingChapterIds =
        bookRepository
          .fetchBook(bookId = mediaItem.id)
          ?.chapters
          ?.filter { it.available }
          ?.map { it.id }
          ?.toSet()
          ?: emptySet()

      val cachingChapters = requestedChapters.filterNot { it.id in existingChapterIds }

      val requestedFiles = findRequestedFiles(mediaItem, cachingChapters)

      if (requestedFiles.isEmpty()) {
        emit(CacheState(CacheStatus.Completed))
        return@flow
      }

      emit(CacheState(CacheStatus.Caching))

      // QoLissen: a chapter is recorded as soon as its files are on disk, so it plays offline before the book is done
      val readyChapters = ReadyChapters(cachingChapters, mediaItem.files)
      var recorded = false

      // QoLissen: files already fetched stay on disk; a lost network or server is retried by the service
      try {
        cacheBookMedia(
          mediaItem.id,
          requestedFiles,
          channel,
          onFileDone = { file ->
            val ready = readyChapters.fileDone(file.id)
            if (ready.isNotEmpty()) {
              recordReadyChapters(mediaItem, ready, channel, first = !recorded)
              recorded = true
            }
          },
        ) { withContext(context) { emit(CacheState(CacheStatus.Caching, it)) } }
      } catch (stopped: DownloadStopped) {
        if (stopped.reason != StopReason.BOOK_FAILED) throw stopped

        Timber.e("Unable to cache media content for ${mediaItem.id}: ${stopped.message}")
        emit(CacheState(CacheStatus.Error))
        return@flow
      }

      if (!recorded) cacheBookCover(mediaItem, channel)
      cacheAuthorImages(mediaItem, channel)
      // the library list is retried with the next book
      cacheLibraries(channel)

      cacheBookInfo(mediaItem, requestedChapters)
      emit(CacheState(CacheStatus.Completed))
    }

    suspend fun dropCache(
      item: DetailedItem,
      chapter: PlayingChapter,
    ) {
      Timber.d("Dropping cache for ${item.id}, chapter=${chapter.id}")
      bookRepository
        .cacheBook(
          book = item,
          fetchedChapters = emptyList(),
          droppedChapters = listOf(chapter),
        )

      findRequestedFiles(item, listOf(chapter))
        .forEach { file ->
          val binaryContent = properties.provideMediaCachePatch(item.id, file.id)

          if (binaryContent.exists()) {
            binaryContent.delete()
          }
        }
    }

    suspend fun dropCache(itemId: String) {
      Timber.d("Dropping full cache for $itemId")
      bookRepository.removeBook(itemId)

      val cachedContent: File = properties.provideBookCache(itemId)

      if (cachedContent.exists()) {
        cachedContent.deleteRecursively()
      }
    }

    suspend fun dropAllCache() {
      Timber.d("Dropping all cache")

      downloadQueue.clear()

      registry
        .cancelAll()
        .forEach { progress.emit(it, CacheState(CacheStatus.Idle)) }

      bookRepository.dropCache()

      withContext(Dispatchers.IO) {
        val storage = properties.provideActiveStorage()

        if (storage.exists() && storage.deleteRecursively().not()) {
          Timber.e("Unable to fully remove media cache at $storage")
        }
      }
    }

    fun hasMetadataCached(mediaItemId: String) = bookRepository.provideCacheState(mediaItemId)

    fun hasMetadataCached(
      mediaItemId: String,
      chapterId: String,
    ) = bookRepository.provideCacheState(mediaItemId, chapterId)

    fun provideCachedChapterIds(mediaItemId: String) = bookRepository.provideCachedChapterIds(mediaItemId)

    private suspend fun cacheBookMedia(
      bookId: String,
      files: List<BookFile>,
      channel: MediaChannel,
      onFileDone: suspend (BookFile) -> Unit,
      onProgress: suspend (Double) -> Unit,
    ) {
      val client =
        channel.provideDownloadClient()
          ?: throw DownloadStopped(StopReason.BOOK_FAILED, "No download client available")

      val download = ResumableDownload(client, downloadPause::hasNetwork, downloadPause::progressed)

      val totalFileSize = files.mapNotNull { it.size }.sum()
      val reportingSizeThreshold = totalFileSize / 100.0
      var fetchedFileSize = 0L
      var lastReportedSize = 0L

      files.forEach { file ->
        val uri = channel.provideFileUri(bookId, file.id)
        val dest = properties.provideMediaCachePatch(bookId, file.id)

        download.fetch(uri.toString(), dest, file.size) { bytes ->
          fetchedFileSize += bytes

          if (totalFileSize > 0 && fetchedFileSize - lastReportedSize >= reportingSizeThreshold) {
            lastReportedSize = fetchedFileSize
            onProgress(fetchedFileSize / totalFileSize.toDouble())
          }
        }

        onFileDone(file)
      }
    }

    /**
     * QoLissen: records [chapters] as available while the book goes on downloading. The cover comes with the first
     * of them, so the book shows up offline with it. The server's progress is written only for a book without local
     * progress: it was fetched when the attempt began and would turn back the position of a book being listened to.
     */
    private suspend fun recordReadyChapters(
      book: DetailedItem,
      chapters: List<PlayingChapter>,
      channel: MediaChannel,
      first: Boolean,
    ) {
      if (first) cacheBookCover(book, channel)

      val keepServerProgress = first && bookRepository.fetchMediaProgress(book.id) == null
      bookRepository.cacheBook(if (keepServerProgress) book else book.copy(progress = null), chapters, emptyList())
    }

    private suspend fun cacheBookCover(
      book: DetailedItem,
      channel: MediaChannel,
    ): CacheState {
      val file = properties.provideBookCoverPath(book.id)

      return withContext(Dispatchers.IO) {
        channel
          .fetchBookCover(book.id, CoverImages.COVER_SIZE)
          .fold(
            onSuccess = { cover ->
              try {
                CoverImages.prepare(cover, file, context)
                cover.delete()
              } catch (ex: Exception) {
                Timber.e("Unable to cache cover for ${book.id} due to: ${ex.message}")
              }
              CacheState(CacheStatus.Completed)
            },
            onFailure = {
              CacheState(CacheStatus.Completed)
            },
          )
      }
    }

    private suspend fun cacheAuthorImages(
      book: DetailedItem,
      channel: MediaChannel,
    ): CacheState =
      withContext(Dispatchers.IO) {
        book.authors.filter { downloadRun.claimAuthor(it.id) }.forEach { author ->
          channel
            .fetchAuthorCover(author.id)
            .fold(
              onSuccess = { image ->
                try {
                  val dest = properties.provideAuthorImagePath(author.name)
                  CoverImages.prepare(image, dest, context)
                  image.delete()
                } catch (ex: Exception) {
                  Timber.e("Unable to cache author image for ${author.name} due to: ${ex.message}")
                }
              },
              onFailure = {
              },
            )
        }

        CacheState(CacheStatus.Completed)
      }

    private suspend fun cacheBookInfo(
      book: DetailedItem,
      fetchedChapters: List<PlayingChapter>,
    ): CacheState =
      bookRepository
        .cacheBook(book, fetchedChapters, emptyList())
        .let { CacheState(CacheStatus.Completed) }

    private suspend fun cacheLibraries(channel: MediaChannel): CacheState {
      if (downloadRun.librariesCached) return CacheState(CacheStatus.Completed)

      return channel
        .fetchLibraries()
        .foldAsync(
          onSuccess = {
            libraryRepository.cacheLibraries(it)
            downloadRun.librariesCached = true
            CacheState(CacheStatus.Completed)
          },
          onFailure = {
            CacheState(CacheStatus.Error)
          },
        )
    }

    private fun findRequestedFiles(
      book: DetailedItem,
      requestedChapters: List<PlayingChapter>,
    ): List<BookFile> =
      requestedChapters
        .flatMap { findRelatedFiles(it, book.files) }
        .distinctBy { it.id }
  }
