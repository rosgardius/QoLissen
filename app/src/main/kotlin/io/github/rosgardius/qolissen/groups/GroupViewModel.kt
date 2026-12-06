package io.github.rosgardius.qolissen.groups

import android.content.Context
import android.content.Intent
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.grakovne.lissen.channel.common.OperationResult
import org.grakovne.lissen.common.LibraryGrouping
import org.grakovne.lissen.common.seriesSequence
import org.grakovne.lissen.common.sortedBySeriesPosition
import org.grakovne.lissen.content.LissenMediaProvider
import org.grakovne.lissen.content.cache.persistent.CachingSessionRegistry
import org.grakovne.lissen.content.cache.persistent.ContentCachingService
import org.grakovne.lissen.content.cache.persistent.LocalCacheRepository
import org.grakovne.lissen.domain.AllItemsDownloadOption
import org.grakovne.lissen.domain.Book
import org.grakovne.lissen.domain.ContentCachingTask
import org.grakovne.lissen.domain.LibraryEntry
import org.grakovne.lissen.domain.LibraryType
import org.grakovne.lissen.domain.PlaylistItem
import org.grakovne.lissen.persistence.preferences.LibraryPreferences
import timber.log.Timber
import java.io.Serializable
import javax.inject.Inject

sealed interface GroupItem {
  val book: Book

  /** [sequence] is the number shown before a book of a series. */
  data class BookItem(
    override val book: Book,
    val sequence: String? = null,
  ) : GroupItem

  data class EpisodeItem(
    override val book: Book,
    val episodeId: String,
    val title: String,
  ) : GroupItem
}

/** Sums over the group's books; only made when every book is known. */
data class GroupTotals(
  val duration: Double,
  val remaining: Double,
  val finished: Int,
  val books: Int,
)

data class GroupState(
  val loading: Boolean = true,
  val failed: Boolean = false,
  val items: List<GroupItem> = emptyList(),
  val facts: Map<String, BookFacts> = emptyMap(),
) {
  val totals: GroupTotals?
    get() {
      if (items.isEmpty() || items.any { it !is GroupItem.BookItem }) return null
      val all = items.map { facts[it.book.id] ?: return null }
      return GroupTotals(
        duration = all.sumOf { it.duration },
        remaining = all.sumOf { it.remaining },
        finished = all.count { it.finished },
        books = all.size,
      )
    }
}

sealed interface DownloadOutcome {
  data class Queued(
    val books: Int,
  ) : DownloadOutcome

  data object NothingToDo : DownloadOutcome

  data object Failed : DownloadOutcome
}

