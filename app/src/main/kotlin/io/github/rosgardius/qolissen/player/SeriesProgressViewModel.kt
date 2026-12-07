package io.github.rosgardius.qolissen.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rosgardius.qolissen.groups.GroupFactsSource
import io.github.rosgardius.qolissen.groups.GroupKind
import io.github.rosgardius.qolissen.groups.GroupRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.grakovne.lissen.common.sortedBySeriesPosition
import org.grakovne.lissen.content.LissenMediaProvider
import org.grakovne.lissen.domain.DetailedItem
import org.grakovne.lissen.domain.downloadableSeries
import org.grakovne.lissen.persistence.preferences.LibraryPreferences
import timber.log.Timber
import javax.inject.Inject

/**
 * The series of the playing book for the player's series line: its books in series order and, when the
 * times are shown, their durations and progress, fetched as the group screen fetches them.
 */
@HiltViewModel
class SeriesProgressViewModel
  @Inject
  constructor(
    private val mediaProvider: LissenMediaProvider,
    private val preferences: LibraryPreferences,
    private val factsSource: GroupFactsSource,
  ) : ViewModel() {
    private val _state = MutableStateFlow<SeriesProgress?>(null)
    val state: StateFlow<SeriesProgress?> = _state.asStateFlow()

    private var loadJob: Job? = null
    private var loading: Pair<String, Boolean>? = null

    /** Fetches the series of [book] again, with the facts of its books when [withFacts]: called whenever the player shows a book. */
    fun refresh(
      book: DetailedItem?,
      withFacts: Boolean,
    ) {
      val series = book?.downloadableSeries()
      val seriesId = series?.id

      if (book == null || series == null || seriesId == null) {
        loadJob?.cancel()
        loading = null
        _state.value = null
        return
      }

      if (loadJob?.isActive == true && loading == book.id to withFacts) return

      val ref = GroupRef(GroupKind.SERIES, seriesId, series.name, book.author?.takeIf { it.isNotBlank() })
      if (_state.value?.ref != ref) _state.value = SeriesProgress(ref)

      loadJob?.cancel()
      loading = book.id to withFacts
      loadJob =
        viewModelScope.launch {
          try {
            load(book, ref, withFacts)
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            Timber.w(e, "Series progress failed")
          }
        }
    }

    private suspend fun load(
      book: DetailedItem,
      ref: GroupRef,
      withFacts: Boolean,
    ) {
      val libraryId = book.libraryId ?: preferences.getPreferredLibrary()?.id ?: return

      val books =
        mediaProvider
          .fetchSeriesItems(libraryId = libraryId, seriesId = ref.id, includeFinished = true)
          .fold(onSuccess = { it }, onFailure = { null })
          ?: return

      val bookIds =
        books
          .sortedBySeriesPosition(ref.title)
          .map { it.id }
          .distinct()
      _state.update { if (it?.ref == ref) it.copy(bookIds = bookIds) else it }
      if (!withFacts) return

      val facts = factsSource.load(ref, libraryId, bookIds.filter { it != book.id })
      _state.update { if (it?.ref == ref) it.copy(facts = facts) else it }
    }
  }
