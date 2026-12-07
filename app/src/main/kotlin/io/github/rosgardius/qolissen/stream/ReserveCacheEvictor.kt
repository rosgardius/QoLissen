package io.github.rosgardius.qolissen.stream

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import java.util.TreeSet

/**
 * Media3's least-recently-used evictor with two changes for the reserve: the cache may grow by the reserve's window
 * over [baseBytes], and spans inside the window go last. Otherwise a reserve fetched long ago and not played yet would
 * be the least recently used and go before what was just played.
 */
@OptIn(UnstableApi::class)
class ReserveCacheEvictor(
  private val baseBytes: Long,
  private val state: ReserveWindowState = ReserveWindowState,
) : CacheEvictor {
  private val spans = TreeSet<CacheSpan> { a, b -> compareValuesBy(a, b, { it.lastTouchTimestamp }, { it }) }
  private var currentSize = 0L

  override fun requiresCacheSpanTouches(): Boolean = true

  override fun onCacheInitialized() {}

  override fun onStartFile(
    cache: Cache,
    key: String,
    position: Long,
    length: Long,
  ) {
    if (length != C.LENGTH_UNSET.toLong()) evict(cache, length)
  }

  override fun onSpanAdded(
    cache: Cache,
    span: CacheSpan,
  ) {
    spans.add(span)
    currentSize += span.length
    evict(cache, 0)
  }

  override fun onSpanRemoved(
    cache: Cache,
    span: CacheSpan,
  ) {
    spans.remove(span)
    currentSize -= span.length
  }

  override fun onSpanTouched(
    cache: Cache,
    oldSpan: CacheSpan,
    newSpan: CacheSpan,
  ) {
    onSpanRemoved(cache, oldSpan)
    onSpanAdded(cache, newSpan)
  }

  private fun evict(
    cache: Cache,
    required: Long,
  ) {
    val limit = baseBytes + state.bytes
    if (currentSize + required <= limit) return

    val kept = state.kept
    val order = spans.filter { isKept(it, kept).not() } + spans.filter { isKept(it, kept) }

    for (span in order) {
      if (currentSize + required <= limit) break
      cache.removeSpan(span)
    }
  }

  private fun isKept(
    span: CacheSpan,
    kept: List<KeptRange>,
  ): Boolean = kept.any { it.key == span.key && span.position < it.end && it.start < span.position + span.length }
}
