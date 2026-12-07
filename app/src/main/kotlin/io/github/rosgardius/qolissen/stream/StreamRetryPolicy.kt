package io.github.rosgardius.qolissen.stream

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * The player waits out a lost network instead of failing: a load that fails for the network is retried for
 * [WAIT_MS] since the first error of its series, the player buffers meanwhile and plays on by itself when the server
 * answers. Other errors fail after [OTHER_RETRIES] retries, as with Media3's default policy.
 */
@OptIn(UnstableApi::class)
class StreamRetryPolicy internal constructor(
  private val now: () -> Long,
) : DefaultLoadErrorHandlingPolicy() {
  constructor() : this(SystemClock::elapsedRealtime)

  private val seriesStarts = ConcurrentHashMap<Long, Long>()

  // The error is thrown only when the retry delay says so: the loader never gives up on its own.
  override fun getMinimumLoadableRetryCount(dataType: Int): Int = Int.MAX_VALUE

  override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo): Long {
    val count = loadErrorInfo.errorCount

    if (isNetworkError(loadErrorInfo.exception).not()) {
      return if (count > OTHER_RETRIES) C.TIME_UNSET else super.getRetryDelayMsFor(loadErrorInfo)
    }

    // The count starts anew after a retry that loaded something.
    val taskId = loadErrorInfo.loadEventInfo.loadTaskId
    val now = now()
    val start = if (count <= 1) now.also { seriesStarts[taskId] = it } else seriesStarts.getOrPut(taskId) { now }
    if (now - start >= WAIT_MS) return C.TIME_UNSET

    return minOf(FIRST_DELAY_MS shl (count - 1).coerceIn(0, MAX_SHIFT), MAX_DELAY_MS)
  }

  override fun onLoadTaskConcluded(loadTaskId: Long) {
    seriesStarts.remove(loadTaskId)
  }

  companion object {
    const val WAIT_MS = 10 * 60_000L
    const val OTHER_RETRIES = 3
    private const val FIRST_DELAY_MS = 1_000L
    private const val MAX_DELAY_MS = 5_000L
    private const val MAX_SHIFT = 3

    /** A failure to reach the server: no connection, a broken read, or an answer that it is busy or down. */
    fun isNetworkError(error: IOException): Boolean =
      when (error) {
        is HttpDataSource.CleartextNotPermittedException -> false
        is HttpDataSource.InvalidContentTypeException -> false
        is HttpDataSource.InvalidResponseCodeException -> error.responseCode.let { it == 408 || it == 429 || it >= 500 }
        is HttpDataSource.HttpDataSourceException -> true
        else -> false
      }
  }
}
