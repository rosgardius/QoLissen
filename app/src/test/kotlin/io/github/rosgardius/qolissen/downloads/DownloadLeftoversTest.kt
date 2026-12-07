package io.github.rosgardius.qolissen.downloads

import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.grakovne.lissen.content.cache.common.toFileKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class DownloadLeftoversTest {
  @TempDir
  lateinit var root: File

  private val entries = MutableStateFlow<List<QueuedDownload>>(emptyList())
  private val queue = mockk<DownloadQueue> { every { entries } returns this@DownloadLeftoversTest.entries }

  private fun book(id: String) =
    root.resolve(id.toFileKey()).apply {
      mkdirs()
      resolve("file.part").writeText("part")
    }

  private fun queued(id: String) = QueuedDownload("k-$id", id, "all_items", 0.0, null, null, auto = false)

  @Test
  fun `a book that neither the cache nor the queue knows is deleted`() =
    runTest {
      val cached = book("cached")
      val waiting = book("queued")
      val failed = book("failed")
      val authors = root.resolve("authors").apply { mkdirs() }
      val other = root.resolve("other.txt").apply { writeText("x") }
      entries.value = listOf(queued("queued"))

      DownloadLeftovers({ root }, { setOf("cached") }, queue).sweep()

      assertTrue(cached.exists())
      assertTrue(waiting.exists())
      assertFalse(failed.exists())
      assertTrue(authors.exists())
      assertTrue(other.exists())
    }

  @Test
  fun `a download waits for a sweep that has begun`() =
    runTest {
      val ids = CompletableDeferred<Set<String>>()
      val leftovers = DownloadLeftovers({ root }, { ids.await() }, queue)
      val folder = book("new")

      launch { leftovers.sweep() }
      yield()
      val writing = async { leftovers.beforeWriting() }
      yield()
      assertFalse(writing.isCompleted)

      ids.complete(emptySet())
      writing.await()
      assertFalse(folder.exists())
    }

  @Test
  fun `nothing to sweep without a storage folder`() {
    assertEquals(emptyList<File>(), DownloadLeftovers.leftovers(root.resolve("missing"), emptySet()))
  }
}
