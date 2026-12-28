package io.github.rosgardius.qolissen.finished

import io.github.rosgardius.qolissen.recent.closeBook
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.grakovne.lissen.channel.audiobookshelf.common.api.AudioBookShelfApiService
import org.grakovne.lissen.channel.audiobookshelf.common.api.AudioBookshelfRepository
import org.grakovne.lissen.channel.audiobookshelf.common.model.MediaProgressUpdateRequest
import org.grakovne.lissen.channel.audiobookshelf.common.model.playback.FinishedProgressRequest
import org.grakovne.lissen.channel.common.OperationResult
import org.grakovne.lissen.content.LissenMediaProvider
import org.grakovne.lissen.content.cache.persistent.api.CachedBookRepository
import org.grakovne.lissen.content.cache.persistent.dao.CachedBookDao
import org.grakovne.lissen.content.cache.persistent.dao.CachedFinishedMarkDao
import org.grakovne.lissen.content.cache.persistent.entity.MediaProgressEntity
import org.grakovne.lissen.domain.LibraryType
import org.grakovne.lissen.domain.MediaProgress
import org.grakovne.lissen.playback.MediaRepository
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Marks books as finished on the server and on the device, as the ABS web client does. The position stays: a book opened
 * again goes on from it, and listening makes it unfinished.
 */
@Singleton
class FinishedMarks
  @Inject
  constructor(
    private val api: AudioBookShelfApiService,
    private val repository: AudioBookshelfRepository,
    private val mediaProvider: LissenMediaProvider,
    private val cachedBooks: CachedBookRepository,
    private val books: CachedBookDao,
    private val ownMarks: CachedFinishedMarkDao,
    private val player: MediaRepository,
  ) {
    sealed interface Outcome {
      data class Marked(
        val books: Int,
      ) : Outcome

      /** Every book is finished already. */
      data object NothingToDo : Outcome

      /** The server could not be asked or did not mark them; the device keeps its progress then. */
      data object Failed : Outcome
    }

    private val _marked = MutableSharedFlow<Set<String>>(extraBufferCapacity = MARKED_BUFFER)

    /** The books just marked, for the screens that show their progress. */
    val marked: SharedFlow<Set<String>> = _marked.asSharedFlow()

    private val _leftRecent = MutableStateFlow<Set<String>>(emptySet())

    /** Marked books whose cards "Continue listening" may still show: the list drops them when it is shown. */
    val leftRecent: StateFlow<Set<String>> = _leftRecent.asStateFlow()

    fun onRecentDropped(itemIds: Set<String>) = _leftRecent.update { it - itemIds }

    /** [fromCard]: asked on its card of "Continue listening", which leaves the list by itself. */
    suspend fun markBook(
      itemId: String,
      fromCard: Boolean = false,
    ): Outcome = mark(listOf(itemId), fromCard)

    suspend fun markSeries(
      libraryId: String,
      seriesId: String,
    ): Outcome {
      val ids =
        mediaProvider
          .fetchSeriesItems(libraryId = libraryId, seriesId = seriesId, libraryType = LibraryType.LIBRARY, includeFinished = true)
          .fold(onSuccess = { series -> series.map { it.id }.distinct() }, onFailure = { emptyList() })

      return if (ids.isEmpty()) Outcome.Failed else mark(ids)
    }

    // to the end once begun: the row that asked may leave the screen
    private suspend fun mark(
      itemIds: List<String>,
      fromCard: Boolean = false,
    ): Outcome =
      withContext(NonCancellable) {
        val remote =
          repository
            .fetchUserInfoResponse()
            .fold(onSuccess = { it.mediaProgress.orEmpty() }, onFailure = { null })
            ?.filter { it.episodeId == null }
            ?.associate { it.libraryItemId to MediaProgress(it.currentTime, it.isFinished, it.lastUpdate) }
            ?: return@withContext Outcome.Failed

        // its next report would make the book unfinished again
        player.closeBook(itemIds)

        val local = itemIds.mapNotNull { id -> cachedBooks.fetchMediaProgress(id)?.let { id to it } }.toMap()
        val positions = unfinishedPositions(itemIds, remote, local)

        if (positions.isNotEmpty()) {
          if (ownMarks.withoutMarks(positions.keys) { send(positions.keys) }.not()) return@withContext Outcome.Failed

          val now = System.currentTimeMillis()
          positions.forEach { (id, position) -> books.upsertMediaProgress(MediaProgressEntity(id, position, true, now)) }
        }

        Timber.d("Marked ${positions.size} of ${itemIds.size} book(s) as finished")

        val ids = itemIds.toSet()
        if (fromCard.not()) _leftRecent.update { it + ids }
        _marked.emit(ids)

        if (positions.isEmpty()) Outcome.NothingToDo else Outcome.Marked(positions.size)
      }

    // the batch answers 200 even when a book was refused, so one book goes on its own
    private suspend fun send(itemIds: Set<String>): Boolean {
      val sent =
        when (val single = itemIds.singleOrNull()) {
          null -> api.makeRequest { client -> client.markLibraryItemsFinished(itemIds.map { FinishedProgressRequest(it) }) }
          else -> api.makeRequest { it.updateLibraryItemProgress(single, MediaProgressUpdateRequest(isFinished = true)) }
        }

      return sent is OperationResult.Success
    }

    private companion object {
      const val MARKED_BUFFER = 8
    }
  }

/** The books of [itemIds] not finished yet by their newest progress, with their positions. */
internal fun unfinishedPositions(
  itemIds: List<String>,
  remote: Map<String, MediaProgress>,
  local: Map<String, MediaProgress>,
): Map<String, Double> =
  itemIds
    .associateWith { id -> listOfNotNull(remote[id], local[id]).maxByOrNull { it.lastUpdate } }
    .filterValues { it?.isFinished != true }
    .mapValues { (_, progress) -> progress?.currentTime ?: 0.0 }
