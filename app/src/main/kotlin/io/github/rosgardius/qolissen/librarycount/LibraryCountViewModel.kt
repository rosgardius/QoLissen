package io.github.rosgardius.qolissen.librarycount

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.sqlite.db.SimpleSQLiteQuery
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import org.grakovne.lissen.channel.audiobookshelf.common.api.AudioBookshelfRepository
import org.grakovne.lissen.channel.audiobookshelf.common.api.encodeLibraryFilter
import org.grakovne.lissen.channel.common.LibraryFilters
import org.grakovne.lissen.channel.common.OperationResult
import org.grakovne.lissen.content.cache.persistent.api.hideCompletedApplies
import org.grakovne.lissen.content.cache.persistent.api.hideCompletedSql
import org.grakovne.lissen.content.cache.persistent.dao.CachedBookDao
import org.grakovne.lissen.domain.LibraryType
import org.grakovne.lissen.persistence.preferences.LibraryPreferences
import timber.log.Timber
import javax.inject.Inject

/** What the caption's wording depends on besides the count. */
data class CountSettings(
  val libraryType: LibraryType? = null,
  val hideCompleted: Boolean = false,
  val downloadedOnly: Boolean = false,
)

/** Books outside a series, counted when the series list held [total] entries. */
data class StandaloneCount(
  val key: String,
  val total: Int,
  val books: Int,
)

@HiltViewModel
class LibraryCountViewModel
  @Inject
  constructor(
    private val repository: AudioBookshelfRepository,
    private val bookDao: CachedBookDao,
    private val preferences: LibraryPreferences,
  ) : ViewModel() {
    val settings: StateFlow<CountSettings> =
      combine(
        preferences.preferredLibraryTypeFlow,
        preferences.hideCompletedFlow,
        preferences.forceCacheFlow,
      ) { type, hideCompleted, downloadedOnly -> CountSettings(type, hideCompleted, downloadedOnly) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, currentSettings())

    private val _standalone = MutableStateFlow<StandaloneCount?>(null)
    val standalone: StateFlow<StandaloneCount?> = _standalone.asStateFlow()

    /**
     * The series grouping lists series and the books outside a series together, and its total counts
     * both. Online, one listing of the books without a series (one item per page) gives their number;
     * offline, the downloaded books do.
     */
    suspend fun loadStandalone(total: Int) {
      val libraryId = preferences.getPreferredLibrary()?.id ?: return
      val downloadedOnly = preferences.isForceCache()
      val hideCompleted = hideCompletedApplies(preferences.getHideCompleted(), preferences.getPreferredLibraryType())
      val key = "$libraryId/$downloadedOnly/$hideCompleted"

      if (_standalone.value?.let { it.key == key && it.total == total } == true) return

      val books =
        when (downloadedOnly) {
          true -> countDownloaded(libraryId, hideCompleted)
          false -> countOnline(libraryId)
        } ?: return

      _standalone.value = StandaloneCount(key, total, books.coerceIn(0, total))
    }

    private suspend fun countOnline(libraryId: String): Int? =
      when (
        val result =
          repository.fetchLibraryItems(
            libraryId = libraryId,
            pageSize = 1,
            pageNumber = 0,
            sort = "media.metadata.title",
            direction = "0",
            filter = encodeLibraryFilter(LibraryFilters.SERIES, NO_SERIES),
          )
      ) {
        is OperationResult.Success -> {
          result.data.total
        }

        is OperationResult.Error -> {
          Timber.w("Books outside a series not counted: ${result.code}")
          null
        }
      }

    private suspend fun countDownloaded(
      libraryId: String,
      hideCompleted: Boolean,
    ): Int {
      val (join, filter) = hideCompletedSql(hideCompleted, "detailed_books.id")
      val sql = "SELECT COUNT(*) FROM detailed_books $join WHERE libraryId = ? AND seriesId IS NULL $filter"
      return bookDao.countRaw(SimpleSQLiteQuery(sql, arrayOf<Any>(libraryId)))
    }

    private fun currentSettings() =
      CountSettings(
        libraryType = preferences.getPreferredLibraryType(),
        hideCompleted = preferences.getHideCompleted(),
        downloadedOnly = preferences.isForceCache(),
      )

    private companion object {
      const val NO_SERIES = "no-series"
    }
  }
