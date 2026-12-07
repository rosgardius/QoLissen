package io.github.rosgardius.qolissen.downloads

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/** The progress of one run of downloads, as the notification shows it. Automatic downloads count in the speed only. */
data class DownloadProgress(
  val state: State,
  /** The book being fetched, N of [bookCount]; books that failed or were cancelled are not counted. */
  val bookIndex: Int,
  val bookCount: Int,
  val title: String?,
  /** Of the requested chapters of every book: what was on disk before the run, and what the run fetched. */
  val doneBytes: Long,
  /** Null while the size of some book is not known. */
  val totalBytes: Long?,
  /** Over the last [DownloadTracker.SPEED_WINDOW_MS]; null while there is too little to tell, paused or waiting. */
  val bytesPerSecond: Long?,
  /** The book of the queue being fetched, or next to be; null when only the automatic download runs. */
  val itemId: String? = null,
  /** The book counted whole, as [doneBytes] counts the queue. */
  val bookDoneBytes: Long = 0,
  /** Null while the size of the book is not known. */
  val bookTotalBytes: Long? = null,
) {
  sealed interface State {
    data object Running : State

    data class Paused(
      val reason: StopReason,
    ) : State

    /** The service stopped with the queue kept. */
    data object Waiting : State
  }

  val percent: Int?
    get() =
      totalBytes?.let { total ->
        if (total <= 0) 100 else (doneBytes.coerceAtMost(total) * 100 / total).toInt()
      }
}

/** What a download of a book takes: its requested chapters, the part of them already on disk and the rest. */
data class BookBytes(
  val onDisk: Long,
  val missing: Long,
)

/**
 * The single source of download progress. A book counts whole: the bytes of its requested chapters, the part on disk
 * done from the start, known from the planner before its turn and measured anew when it starts. A retry only narrows
 * the total. The percentage goes back only when books are added: a book that ends, fails or is cancelled keeps the
 * bytes it has as its total, so its unfetched rest leaves the sum.
 */
