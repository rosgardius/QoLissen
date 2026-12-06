package io.github.rosgardius.qolissen.downloads

import org.grakovne.lissen.domain.BookFile
import org.grakovne.lissen.domain.PlayingChapter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ReadyChaptersTest {
  private fun file(
    id: String,
    duration: Double,
  ) = BookFile(id, "$id.mp3", duration, 8, "audio/mpeg")

  private fun chapter(
    id: String,
    start: Double,
    end: Double,
  ) = PlayingChapter(false, null, end - start, start, end, id, id)

  @Test
  fun `a chapter is ready when the last of its files is done`() {
    // c0 lies in f0; c1 spans f0 and f1; c2 lies in f1
    val files = listOf(file("f0", 10.0), file("f1", 10.0))
    val c0 = chapter("c0", 0.0, 5.0)
    val c1 = chapter("c1", 5.0, 15.0)
    val c2 = chapter("c2", 15.0, 20.0)
    val ready = ReadyChapters(listOf(c0, c1, c2), files)

    assertEquals(listOf(c0), ready.fileDone("f0"))
    assertEquals(listOf(c1, c2), ready.fileDone("f1"))
  }

  @Test
  fun `a chapter is given out once`() {
    val files = listOf(file("f0", 10.0), file("f1", 10.0))
    val c0 = chapter("c0", 0.0, 10.0)
    val ready = ReadyChapters(listOf(c0), files)

    assertEquals(listOf(c0), ready.fileDone("f0"))
    assertEquals(emptyList<PlayingChapter>(), ready.fileDone("f0"))
    assertEquals(emptyList<PlayingChapter>(), ready.fileDone("f1"))
  }

  @Test
  fun `files out of order make chapters ready as they complete`() {
    val files = listOf(file("f0", 10.0), file("f1", 10.0), file("f2", 10.0))
    val chapters = files.mapIndexed { i, _ -> chapter("c$i", i * 10.0, i * 10.0 + 10.0) }
    val ready = ReadyChapters(chapters, files)

    assertEquals(listOf(chapters[2]), ready.fileDone("f2"))
    assertEquals(listOf(chapters[0]), ready.fileDone("f0"))
    assertEquals(listOf(chapters[1]), ready.fileDone("f1"))
  }

  @Test
  fun `only the requested chapters are given out`() {
    val files = listOf(file("f0", 20.0))
    val c0 = chapter("c0", 0.0, 10.0)
    val ready = ReadyChapters(listOf(c0), files)

    assertEquals(listOf(c0), ready.fileDone("f0"))
  }
}
