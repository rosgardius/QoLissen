package io.github.rosgardius.qolissen.downloads

import kotlinx.coroutines.Dispatchers
import org.grakovne.lissen.domain.AllItemsDownloadOption
import org.grakovne.lissen.domain.ContentCachingTask
import org.grakovne.lissen.domain.LibraryType
import org.grakovne.lissen.domain.NumberItemDownloadOption
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class DownloadQueueTest {
  @TempDir
  lateinit var dir: File

  private val file get() = File(dir, DownloadQueue.FILE_NAME)

  private fun queue() = DownloadQueue(DownloadQueueStore(file), Dispatchers.Unconfined)

  private fun task(
    itemId: String,
    auto: Boolean = false,
    seriesId: String? = null,
  ) = ContentCachingTask(
    itemId = itemId,
    options = AllItemsDownloadOption,
    currentPosition = 0.0,
    libraryType = LibraryType.LIBRARY,
    seriesId = seriesId,
    auto = auto,
  )

  private fun DownloadQueue.ids() = entries.value.map { it.itemId }

  @Test
  fun `keeps the order of requests`() {
    val queue = queue()

    queue.put(task("a"))
    queue.put(task("b"))
    queue.put(task("c"))

    assertEquals(listOf("a", "b", "c"), queue.ids())
  }

  @Test
  fun `a new request for a queued book replaces it at the end`() {
    val queue = queue()
    val first = queue.put(task("a"))!!
    queue.put(task("b"))

    val second = queue.put(task("a"))!!

    assertEquals(listOf("b", "a"), queue.ids())
    assertTrue(first.key != second.key)
  }

  @Test
  fun `an automatic request does not replace the user's request`() {
    val queue = queue()
    val manual = queue.put(task("a"))

    assertNull(queue.put(task("a", auto = true)))
    assertEquals(listOf(manual), queue.entries.value)
  }

  @Test
  fun `the user's request replaces an automatic one`() {
    val queue = queue()
    queue.put(task("a", auto = true))

    val manual = queue.put(task("a"))!!

    assertEquals(listOf(manual), queue.entries.value)
    assertFalse(manual.auto)
  }

  @Test
  fun `removing a finished request keeps a newer one for the same book`() {
    val queue = queue()
    val old = queue.put(task("a"))!!
    val new = queue.put(task("a"))!!

    queue.remove(old.key)

    assertEquals(listOf(new), queue.entries.value)

    queue.remove(new.key)

    assertTrue(queue.entries.value.isEmpty())
  }

  @Test
  fun `the queue outlives the process`() {
    val queue = queue()
    queue.put(task("a", seriesId = "s"))
    queue.put(task("b", auto = true))
    queue.remove(queue.put(task("c"))!!.key)

    assertEquals(queue.entries.value, queue().entries.value)
    assertEquals(listOf("a", "b"), queue().ids())
  }

  @Test
  fun `a change right after creation reaches the file`() {
    val queue = DownloadQueue(DownloadQueueStore(file), Dispatchers.IO)
    queue.put(task("a"))

    val deadline = System.currentTimeMillis() + 5_000
    while (queue().ids() != listOf("a") && System.currentTimeMillis() < deadline) Thread.sleep(20)

    assertEquals(listOf("a"), queue().ids())
  }

  @Test
  fun `clearing empties the file too`() {
    val queue = queue()
    queue.put(task("a"))

    queue.clear()

    assertTrue(queue().entries.value.isEmpty())
  }

  @Test
  fun `an unreadable file gives an empty queue`() {
    file.writeText("{not json")

    assertTrue(queue().entries.value.isEmpty())
  }

  @Test
  fun `a queued request turns back into the same task`() {
    val task =
      ContentCachingTask(
        itemId = "a",
        options = NumberItemDownloadOption(5),
        currentPosition = 123.5,
        libraryType = LibraryType.PODCAST,
        seriesId = "s",
        auto = true,
      )

    val restored = task.toQueued().toTask()!!

    assertEquals("a", restored.itemId)
    assertEquals(5, (restored.options as NumberItemDownloadOption).itemsNumber)
    assertEquals(123.5, restored.currentPosition)
    assertEquals(LibraryType.PODCAST, restored.libraryType)
    assertEquals("s", restored.seriesId)
    assertTrue(restored.auto)
  }

  @Test
  fun `an unknown option is not restored`() {
    assertNull(task("a").toQueued().copy(option = "from_the_future").toTask())
  }

  @Test
  fun `a pause and the titles outlive the process`() {
    val queue = queue()
    queue.put(task("a").copy(title = "Book A"))
    queue.setPaused(true)

    val restored = queue()

    assertTrue(restored.paused.value)
    assertEquals(
      "Book A",
      restored.entries.value
        .single()
        .title,
    )
  }

  @Test
  fun `a file of an older version is not paused`() {
    file.writeText("""{"version":1,"entries":[]}""")

    assertFalse(queue().paused.value)
  }

  @Test
  fun `the entries of cancelled books go, whatever request they came from`() {
    val queue = queue()
    queue.put(task("a"))
    queue.put(task("b", auto = true))
    queue.put(task("c"))

    queue.removeItems(listOf("a", "b"))

    assertEquals(listOf("c"), queue().ids())
  }

  @Test
  fun `the books of the user leave out the automatic downloads`() {
    val queue = queue()
    queue.put(task("a", auto = true))
    queue.put(task("b"))

    assertEquals(listOf("b"), queue.userEntries().map { it.itemId })
  }
}
