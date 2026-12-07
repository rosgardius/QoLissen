package io.github.rosgardius.qolissen.player

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.grakovne.lissen.R
import org.grakovne.lissen.ui.screens.settings.composable.SettingsToggleItem

/** Which progress lines the player shows under the chapter number. Both off by default, as upstream. */
enum class PlayerProgressLine(
  internal val key: String,
) {
  BOOK("book_progress"),
  SERIES("series_progress"),
}

/** Kept apart from Hilt, as the group screen setting, so that the player's composables can read it in tests too. */
object PlayerProgressSetting {
  private const val PREFS = "qolissen_player"

  private val states = mutableMapOf<PlayerProgressLine, MutableStateFlow<Boolean>>()

  fun enabled(
    context: Context,
    line: PlayerProgressLine,
  ): StateFlow<Boolean> = state(context, line).asStateFlow()

  fun set(
    context: Context,
    line: PlayerProgressLine,
    value: Boolean,
  ) {
    prefs(context).edit { putBoolean(line.key, value) }
    state(context, line).value = value
  }

  private fun state(
    context: Context,
    line: PlayerProgressLine,
  ): MutableStateFlow<Boolean> =
    synchronized(this) {
      states.getOrPut(line) { MutableStateFlow(prefs(context).getBoolean(line.key, false)) }
    }

  private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

@Composable
internal fun playerProgressEnabled(line: PlayerProgressLine): State<Boolean> {
  val context = LocalContext.current
  return PlayerProgressSetting.enabled(context, line).collectAsState()
}

/** The switches in the appearance settings. */
@Composable
fun PlayerProgressSettingsItems() {
  val context = LocalContext.current
  val book by playerProgressEnabled(PlayerProgressLine.BOOK)
  val series by playerProgressEnabled(PlayerProgressLine.SERIES)

  SettingsToggleItem(
    title = stringResource(R.string.qol_player_book_setting_title),
    description = stringResource(R.string.qol_player_book_setting_description),
    initialState = book,
  ) { PlayerProgressSetting.set(context, PlayerProgressLine.BOOK, it) }

  SettingsToggleItem(
    title = stringResource(R.string.qol_player_series_setting_title),
    description = stringResource(R.string.qol_player_series_setting_description),
    initialState = series,
  ) { PlayerProgressSetting.set(context, PlayerProgressLine.SERIES, it) }
}
