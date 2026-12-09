package io.github.rosgardius.qolissen.player

import io.github.rosgardius.qolissen.groups.BookFacts
import io.github.rosgardius.qolissen.groups.GroupRef
import kotlin.math.floor

/** Listened and total time, in seconds of the book's own time (before [atSpeed]) or of real time (after it). */
data class ProgressSpan(
  val elapsed: Double,
  val duration: Double,
) {
  val remaining: Double
    get() = (duration - elapsed).coerceAtLeast(0.0)

  /** Rounded down: 100 only at the very end. */
  val percent: Int
    get() = if (duration > 0.0) floor(elapsed / duration * 100).toInt().coerceIn(0, 100) else 0

  /** The same span as time spent listening at [speed]. */
  fun atSpeed(speed: Float): ProgressSpan {
    val factor = speed.toDouble().takeIf { it.isFinite() && it > 0.0 } ?: 1.0
    return ProgressSpan(elapsed / factor, duration / factor)
  }
}

fun bookSpan(
  position: Double,
  duration: Double,
): ProgressSpan? {
  if (!duration.isFinite() || duration <= 0.0) return null
  val elapsed = if (position.isFinite()) position.coerceIn(0.0, duration) else 0.0
  return ProgressSpan(elapsed, duration)
}

/** The series of the playing book and what is known of its books, in series order. */
data class SeriesProgress(
  val ref: GroupRef,
  val bookIds: List<String>? = null,
  val facts: Map<String, BookFacts> = emptyMap(),
) {
  /** 1-based number of [bookId] in the series, with the number of books; null until the books are known. */
  fun position(bookId: String): Pair<Int, Int>? {
    val ids = bookIds ?: return null
    val index = ids.indexOf(bookId).takeIf { it >= 0 } ?: return null
    return index + 1 to ids.size
  }

  /**
   * The place in the whole series: the books before the playing one count as listened and the books after it as
   * not, whatever their own progress (they may have been heard elsewhere), and the playing book is at its live
   * [current] span. Null unless every other book has a duration and the playing book is one of the series.
   */
  fun span(
    bookId: String,
    current: ProgressSpan,
  ): ProgressSpan? {
    val ids = bookIds ?: return null
    val index = ids.indexOf(bookId).takeIf { it >= 0 } ?: return null
    val before = ids.subList(0, index).sumOf { facts[it]?.duration ?: return null }
    val after = ids.subList(index + 1, ids.size).sumOf { facts[it]?.duration ?: return null }

    return ProgressSpan(
      elapsed = before + current.elapsed,
      duration = before + current.duration + after,
    )
  }
}

/** Whole hours, minutes and seconds of [seconds], rounded down. */
data class TimeParts(
  val hours: Int,
  val minutes: Int,
  val seconds: Int,
)

fun timeParts(seconds: Double): TimeParts {
  val total = if (seconds.isFinite() && seconds > 0.0) seconds.toLong() else 0L
  return TimeParts((total / 3600).toInt(), (total % 3600 / 60).toInt(), (total % 60).toInt())
}
