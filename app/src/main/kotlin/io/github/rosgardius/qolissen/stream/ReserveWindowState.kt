package io.github.rosgardius.qolissen.stream

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/** Bytes [start, end) of a cache key that the evictor keeps. */
data class KeptRange(
  val key: String,
  val start: Long,
  val end: Long,
)

/**
 * What the reserve holds now; written by [StreamReserve], read by [ReserveCacheEvictor]. The cache is built before
 * the reserve and cannot depend on it. Kept on disk: after a restart the reserve fetched before it stays protected
 * until the reserve measures its window again.
 */
object ReserveWindowState {
  private const val PREFS = "qolissen_playback"
  private const val KEY_KEPT = "stream_reserve_kept"
  private const val KEY_BYTES = "stream_reserve_bytes"

  @Volatile
  private var prefs: SharedPreferences? = null

  @Volatile
  var kept: List<KeptRange> = emptyList()
    private set

  @Volatile
  var bytes: Long = 0
    private set

  /** Reads the window kept by the last run; called once, before the cache is built. */
  fun restored(context: Context): ReserveWindowState =
    apply {
      val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
      this.prefs = prefs
      kept = decode(prefs.getString(KEY_KEPT, null))
      bytes = prefs.getLong(KEY_BYTES, 0)
    }

  @Synchronized
  fun set(
    kept: List<KeptRange>,
    bytes: Long,
  ) {
    if (kept == this.kept && bytes == this.bytes) return
    this.kept = kept
    this.bytes = bytes
    prefs?.edit {
      putString(KEY_KEPT, encode(kept))
      putLong(KEY_BYTES, bytes)
    }
  }

  fun clear() = set(emptyList(), 0)

  // One range a line: start, end and the key (a URL, so no spaces or line breaks in it).
  internal fun encode(kept: List<KeptRange>): String = kept.joinToString("\n") { "${it.start} ${it.end} ${it.key}" }

  internal fun decode(text: String?): List<KeptRange> =
    text
      .orEmpty()
      .lines()
      .mapNotNull { line ->
        val parts = line.split(' ', limit = 3)
        val start = parts.getOrNull(0)?.toLongOrNull()
        val end = parts.getOrNull(1)?.toLongOrNull()
        val key = parts.getOrNull(2)
        if (start == null || end == null || key.isNullOrEmpty()) null else KeptRange(key, start, end)
      }
}
