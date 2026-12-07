package io.github.rosgardius.qolissen.stream

import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File

class ReserveCacheEvictorTest {
  private val evictor = ReserveCacheEvictor(baseBytes = 100)
  private val removed = mutableListOf<Long>()
  private val cache =
    mockk<Cache> {
      every { removeSpan(any()) } answers {
        val span = firstArg<CacheSpan>()
        removed += span.position
        evictor.onSpanRemoved(this@mockk, span)
      }
    }

  private fun span(
    position: Long,
    length: Long,
    touched: Long,
  ) = CacheSpan("k", position, length, touched, File("x"))

  @AfterEach
  fun clear() = ReserveWindowState.clear()

  @Test
  fun `the least recently used go first, the reserve window last`() {
    // the reserve ahead was fetched before the played part was touched
    ReserveWindowState.set(listOf(KeptRange("k", 100, 200)), 0)
    evictor.onSpanAdded(cache, span(100, 50, touched = 1))
    evictor.onSpanAdded(cache, span(0, 40, touched = 2))
    evictor.onSpanAdded(cache, span(40, 40, touched = 3))

    evictor.onStartFile(cache, "k", 150, 20)

    assertEquals(listOf(0L, 40L), removed)
  }

  @Test
  fun `the cache grows by the window`() {
    ReserveWindowState.set(listOf(KeptRange("k", 0, 200)), 100)
    evictor.onSpanAdded(cache, span(0, 100, touched = 1))
    evictor.onSpanAdded(cache, span(100, 90, touched = 2))
    assertEquals(emptyList<Long>(), removed)

    ReserveWindowState.clear()
    evictor.onStartFile(cache, "k", 190, 10)
    assertEquals(listOf(0L), removed)
  }
}
