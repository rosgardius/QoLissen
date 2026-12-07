package io.github.rosgardius.qolissen.autoplay

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import org.grakovne.lissen.R
import org.grakovne.lissen.common.sortedBySeriesPosition
import org.grakovne.lissen.content.LissenMediaProvider
import org.grakovne.lissen.domain.DetailedItem
import org.grakovne.lissen.domain.LibraryType
import org.grakovne.lissen.domain.selectFinishedSuggestion
import org.grakovne.lissen.persistence.preferences.LibraryPreferences
import org.grakovne.lissen.ui.navigation.AppNavigationService
import org.grakovne.lissen.ui.navigation.playerRoute
import org.grakovne.lissen.ui.screens.settings.composable.SettingsToggleItem
import timber.log.Timber
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/** Whether the next book of a series starts on its own when a book ends. Off by default, as upstream. */
object SeriesAutoplaySetting {
  private const val PREFS = "qolissen_playback"
  private const val KEY = "series_autoplay"

  @Volatile
  private var state: MutableStateFlow<Boolean>? = null

  fun enabled(context: Context): StateFlow<Boolean> = state(context).asStateFlow()

  fun isEnabled(context: Context): Boolean = state(context).value

  fun set(
    context: Context,
    value: Boolean,
  ) {
    prefs(context).edit { putBoolean(KEY, value) }
    state(context).value = value
  }

  private fun state(context: Context): MutableStateFlow<Boolean> =
    state ?: synchronized(this) {
      state ?: MutableStateFlow(prefs(context).getBoolean(KEY, false)).also { state = it }
    }

  private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** A switch from the book that ended to the next book of its series, numbered so that a screen follows each once. */
data class SeriesAdvance(
  val serial: Int,
  val from: String,
  val to: DetailedItem,
)

/**
 * Picks the book that follows a finished one in its series: the first book the finished-book suggestion would offer.
 * None for a book out of a series, the last book of a series, a podcast, or when the series or the book can't be
 * fetched (offline and not downloaded); then the player shows the suggestion as upstream does.
 */
@Singleton
class SeriesAutoplay
  @Inject
  constructor(
    @ApplicationContext private val context: Context,
    private val mediaChannel: LissenMediaProvider,
    private val libraryPreferences: LibraryPreferences,
  ) {
    fun isEnabled(): Boolean = SeriesAutoplaySetting.isEnabled(context)

    suspend fun nextBook(finished: DetailedItem): DetailedItem? {
      val libraryId = finished.libraryId ?: return null
      val libraryType = finished.libraryType ?: libraryPreferences.getPreferredLibraryType()
      if (libraryType != LibraryType.LIBRARY) return null

      val series = finished.series.firstOrNull { it.name.isNotBlank() } ?: return null
      val seriesId = series.id ?: return null

      val books =
        mediaChannel
          .fetchSeriesItems(libraryId = libraryId, seriesId = seriesId, libraryType = libraryType, includeFinished = true)
          .fold(onSuccess = { it.sortedBySeriesPosition(series.name) }, onFailure = { emptyList() })

      val next =
        selectFinishedSuggestion(finished, books, emptyList(), emptyList())
          ?.candidates
          ?.firstOrNull()
          ?: return null

      return mediaChannel
        .fetchBook(next.id, libraryType)
        .fold(onSuccess = { it }, onFailure = { null })
        .also { Timber.d("Series autoplay after ${finished.id}: ${next.id}, fetched=${it != null}") }
    }

    /** Called by the player once [to] is being prepared in place of [from]. */
    fun advanced(
      from: DetailedItem,
      to: DetailedItem,
    ) {
      _advances.value = SeriesAdvance(serial.incrementAndGet(), from.id, to)
    }

    companion object {
      private val serial = AtomicInteger()
      private val _advances = MutableStateFlow<SeriesAdvance?>(null)

      /** The last switch, for the player screen; kept in memory only. */
      val advances: StateFlow<SeriesAdvance?> = _advances.asStateFlow()
    }
  }

/**
 * Moves the player screen of the book that ended to the book that started after it, in place of it in the back
 * stack. A screen follows only a switch made after it was opened, so that the ended book can be opened again; the
 * last switch it has seen survives the recreation of the activity.
 */
@Composable
fun FollowSeriesAutoplay(
  bookId: String,
  navController: AppNavigationService,
) {
  var seen by rememberSaveable { mutableIntStateOf(SeriesAutoplay.advances.value?.serial ?: 0) }

  LaunchedEffect(bookId) {
    SeriesAutoplay.advances.filterNotNull().collect { advance ->
      if (advance.serial == seen) return@collect
      seen = advance.serial
      if (advance.from != bookId) return@collect

      val next = advance.to
      navController.showInstead(playerRoute(next.id, next.title, next.subtitle))
    }
  }
}

/** The switch in the playback settings. */
@Composable
fun SeriesAutoplaySettingsItem() {
  val context = LocalContext.current
  val checked by SeriesAutoplaySetting.enabled(context).collectAsState()

  SettingsToggleItem(
    title = stringResource(R.string.qol_series_autoplay_title),
    description = stringResource(R.string.qol_series_autoplay_description),
    initialState = checked,
  ) { SeriesAutoplaySetting.set(context, it) }
}
