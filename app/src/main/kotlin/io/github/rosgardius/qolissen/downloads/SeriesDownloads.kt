package io.github.rosgardius.qolissen.downloads

import org.grakovne.lissen.common.sortedBySeriesPosition
import org.grakovne.lissen.content.LissenMediaProvider
import org.grakovne.lissen.content.cache.persistent.CachingSessionRegistry
import org.grakovne.lissen.content.cache.persistent.LocalCacheRepository
import org.grakovne.lissen.domain.AllItemsDownloadOption
import org.grakovne.lissen.domain.ContentCachingTask
import org.grakovne.lissen.domain.LibraryType
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/** The whole series, as the player's sheet and the series screen download it. */
@Singleton
class SeriesDownloads
  @Inject
  constructor(
    private val mediaProvider: LissenMediaProvider,
    private val localCache: LocalCacheRepository,
    private val registry: CachingSessionRegistry,
    private val control: DownloadControl,
  ) {
    sealed interface Outcome {
      data class Queued(
        val books: Int,
      ) : Outcome

      /** The books are finished or already downloading. */
      data object NothingToDo : Outcome

      data object Failed : Outcome
    }

    /** The unfinished books of the series, whole, in series order, one at a time. */
    suspend fun download(
      libraryId: String,
      seriesId: String,
      seriesName: String,
    ): Outcome {
      Timber.d("User action: cache series $seriesId")

      val books =
        mediaProvider
          .fetchSeriesItems(libraryId = libraryId, seriesId = seriesId, libraryType = LibraryType.LIBRARY)
          .fold(onSuccess = { it }, onFailure = { null })
          ?.takeIf { it.isNotEmpty() }
          ?: return Outcome.Failed

      val ordered = books.sortedBySeriesPosition(seriesName).map { it.id }.distinct()
      val titles = books.associate { it.id to it.title }
      val finished = localCache.fetchFinishedBookIds(ordered)
      val queued = ordered.filterNot { it in finished }.filterNot { registry.isScheduled(it) }

      if (queued.isEmpty()) return Outcome.NothingToDo

      val started =
        queued.all { bookId ->
          control.start(
            ContentCachingTask(
              itemId = bookId,
              options = AllItemsDownloadOption,
              currentPosition = 0.0,
              libraryType = LibraryType.LIBRARY,
              sequential = true,
              seriesId = seriesId,
              title = titles[bookId],
            ),
          )
        }

      return if (started) Outcome.Queued(queued.size) else Outcome.Failed
    }
  }
