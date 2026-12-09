package io.github.rosgardius.qolissen.covers

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.grakovne.lissen.R
import org.grakovne.lissen.channel.common.OperationError
import org.grakovne.lissen.channel.common.OperationResult
import org.grakovne.lissen.ui.screens.settings.composable.SettingsToggleItem

/**
 * Whether covers are on. Off, no cover is downloaded, composed or shown: the views give their place to the
 * text, the player session has no artwork. On by default, as upstream. Kept apart from Hilt, as the other
 * fork settings; code without a context reads [on], which [init] loads at start.
 */
object CoverSetting {
  private const val PREFS = "qolissen_covers"
  private const val KEY = "covers"

  @Volatile
  private var state: MutableStateFlow<Boolean>? = null

  /** Loads the stored value, so that [on] is right for code without a context. */
  fun init(context: Context) {
    state(context)
  }

  /** Before [init] (unit tests), covers are on. */
  val on: Boolean
    get() = state?.value ?: true

  val off: Boolean
    get() = !on

  fun enabled(context: Context): StateFlow<Boolean> = state(context).asStateFlow()

  fun set(
    context: Context,
    value: Boolean,
  ) {
    prefs(context).edit { putBoolean(KEY, value) }
    state(context).value = value
  }

  /** What a cover request gets while covers are off. */
  fun <T> refused(): OperationResult<T> = OperationResult.Error(OperationError.NotFoundError, "Covers are off")

  private fun state(context: Context): MutableStateFlow<Boolean> =
    state ?: synchronized(this) {
      state ?: MutableStateFlow(prefs(context).getBoolean(KEY, true)).also { state = it }
    }

  private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** Whether a view shows covers; without them it leaves out the cover and the space next to it. */
@Composable
fun coversShown(): Boolean {
  val context = LocalContext.current
  val shown by CoverSetting.enabled(context).collectAsState()
  return shown
}

/** The switch in the appearance settings. */
@Composable
fun CoverSettingsItem() {
  val context = LocalContext.current

  SettingsToggleItem(
    title = stringResource(R.string.qol_covers_setting_title),
    description = stringResource(R.string.qol_covers_setting_description),
    initialState = coversShown(),
  ) { CoverSetting.set(context, it) }
}
