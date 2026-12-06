package io.github.rosgardius.qolissen.downloads

import timber.log.Timber

/**
 * Hill climbing over the number of files fetched at once. It measures the total speed at the current level, then
 * probes one level up and keeps it when the speed grows by [GAIN]; after a rejected probe it waits [REPROBE_MS] and
 * probes the other way, keeping a lower level that loses less than [LOSS]. Only seconds with every slot busy count:
 * the tail of a book or a pause between books says nothing about the level.
 */
class ParallelismRegulator {
  var level = START
    private set

  private var direction = 1

  /** The level a probe came from, with its speed; null while the speed of [level] itself is measured. */
  private var probedFrom: Int? = null
  private var baseline = 0L

  private var settleUntil: Long? = null
  private var holdUntil: Long? = null
  private var window: Pair<Long, Long>? = null

  /** Called once a second with the bytes received so far; returns the level to use. */
  fun sample(
    time: Long,
    bytes: Long,
    saturated: Boolean,
  ): Int {
    val settle = settleUntil ?: (time + WARMUP_MS).also { settleUntil = it }
    if (time < settle) return level
    if (holdUntil?.let { time < it } == true) return level
    holdUntil = null

    if (!saturated) {
      window = null
      return level
    }

    val (startTime, startBytes) = window ?: (time to bytes).also { window = it }
    if (time - startTime < MEASURE_MS) return level

    measured((bytes - startBytes) * 1000 / (time - startTime), time)
    return level
  }

  /** A change of network or a pause: the speed of every level is unknown again. */
  fun reset() {
    level = START
    direction = 1
    probedFrom = null
    holdUntil = null
    changed()
  }

  private fun measured(
    speed: Long,
    time: Long,
  ) {
    val from = probedFrom

    if (from == null) {
      baseline = speed
      probe(time)
      return
    }

    val kept = if (level > from) speed >= baseline * (1 + GAIN) else speed >= baseline * (1 - LOSS)
    Timber.d("Parallel files: $level gives $speed B/s against $baseline B/s at $from, ${if (kept) "kept" else "back to $from"}")

    when (kept) {
      true -> {
        baseline = speed
        probe(time)
      }

      false -> {
        level = from
        probedFrom = null
        direction = -direction
        holdUntil = time + REPROBE_MS
        changed()
      }
    }
  }

  // one level further in the current direction; at a bound, the other direction after a while
  private fun probe(time: Long) {
    val next = level + direction

    if (next !in MIN..MAX) {
      probedFrom = null
      direction = -direction
      holdUntil = time + REPROBE_MS
      window = null
      return
    }

    Timber.d("Parallel files: $level at $baseline B/s, probing $next")
    probedFrom = level
    level = next
    changed()
  }

  private fun changed() {
    settleUntil = null
    window = null
  }

  companion object {
    const val MIN = 1
    const val MAX = 4
    const val START = 2

    /** New connections need a few seconds to reach their speed. */
    const val WARMUP_MS = 5_000L
    const val MEASURE_MS = 15_000L
    const val REPROBE_MS = 5 * 60_000L

    const val GAIN = 0.12
    const val LOSS = 0.05
  }
}
