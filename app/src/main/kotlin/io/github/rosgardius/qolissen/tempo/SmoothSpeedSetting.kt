package io.github.rosgardius.qolissen.tempo

import android.content.Context
import android.os.Handler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.edit
import androidx.media3.common.Player
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.grakovne.lissen.R
import org.grakovne.lissen.ui.screens.settings.composable.SettingsToggleItem
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Whether the playback speed is changed by the fork's [TempoEngine] instead of Media3's Sonic. Off by default, as
 * upstream. Read by the audio sink on the playback thread.
 */
object SmoothSpeedSetting {
  private const val PREFS = "qolissen_playback"
  private const val KEY = "smooth_speed"

  @Volatile
  private var state: MutableStateFlow<Boolean>? = null

  private val listeners = CopyOnWriteArrayList<(Boolean) -> Unit>()

  fun enabled(context: Context): StateFlow<Boolean> = state(context).asStateFlow()

  fun isEnabled(context: Context): Boolean = state(context).value

  fun set(
    context: Context,
    value: Boolean,
  ) {
    prefs(context).edit { putBoolean(KEY, value) }
    val state = state(context)
    if (state.value == value) return
    state.value = value
    listeners.forEach { it(value) }
  }

  internal fun addListener(listener: (Boolean) -> Unit) {
    listeners += listener
  }

  private fun state(context: Context): MutableStateFlow<Boolean> =
    state ?: synchronized(this) {
      state ?: MutableStateFlow(prefs(context).getBoolean(KEY, false)).also { state = it }
    }

  private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/**
 * Applies a switch of the setting to what is playing now: the sink takes the processing anew only after a seek or a
 * change of speed, so the player seeks to where it is.
 */
fun followSmoothSpeed(player: Player) {
  val handler = Handler(player.applicationLooper)
  SmoothSpeedSetting.addListener {
    handler.post {
      if (player.currentMediaItem != null && player.playbackParameters.speed != 1f) {
        player.seekTo(player.currentMediaItemIndex, player.currentPosition)
      }
    }
  }
}

/** The switch in the playback settings. */
@Composable
fun SmoothSpeedSettingsItem() {
  val context = LocalContext.current
  val checked by SmoothSpeedSetting.enabled(context).collectAsState()

  SettingsToggleItem(
    title = stringResource(R.string.qol_smooth_speed_title),
    description = stringResource(R.string.qol_smooth_speed_description),
    initialState = checked,
  ) { SmoothSpeedSetting.set(context, it) }
}
