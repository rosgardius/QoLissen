package io.github.rosgardius.qolissen.stream

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Minutes of sound kept ahead on disk while a book plays from the server. [MIN] keeps none beyond the player's own buffer. */
object StreamReserveSetting {
  const val MIN = 1
  const val MAX = 60

  private const val PREFS = "qolissen_playback"
  private const val KEY = "stream_reserve_minutes"
  private const val READER_STEP = 5

  @Volatile
  private var state: MutableStateFlow<Int>? = null

  fun minutes(context: Context): StateFlow<Int> = state(context).asStateFlow()

  fun set(
    context: Context,
    minutes: Int,
  ) {
    val value = minutes.coerceIn(MIN, MAX)
    prefs(context).edit { putInt(KEY, value) }
    state(context).value = value
  }

  /** The next value a screen reader steps to: the next multiple of five up or down, within [MIN]..[MAX]. */
  fun readerStep(
    minutes: Int,
    up: Boolean,
  ): Int {
    val next = if (up) (minutes / READER_STEP + 1) * READER_STEP else (minutes - 1) / READER_STEP * READER_STEP
    return next.coerceIn(MIN, MAX)
  }

  private fun state(context: Context): MutableStateFlow<Int> =
    state ?: synchronized(this) {
      state ?: MutableStateFlow(prefs(context).getInt(KEY, MIN).coerceIn(MIN, MAX)).also { state = it }
    }

  private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
