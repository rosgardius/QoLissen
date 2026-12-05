package io.github.rosgardius.qolissen.groups

import org.grakovne.lissen.channel.audiobookshelf.common.api.AudioBookshelfRepository
import org.grakovne.lissen.channel.audiobookshelf.common.api.encodeLibraryFilter
import org.grakovne.lissen.channel.audiobookshelf.library.model.LibraryItem
import org.grakovne.lissen.channel.audiobookshelf.library.model.LibraryItemsResponse
import org.grakovne.lissen.channel.common.LibraryFilters
import org.grakovne.lissen.channel.common.OperationResult
import org.grakovne.lissen.content.cache.persistent.LocalCacheRepository
import org.grakovne.lissen.domain.DetailedItem
import org.grakovne.lissen.domain.MediaProgress
import org.grakovne.lissen.persistence.preferences.LibraryPreferences
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/** Length and listening state of one book, in seconds. */
data class BookFacts(
  val duration: Double,
  val position: Double,
  val finished: Boolean,
) {
  val remaining: Double
    get() = if (finished) 0.0 else (duration - position).coerceIn(0.0, duration)

  val started: Boolean
    get() = finished || position > 0.0
}

/**
 * Durations and progress of a group's books. Online, the durations come from the same listings the
 * library fetches (ETag-revalidated, one request per page, not one per book) and the progress from the
 * user's state; the progress kept on the device wins when it is newer. Offline, everything comes from
 * the downloaded books.
 */
@Singleton
class GroupFactsSource
  @Inject
  constructor(
    private val repository: AudioBookshelfRepository,
    private val localCache: LocalCacheRepository,
    private val preferences: LibraryPreferences,
  ) {
    suspend fun load(
      ref: GroupRef,
      libraryId: String,
      bookIds: List<String>,
    ): Map<String, BookFacts> {
      if (bookIds.isEmpty()) return emptyMap()

      if (preferences.isForceCache()) {
        return bookIds.mapNotNull { id -> localFacts(id)?.let { id to it } }.toMap()
      }

      val durations = remoteDurations(ref, libraryId, bookIds)
      val remoteProgress =
        repository
          .fetchUserInfoResponse()
          .fold(onSuccess = { it.mediaProgress.orEmpty() }, onFailure = { emptyList() })
          .filter { it.episodeId == null }
          .associateBy { it.libraryItemId }

      return bookIds
        .mapNotNull { id ->
          val remote = remoteProgress[id]
          val local = localCache.fetchPlayingItemProgress(id)

          val duration =
            durations[id]
              ?: remote?.takeIf { it.progress > 0.0 }?.let { it.currentTime / it.progress }
              ?: localCache.fetchBook(id)?.duration()
              ?: return@mapNotNull null

          val progress =
            listOfNotNull(
              remote?.let { MediaProgress(it.currentTime, it.isFinished, it.lastUpdate) },
              local,
            ).maxByOrNull { it.lastUpdate }

          id to BookFacts(duration = duration, position = progress?.currentTime ?: 0.0, finished = progress?.isFinished ?: false)
        }.toMap()
    }

    private suspend fun localFacts(bookId: String): BookFacts? {
      val book = localCache.fetchBook(bookId) ?: return null
      val progress =
        listOfNotNull(book.progress, localCache.fetchPlayingItemProgress(bookId))
          .maxByOrNull { it.lastUpdate }

      return BookFacts(
        duration = book.duration(),
        position = progress?.currentTime ?: 0.0,
        finished = progress?.isFinished ?: false,
      )
    }

    private suspend fun remoteDurations(
      ref: GroupRef,
      libraryId: String,
      bookIds: List<String>,
    ): Map<String, Double> {
      val items: List<LibraryItem> =
        when (ref.kind) {
          GroupKind.SERIES -> {
            pages { page -> repository.fetchSeriesItems(libraryId, ref.id, SERIES_PAGE_SIZE, page) }
          }

          GroupKind.AUTHOR -> {
            repository.fetchAuthorItems(ref.id).fold(onSuccess = { it.libraryItems }, onFailure = { emptyList() })
          }

          GroupKind.GENRE -> {
            pages { page -> listing(libraryId, page, encodeLibraryFilter(LibraryFilters.GENRES, ref.title)) }
          }

          GroupKind.NARRATOR -> {
            pages { page -> listing(libraryId, page, encodeLibraryFilter(LibraryFilters.NARRATORS, ref.title)) }
          }

          GroupKind.PLAYLIST -> {
            bookIds.chunked(BATCH_SIZE).flatMap { chunk ->
              repository.fetchLibraryItemsBatch(chunk).fold(onSuccess = { it.libraryItems }, onFailure = { emptyList() })
            }
          }
        }

      return items
        .mapNotNull { item ->
          item.media.duration
            ?.takeIf { it > 0.0 }
            ?.let { item.id to it }
        }.toMap()
    }

    private suspend fun listing(
      libraryId: String,
      page: Int,
      filter: String,
    ) = repository.fetchLibraryItems(
      libraryId = libraryId,
      pageSize = LISTING_PAGE_SIZE,
      pageNumber = page,
      sort = "media.metadata.title",
      direction = "0",
      filter = filter,
    )

    private suspend fun pages(fetch: suspend (Int) -> OperationResult<LibraryItemsResponse>): List<LibraryItem> {
      val items = mutableListOf<LibraryItem>()
      var page = 0

      while (page < MAX_PAGES) {
        val response =
          when (val result = fetch(page)) {
            is OperationResult.Success -> {
              result.data
            }

            is OperationResult.Error -> {
              Timber.w("Group durations: page $page failed with ${result.code}")
              break
            }
          }

        items += response.results
        if (response.results.isEmpty() || items.size >= response.total) break
        page++
      }

      return items
    }

    private companion object {
      const val SERIES_PAGE_SIZE = 20 // as the library asks, so the pages are revalidated, not fetched again
      const val LISTING_PAGE_SIZE = 100
      const val BATCH_SIZE = 50
      const val MAX_PAGES = 50
    }
  }

private fun DetailedItem.duration(): Double =
  files
    .sumOf { it.duration }
    .takeIf { it > 0.0 }
    ?: chapters.sumOf { it.duration }
