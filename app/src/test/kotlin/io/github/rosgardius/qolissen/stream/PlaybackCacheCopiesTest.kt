package io.github.rosgardius.qolissen.stream

import android.net.Uri
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.grakovne.lissen.content.LissenMediaProvider
import org.grakovne.lissen.domain.BookFile
import org.grakovne.lissen.domain.DetailedItem
import org.grakovne.lissen.playback.MediaRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.TreeSet

class PlaybackCacheCopiesTest {
  private fun file(id: String) = BookFile(id = id, name = id, duration = 100.0, size = 1000, mimeType = "audio/mpeg")

  private val files = listOf(file("1"), file("2"), file("3"), file("4"))
  private val book =
    mockk<DetailedItem> {
      every { id } returns "b"
      every { this@mockk.files } returns this@PlaybackCacheCopiesTest.files
    }
  private val playing = MutableStateFlow<DetailedItem?>(book)
  private val position = MutableStateFlow(150.0)
  private val cache = mockk<Cache>(relaxed = true)
  private val repository =
    mockk<MediaRepository> {
      every { playingBook } returns playing
      every { totalPosition } returns position
    }
  private val provider =
    mockk<LissenMediaProvider> {
      every { providePreferredChannel().provideFileUri(any(), any()) } answers {
        mockk<Uri> { every { this@mockk.toString() } returns "key-${secondArg<String>()}" }
      }
    }
  private val copies = PlaybackCacheCopies(cache, provider, repository)

  private fun cached(vararg keys: String) {
    every { cache.getCachedSpans(any()) } answers {
      TreeSet<CacheSpan>().apply { if (firstArg<String>() in keys) add(CacheSpan(firstArg(), 0, 10)) }
    }
  }

  @Test
  fun `the file playing at a position`() {
    assertEquals(0, PlaybackCacheCopies.fileAt(files, 0.0))
    assertEquals(1, PlaybackCacheCopies.fileAt(files, 100.0))
    assertEquals(3, PlaybackCacheCopies.fileAt(files, 399.0))
    assertEquals(3, PlaybackCacheCopies.fileAt(files, 1_000.0))
  }

  @Test
  fun `a downloaded file loses its copy, unless the player reads it now or next`() {
    cached("key-1", "key-2", "key-3", "key-4")

    copies.drop("b", "1")
    copies.drop("b", "2")
    copies.drop("b", "3")
    copies.drop("b", "4")

    verify(exactly = 1) { cache.removeResource("key-1") }
    verify(exactly = 0) { cache.removeResource("key-2") }
    verify(exactly = 0) { cache.removeResource("key-3") }
    verify(exactly = 1) { cache.removeResource("key-4") }
  }

  @Test
  fun `another book or a file without a copy`() {
    cached("key-2")
    playing.value = null

    copies.drop("b", "2")
    copies.drop("b", "3")

    verify(exactly = 1) { cache.removeResource("key-2") }
    verify(exactly = 0) { cache.removeResource("key-3") }
  }
}
