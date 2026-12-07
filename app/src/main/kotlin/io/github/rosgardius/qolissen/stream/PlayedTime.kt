package io.github.rosgardius.qolissen.stream

/** How long the book in the player has played since it was opened; another book starts the count anew. */
internal class PlayedTime(
  private val now: () -> Long,
) {
  private var bookId: String? = null
  private var playedMs = 0L
  private var since: Long? = null

  @Synchronized
  fun update(
    bookId: String?,
    playing: Boolean,
  ) {
    val time = now()
    since?.let { playedMs += time - it }

    if (bookId != this.bookId) {
      this.bookId = bookId
      playedMs = 0
    }

    since = if (playing && bookId != null) time else null
  }

  @Synchronized
  fun playedMs(bookId: String): Long {
    if (bookId != this.bookId) return 0
    return playedMs + (since?.let { now() - it } ?: 0)
  }
}
