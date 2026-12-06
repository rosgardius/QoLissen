package io.github.rosgardius.qolissen.downloads

import org.grakovne.lissen.playback.PlaybackFixtures.podcast
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PlayingChapterAvailabilityTest {
  @Test
  fun `chapters follow the cached ids both ways`() {
    val book = podcast().let { it.copy(chapters = it.chapters.map { chapter -> chapter.copy(available = chapter.id == "c0") }) }

    val updated = PlayingChapterAvailability.withCachedChapters(book, setOf("c1", "c2"))

    assertEquals(listOf(false, true, true), updated?.chapters?.map { it.available })
    assertEquals(book.chapters.map { it.copy(available = true) }, updated?.chapters?.map { it.copy(available = true) })
  }

  @Test
  fun `nothing changes when the cache agrees`() {
    val book = podcast().let { it.copy(chapters = it.chapters.map { chapter -> chapter.copy(available = chapter.id != "c2") }) }

    assertNull(PlayingChapterAvailability.withCachedChapters(book, setOf("c0", "c1")))
  }
}