@Singleton
class DownloadTracker internal constructor(
  private val now: () -> Long,
) {
  @Inject
  constructor() : this(SystemClock::elapsedRealtime)

  private enum class Status { QUEUED, RUNNING, DONE, DROPPED }

  private class Book(
    val key: String,
    var title: String?,
    var total: Long? = null,
    var done: Long = 0,
    var status: Status = Status.QUEUED,
  )

  private val books = LinkedHashMap<String, Book>()
  private val autoTitles = LinkedHashMap<String, String>()
  private var paused: StopReason? = null
  private var waiting = false
  private val received = AtomicLong()
  private val samples = ArrayDeque<Pair<Long, Long>>()

  private val _progress = MutableStateFlow<DownloadProgress?>(null)

  /** Every byte received since the process started, automatic downloads included. */
  val receivedBytes: Long
    get() = received.get()

  /** Null when no download runs or waits. */
  val progress: StateFlow<DownloadProgress?> = _progress.asStateFlow()

  /** A book the user queued; a new request for it starts it anew under its new [key]. */
  fun queued(
    itemId: String,
    key: String,
  ) = change {
    books.remove(itemId)
    books[itemId] = Book(key, title = null)
  }

  /** What the book will take, known before its turn. */
  fun sized(
    itemId: String,
    key: String,
    title: String,
    bytes: BookBytes?,
  ) = change {
    val book = books[itemId]?.takeIf { it.key == key && it.status == Status.QUEUED } ?: return@change
    book.title = title
    book.done = bytes?.onDisk ?: 0
    book.total = bytes?.let { it.onDisk + it.missing }
  }

  /**
   * An attempt at the book began. The first one measures the book anew; a retry adds what it still fetches to what the
   * book has, and may only narrow what was known.
   */
  fun started(
    itemId: String,
    title: String,
    bytes: BookBytes?,
  ) = change {
    val book = books[itemId]?.takeIf { it.status == Status.QUEUED || it.status == Status.RUNNING } ?: return@change
    val first = book.status == Status.QUEUED
    book.title = title
    book.status = Status.RUNNING

    if (bytes == null) return@change

    if (first) {
      book.done = bytes.onDisk
      book.total = bytes.onDisk + bytes.missing
    } else {
      val total = book.done + bytes.missing
      book.total = minOf(total, book.total ?: total)
    }
  }

  /** Called for every chunk read, from the download threads. */
  fun received(
    itemId: String,
    bytes: Long,
  ) {
    received.addAndGet(bytes)

    synchronized(this) {
      val book = books[itemId]?.takeIf { it.status == Status.RUNNING } ?: return
      // a file fetched anew after its part was dropped reads more than was planned
      book.done = (book.done + bytes).let { done -> book.total?.let { minOf(done, it) } ?: done }
    }
  }

  fun completed(itemId: String) = end(itemId, null, Status.DONE)

  fun failed(itemId: String) = end(itemId, null, Status.DROPPED)

  /** The job with [key] is over: a book it did not finish was cancelled or torn down. */
  fun ended(
    itemId: String,
    key: String,
  ) = end(itemId, key, Status.DROPPED)

  fun autoStarted(
    itemId: String,
    title: String,
  ) = change { autoTitles[itemId] = title }

  fun autoEnded(itemId: String) = change { autoTitles.remove(itemId) }

  /** Whether files of the book are being fetched now: by its attempt in the queue or by the automatic download. */
  fun isFetching(itemId: String): Boolean =
    synchronized(this) {
      autoTitles.containsKey(itemId) || (paused == null && books[itemId]?.status == Status.RUNNING)
    }

  fun paused(reason: StopReason?) =
    change {
      paused = reason
      if (reason != null) samples.clear()
    }

  /** The service stopped with the queue kept. */
  fun waiting() =
    change {
      waiting = true
      samples.clear()
    }

  /** Takes a speed sample and publishes; called once a second while the service runs. */
  fun tick() =
    change {
      val time = now()
      samples.addLast(time to received.get())
      while (samples.size > 1 && samples[1].first <= time - SPEED_WINDOW_MS) samples.removeFirst()
    }

  fun reset() =
    synchronized(this) {
      books.clear()
      autoTitles.clear()
      paused = null
      waiting = false
      samples.clear()
      _progress.value = null
    }

  private fun end(
    itemId: String,
    key: String?,
    status: Status,
  ) = change {
    val book = books[itemId] ?: return@change
    if (key != null && book.key != key) return@change
    if (book.status == Status.DONE || book.status == Status.DROPPED) return@change

    book.status = status
    book.total = book.done
  }

  private inline fun change(block: () -> Unit) =
    synchronized(this) {
      block()
      val active = books.isNotEmpty() || autoTitles.isNotEmpty() || waiting
      _progress.value = if (active) snapshot() else null
    }

  private fun snapshot(): DownloadProgress {
    val counted = books.entries.filter { it.value.status != Status.DROPPED }
    val doneCount = counted.count { it.value.status == Status.DONE }
    val currentEntry =
      counted.firstOrNull { it.value.status == Status.RUNNING } ?: counted.firstOrNull { it.value.status == Status.QUEUED }
    val current = currentEntry?.value

    return DownloadProgress(
      state =
        when {
          waiting -> DownloadProgress.State.Waiting
          paused != null -> DownloadProgress.State.Paused(paused!!)
          else -> DownloadProgress.State.Running
        },
      bookIndex = if (doneCount < counted.size) doneCount + 1 else doneCount,
      bookCount = counted.size,
      title = current?.title ?: autoTitles.values.firstOrNull(),
      doneBytes = books.values.sumOf { it.done },
      totalBytes = if (books.values.any { it.total == null }) null else books.values.sumOf { it.total ?: 0 },
      bytesPerSecond = speed(),
      itemId = currentEntry?.key,
      bookDoneBytes = current?.done ?: 0,
      bookTotalBytes = current?.total,
    )
  }

  private fun speed(): Long? {
    if (waiting || paused != null || samples.size < 2) return null

    val (firstTime, firstBytes) = samples.first()
    val (lastTime, lastBytes) = samples.last()
    val elapsed = lastTime - firstTime

    return if (elapsed < MIN_SPEED_SPAN_MS) null else (lastBytes - firstBytes) * 1000 / elapsed
  }

  companion object {
    const val SPEED_WINDOW_MS = 5_000L
    private const val MIN_SPEED_SPAN_MS = 2_000L
  }
}
