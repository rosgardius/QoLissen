package io.github.rosgardius.qolissen.stream

import org.grakovne.lissen.domain.BookFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StreamReserveWindowTest {
  // 100 bytes a second
  private fun file(
    id: String,
    seconds: Double,
    size: Long? = (seconds * 100).toLong(),
  ) = BookFile(id = id, name = id, duration = seconds, size = size, mimeType = "audio/mpeg")

  private fun ranges(
    files: List<BookFile>,
    position: Double,
    seconds: Double,
    maxBytes: Long = Long.MAX_VALUE,
    onDisk: Set<String> = emptySet(),
  ) = StreamReserveWindow
    .ranges(files, position, seconds, maxBytes) { it.id in onDisk }
    .map { Triple(it.file.id, it.start, it.end) }

  @Test
  fun `the window maps time to bytes with margins of the file and of itself`() {
    val big = file("a", 10_000.0) // 1 000 000 bytes, margin 30 000

    // from 5000 s: 500 000 - 30 000; to 5000 + 600 * 1.05 = 5630 s: 563 000 + 30 000
    assertEquals(listOf(Triple("a", 470_000L, 593_000L)), ranges(listOf(big), 5000.0, 600.0))
  }

  @Test
  fun `the window runs on into the next files and stops at its end`() {
    val files = listOf(file("a", 100.0), file("b", 100.0), file("c", 100.0), file("d", 100.0))

    // 50 s into "a", 120 s ahead: to 176 s, inside "b"
    assertEquals(
      listOf(Triple("a", 4_700L, 10_000L), Triple("b", 0L, 7_900L)),
      ranges(files, 50.0, 120.0),
    )
  }

  @Test
  fun `files on disk and files without size or duration are skipped`() {
    val files = listOf(file("a", 100.0), file("b", 100.0, size = null), file("c", 0.0), file("d", 100.0))

    assertEquals(
      listOf(Triple("d", 0L, 6_300L)),
      ranges(files, 50.0, 200.0, onDisk = setOf("a")),
    )
  }

  @Test
  fun `the window is capped in bytes from its start`() {
    val files = listOf(file("a", 100.0), file("b", 100.0))

    assertEquals(
      listOf(Triple("a", 4_700L, 10_000L), Triple("b", 0L, 700L)),
      ranges(files, 50.0, 1000.0, maxBytes = 6_000),
    )
  }

  @Test
  fun `nothing past the end of the book or for an empty window`() {
    val files = listOf(file("a", 100.0))

    assertTrue(ranges(files, 100.0, 600.0).isEmpty())
    assertTrue(ranges(files, 10.0, 0.0).isEmpty())
  }
}
