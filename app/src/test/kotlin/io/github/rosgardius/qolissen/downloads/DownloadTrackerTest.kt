package io.github.rosgardius.qolissen.downloads

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DownloadTrackerTest {
  private var time = 0L
  private val tracker = DownloadTracker { time }

  // bytes read are published with the next tick
  private val progress: DownloadProgress
    get() {
      tracker.tick()
      return tracker.progress.value!!
    }

  private fun missing(
    bytes: Long,
    onDisk: Long = 0,
  ) = BookBytes(onDisk, bytes)

  private fun book(
    id: String,
    bytes: Long?,
    onDisk: Long = 0,
  ) {
    tracker.queued(id, "k-$id")
    tracker.sized(id, "k-$id", "Title $id", bytes?.let { missing(it, onDisk) })
  }

  @Test
  fun `nothing to show without books`() {
    tracker.tick()
    assertNull(tracker.progress.value)

    book("a", 100)
    tracker.reset()
    assertNull(tracker.progress.value)
  }

  @Test
  fun `the book index follows the finished books`() {
    book("a", 100)
    book("b", 100)
    assertEquals(1 to 2, progress.bookIndex to progress.bookCount)
    assertEquals("Title a", progress.title)

    tracker.started("a", "Title a", missing(100))
    tracker.received("a", 100)
    tracker.completed("a")
    assertEquals(2 to 2, progress.bookIndex to progress.bookCount)
    assertEquals("Title b", progress.title)

    tracker.started("b", "Title b", missing(100))
    tracker.completed("b")
    assertEquals(2 to 2, progress.bookIndex to progress.bookCount)
  }

  @Test
  fun `the percentage does not go back when a book fails or is cancelled`() {
    book("a", 100)
    book("b", 100)
    book("c", 100)
    tracker.started("a", "Title a", missing(100))
    tracker.received("a", 90)
    assertEquals(30, progress.percent)

    // 90 of 100 fetched, then a failure: the rest of the book leaves the sum
    tracker.failed("a")
    assertEquals(90L to 290L, progress.doneBytes to progress.totalBytes)
    assertEquals(31, progress.percent)
    assertEquals(1 to 2, progress.bookIndex to progress.bookCount)

    tracker.started("b", "Title b", missing(100))
    tracker.received("b", 10)
    val before = progress.percent!!
    tracker.ended("b", "k-b")
    assertTrue(progress.percent!! >= before, "${progress.percent} < $before")
    assertEquals(1 to 1, progress.bookIndex to progress.bookCount)
  }

  @Test
  fun `the percentage goes back only when books are added`() {
    book("a", 100)
    tracker.started("a", "Title a", missing(100))
    tracker.received("a", 50)
    assertEquals(50, progress.percent)

    book("b", 100)
    assertEquals(25, progress.percent)
  }

  @Test
  fun `a job that is not the book's current one does not end it`() {
    book("a", 100)
    tracker.queued("a", "k-new")
    tracker.ended("a", "k-a")
    assertEquals(1, progress.bookCount)
  }

  @Test
  fun `the total is unknown until every book is sized`() {
    book("a", 100)
    tracker.queued("b", "k-b")
    assertNull(progress.totalBytes)
    assertNull(progress.percent)

    tracker.sized("b", "k-b", "Title b", missing(50))
    assertEquals(150L, progress.totalBytes)
  }

  @Test
  fun `a book without a known size is known when it starts`() {
    book("a", null)
    assertNull(progress.totalBytes)

    tracker.started("a", "Title a", missing(80))
    assertEquals(80L, progress.totalBytes)
  }

  @Test
  fun `a retry narrows the total by what is already on disk`() {
    book("a", 100)
    tracker.started("a", "Title a", missing(100))
    tracker.received("a", 40)

    tracker.started("a", "Title a", missing(60))
    assertEquals(40L to 100L, progress.doneBytes to progress.totalBytes)

    // another download of the same chapters finished meanwhile
    tracker.started("a", "Title a", missing(20))
    assertEquals(40L to 60L, progress.doneBytes to progress.totalBytes)
  }

  @Test
  fun `a book counts what is already on disk`() {
    book("a", 40, onDisk = 60)
    book("b", 100)
    assertEquals(60L to 200L, progress.doneBytes to progress.totalBytes)
    assertEquals(30, progress.percent)

    // the turn of the book measures it anew: a chapter was fetched by the automatic download meanwhile
    tracker.started("a", "Title a", missing(30, onDisk = 70))
    tracker.received("a", 10)
    assertEquals(80L to 100L, progress.bookDoneBytes to progress.bookTotalBytes)
    assertEquals(80L to 200L, progress.doneBytes to progress.totalBytes)

    // a retry adds to what the book has: a part dropped meanwhile does not take the count back
    tracker.started("a", "Title a", missing(25, onDisk = 75))
    assertEquals(80L to 100L, progress.bookDoneBytes to progress.bookTotalBytes)

    tracker.ended("a", "k-a")
    assertEquals(80L to 180L, progress.doneBytes to progress.totalBytes)
  }

  @Test
  fun `bytes read beyond the plan do not take the book over its total`() {
    book("a", 100)
    tracker.started("a", "Title a", missing(100))
    tracker.received("a", 150)
    assertEquals(100L, progress.doneBytes)
    assertEquals(100, progress.percent)
  }

  @Test
  fun `an automatic download counts in the speed only`() {
    tracker.autoStarted("p", "Playing")
    assertEquals(0, progress.bookCount)
    assertEquals("Playing", progress.title)

    book("a", 100)
    tracker.started("a", "Title a", missing(100))
    tracker.tick()
    time = 2_000
    tracker.received("p", 4_000)
    tracker.tick()

    assertEquals(0L, progress.doneBytes)
    assertEquals(1, progress.bookCount)
    assertEquals("Title a", progress.title)
    assertEquals(2_000L, progress.bytesPerSecond)

    tracker.autoEnded("p")
    tracker.completed("a")
    assertEquals(1 to 1, progress.bookIndex to progress.bookCount)
  }

  @Test
  fun `the speed is taken over the last five seconds`() {
    book("a", 100_000)
    tracker.started("a", "Title a", missing(100_000))
    tracker.tick()
    assertNull(progress.bytesPerSecond)

    // 1000 B/s for 5 s
    repeat(5) {
      time += 1_000
      tracker.received("a", 1_000)
      tracker.tick()
    }
    assertEquals(1_000L, progress.bytesPerSecond)

    // then 3000 B/s for 5 s: the first five seconds leave the window
    repeat(5) {
      time += 1_000
      tracker.received("a", 3_000)
      tracker.tick()
    }
    assertEquals(3_000L, progress.bytesPerSecond)

    // a second of silence weighs a fifth
    time += 1_000
    tracker.tick()
    assertEquals(2_400L, progress.bytesPerSecond)
  }

  @Test
  fun `the speed is not shown in a pause and starts anew after it`() {
    book("a", 100_000)
    tracker.started("a", "Title a", missing(100_000))
    repeat(3) {
      tracker.tick()
      time += 1_000
      tracker.received("a", 1_000)
    }
    tracker.tick()
    assertEquals(1_000L, progress.bytesPerSecond)

    tracker.paused(StopReason.NO_NETWORK)
    assertEquals(DownloadProgress.State.Paused(StopReason.NO_NETWORK), progress.state)
    assertNull(progress.bytesPerSecond)

    tracker.paused(null)
    time += 1_000
    tracker.tick()
    assertNull(progress.bytesPerSecond)
    assertEquals(DownloadProgress.State.Running, progress.state)
  }

  @Test
  fun `waiting keeps the progress for the queue screen`() {
    book("a", 100)
    tracker.waiting()
    assertEquals(DownloadProgress.State.Waiting, progress.state)
    assertNull(progress.bytesPerSecond)
  }

  @Test
  fun `the current book and its bytes are known`() {
    book("a", 100)
    book("b", 300)
    tracker.started("a", "Title a", missing(100))
    tracker.received("a", 40)

    assertEquals("a", progress.itemId)
    assertEquals(40, progress.bookDoneBytes)
    assertEquals(100, progress.bookTotalBytes)

    tracker.completed("a")
    assertEquals("b", progress.itemId)
    assertEquals(0, progress.bookDoneBytes)
    assertEquals(300, progress.bookTotalBytes)
  }

  @Test
  fun `a book is fetched while its attempt runs unpaused or while it downloads automatically`() {
    book("a", 100)
    assertFalse(tracker.isFetching("a"))

    tracker.started("a", "Title a", missing(100))
    assertTrue(tracker.isFetching("a"))
    assertFalse(tracker.isFetching("b"))

    tracker.paused(StopReason.NO_NETWORK)
    assertFalse(tracker.isFetching("a"))
    tracker.paused(null)

    tracker.completed("a")
    assertFalse(tracker.isFetching("a"))

    tracker.autoStarted("b", "Title b")
    assertTrue(tracker.isFetching("b"))
    tracker.autoEnded("b")
    assertFalse(tracker.isFetching("b"))
  }
}
