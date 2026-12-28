package io.github.rosgardius.qolissen.sync

import kotlin.math.abs

/**
 * What the server knows of a queue that is not playing. Its position is reported once: a later event of the player (the
 * notification swiped away, a stop, an error) has nothing new to tell, and repeating the position would turn back what
 * was listened to on another device since. For the same reason a queue that has stood for a while asks the server for the
 * position before it reports again. Times are of the monotonic clock, in milliseconds. Main thread only.
 */
internal class ParkedQueue {
  private var parked = true
  private var since: Long? = null
  private var chapterIndex = 0
  private var reportedMs: Long? = null

  /** A queue was loaded. [confirmed]: its position came from the server, not from the copy on the device. */
  fun loaded(
    now: Long,
    confirmed: Boolean,
  ) {
    parked = true
    since = now.takeIf { confirmed }
    reportedMs = null
  }

  /** The position was chosen here: it is to be reported, and it is the latest one. */
  fun moved(now: Long) {
    since = now
    reportedMs = null
  }

  /** The server knows this position of the parked queue. */
  fun reported(
    index: Int,
    positionMs: Long,
  ) {
    chapterIndex = index
    reportedMs = positionMs
  }

  /** The player settles a little after a pause without an event, so the position is compared loosely. */
  fun isReported(
    index: Int,
    positionMs: Long,
  ): Boolean = reportedMs?.let { index == chapterIndex && abs(positionMs - it) < SETTLE_MS } ?: false

  /** Follows the player. True when it starts from a position that may be out of date. */
  fun startsStale(
    playWhenReady: Boolean,
    now: Long,
  ): Boolean {
    if (playWhenReady.not()) {
      if (parked.not()) {
        parked = true
        since = now
      }
      return false
    }

    reportedMs = null
    if (parked.not()) return false

    parked = false
    return since?.let { now - it >= FRESH_MS } ?: true
  }

  private companion object {
    const val SETTLE_MS = 1_000L
    const val FRESH_MS = 30_000L
  }
}

/** How long reports wait for the server's position before they go on without it. */
internal const val SERVER_POSITION_TIMEOUT_MS = 10_000L
