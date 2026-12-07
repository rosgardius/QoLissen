package io.github.rosgardius.qolissen.stream

import org.grakovne.lissen.domain.BookFile
import kotlin.math.ceil
import kotlin.math.floor

/** Bytes [start, end) of a book file the reserve keeps in the playback cache. */
data class ReserveRange(
  val file: BookFile,
  val start: Long,
  val end: Long,
)

/**
 * Which bytes of the book files hold the next [StreamReserve] minutes. Time maps to bytes linearly within a file, so a
 * variable bitrate puts the estimate off by a few percent of the file: the window reaches [FILE_MARGIN] of the file
 * back and forth, and [WINDOW_MARGIN] of itself further. Whatever of it is cached already is skipped when fetching.
 */
object StreamReserveWindow {
  const val FILE_MARGIN = 0.03
  const val WINDOW_MARGIN = 0.05

  /**
   * [files] in book order (book time is their durations in a row), [position] and [seconds] in book time; [maxBytes]
   * caps the window from its start. Files [onDisk] and files without a size or a duration are skipped.
   */
  fun ranges(
    files: List<BookFile>,
    position: Double,
    seconds: Double,
    maxBytes: Long,
    onDisk: (BookFile) -> Boolean,
  ): List<ReserveRange> {
    if (seconds <= 0 || maxBytes <= 0) return emptyList()

    val windowEnd = position + seconds * (1 + WINDOW_MARGIN)
    var left = maxBytes
    var fileStart = 0.0
    val ranges = mutableListOf<ReserveRange>()

    for (file in files) {
      if (left <= 0 || fileStart >= windowEnd) break
      val fileEnd = fileStart + file.duration
      val size = file.size

      if (fileEnd > position && size != null && size > 0 && file.duration > 0 && onDisk(file).not()) {
        val bytesPerSecond = size / file.duration
        val margin = size * FILE_MARGIN
        val start = floor((position - fileStart) * bytesPerSecond - margin).toLong().coerceIn(0, size)
        val end = ceil((windowEnd - fileStart) * bytesPerSecond + margin).toLong().coerceIn(0, size)
        val length = minOf(end - start, left)

        if (length > 0) {
          ranges += ReserveRange(file, start, start + length)
          left -= length
        }
      }

      fileStart = fileEnd
    }

    return ranges
  }
}