@HiltViewModel
class GroupViewModel
  @Inject
  constructor(
    savedStateHandle: SavedStateHandle,
    @param:ApplicationContext private val context: Context,
    private val mediaProvider: LissenMediaProvider,
    private val preferences: LibraryPreferences,
    private val factsSource: GroupFactsSource,
    private val localCache: LocalCacheRepository,
    private val cachingRegistry: CachingSessionRegistry,
  ) : ViewModel() {
    val ref: GroupRef? = savedStateHandle.groupRef()

    private val _state = MutableStateFlow(GroupState())
    val state: StateFlow<GroupState> = _state.asStateFlow()

    private val _downloads = MutableSharedFlow<DownloadOutcome>(extraBufferCapacity = 1)
    val downloads: SharedFlow<DownloadOutcome> = _downloads.asSharedFlow()

    private var refreshJob: Job? = null

    /** Fetches the books and their progress again: called whenever the screen is shown. */
    fun refresh() {
      val ref = ref ?: return
      if (refreshJob?.isActive == true) return

      refreshJob =
        viewModelScope.launch {
          val libraryId = preferences.getPreferredLibrary()?.id
          val items = libraryId?.let { fetchItems(ref, it) }

          when (items) {
            null -> {
              _state.update { it.copy(loading = false, failed = it.items.isEmpty()) }
              return@launch
            }

            else -> {
              _state.update { it.copy(loading = false, failed = false, items = items) }
            }
          }

          val bookIds = items.filterIsInstance<GroupItem.BookItem>().map { it.book.id }
          val facts =
            runCatching { factsSource.load(ref, libraryId, bookIds) }.getOrElse {
              Timber.w(it, "Group facts failed")
              emptyMap()
            }
          _state.update { it.copy(facts = facts) }
        }
    }

    fun offline(): Boolean = preferences.isForceCache()

    /** Downloads the unfinished books of the series in full, in series order, one at a time (as the player does). */
    fun downloadSeries() {
      val ref = ref?.takeIf { it.kind == GroupKind.SERIES } ?: return
      val current = _state.value
      val bookIds = current.items.map { it.book.id }.distinct()

      Timber.d("User action: cache series ${ref.id} from its screen")

      viewModelScope.launch {
        val finished =
          localCache.fetchFinishedBookIds(bookIds) +
            current.facts.filterValues { it.finished }.keys

        val queued =
          bookIds
            .filterNot { it in finished }
            .filterNot { cachingRegistry.isScheduled(it) }

        if (queued.isEmpty()) {
          _downloads.emit(DownloadOutcome.NothingToDo)
          return@launch
        }

        val started =
          queued.all { bookId ->
            enqueue(
              ContentCachingTask(
                itemId = bookId,
                options = AllItemsDownloadOption,
                currentPosition = 0.0,
                libraryType = LibraryType.LIBRARY,
                sequential = true,
                seriesId = ref.id,
                title =
                  current.items
                    .firstOrNull { it.book.id == bookId }
                    ?.book
                    ?.title,
              ),
            )
          }

        _downloads.emit(if (started) DownloadOutcome.Queued(queued.size) else DownloadOutcome.Failed)
      }
    }

    private fun enqueue(task: ContentCachingTask): Boolean {
      val intent =
        Intent(context, ContentCachingService::class.java).apply {
          action = ContentCachingService.CACHE_ITEM_ACTION
          putExtra(ContentCachingService.CACHING_TASK_EXTRA, task as Serializable)
        }

      return ContentCachingService.requestStart(context, intent)
    }

    private suspend fun fetchItems(
      ref: GroupRef,
      libraryId: String,
    ): List<GroupItem>? {
      val books: OperationResult<List<Book>> =
        when (ref.kind) {
          GroupKind.SERIES -> mediaProvider.fetchSeriesItems(libraryId = libraryId, seriesId = ref.id)
          GroupKind.AUTHOR -> mediaProvider.fetchAuthorBooks(libraryId = libraryId, authorId = ref.id)
          GroupKind.GENRE -> mediaProvider.fetchGenreBooks(libraryId = libraryId, genre = ref.title)
          GroupKind.NARRATOR -> mediaProvider.fetchNarratorBooks(libraryId = libraryId, narrator = ref.title)
          GroupKind.PLAYLIST -> return fetchPlaylist(ref, libraryId)
        }

      return books.fold(
        onSuccess = { list ->
          when (ref.kind) {
            GroupKind.SERIES -> {
              list.sortedBySeriesPosition(ref.title).mapIndexed { index, book ->
                GroupItem.BookItem(book, book.seriesSequence(ref.title) ?: "${index + 1}")
              }
            }

            else -> {
              list.map { GroupItem.BookItem(it) }
            }
          }
        },
        onFailure = { null },
      )
    }

    private suspend fun fetchPlaylist(
      ref: GroupRef,
      libraryId: String,
    ): List<GroupItem>? {
      var page = 0
      var seen = 0

      while (page < MAX_PLAYLIST_PAGES) {
        val result =
          mediaProvider.fetchLibrary(
            libraryId = libraryId,
            pageSize = PLAYLIST_PAGE_SIZE,
            pageNumber = page,
            grouping = LibraryGrouping.PLAYLIST,
            libraryType = preferences.getPreferredLibraryType(),
          )

        val paged =
          when (result) {
            is OperationResult.Success -> result.data
            is OperationResult.Error -> return null
          }

        paged.items
          .filterIsInstance<LibraryEntry.PlaylistEntry>()
          .firstOrNull { it.id == ref.id }
          ?.let { playlist ->
            return playlist.items.map { item ->
              when (item) {
                is PlaylistItem.BookItem -> GroupItem.BookItem(item.book)
                is PlaylistItem.EpisodeItem -> GroupItem.EpisodeItem(item.book, item.episodeId, item.title)
              }
            }
          }

        seen += paged.items.size
        if (paged.items.isEmpty() || seen >= paged.totalItems) return emptyList()
        page++
      }

      return emptyList()
    }

    private companion object {
      const val PLAYLIST_PAGE_SIZE = 50
      const val MAX_PLAYLIST_PAGES = 20
    }
  }
