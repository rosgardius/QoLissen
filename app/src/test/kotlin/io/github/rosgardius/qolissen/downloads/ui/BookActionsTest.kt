package io.github.rosgardius.qolissen.downloads.ui

import io.github.rosgardius.qolissen.downloads.ui.BookAction.CANCEL
import io.github.rosgardius.qolissen.downloads.ui.BookAction.DELETE
import io.github.rosgardius.qolissen.downloads.ui.BookAction.DOWNLOAD
import io.github.rosgardius.qolissen.downloads.ui.BookAction.DOWNLOAD_REST
import io.github.rosgardius.qolissen.downloads.ui.BookAction.DOWNLOAD_SERIES
import io.github.rosgardius.qolissen.downloads.ui.BookAction.RESET_PROGRESS
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class BookActionsTest {
  private fun actions(
    queued: Boolean = false,
    cached: Int = 0,
    chapters: Int = 3,
    offline: Boolean = false,
    inSeries: Boolean? = false,
  ) = BookDownloadState(queued, cached, chapters, offline, inSeries).actions

  @Test
  fun `a book not on the device is downloaded`() {
    assertEquals(listOf(DOWNLOAD), actions())
  }

  @Test
  fun `a book partly on the device is downloaded to the end or deleted`() {
    assertEquals(listOf(DOWNLOAD_REST, DELETE), actions(cached = 2))
  }

  @Test
  fun `a whole book is only deleted`() {
    assertEquals(listOf(DELETE), actions(cached = 3))
  }

  @Test
  fun `a queued book is cancelled, and deleted when it has chapters`() {
    assertEquals(listOf(CANCEL), actions(queued = true))
    assertEquals(listOf(CANCEL, DELETE), actions(queued = true, cached = 1))
  }

  @Test
  fun `nothing is downloaded in Downloaded only`() {
    assertEquals(emptyList<BookAction>(), actions(offline = true))
    assertEquals(listOf(DELETE), actions(cached = 2, offline = true))
    assertEquals(listOf(CANCEL), actions(queued = true, offline = true))
  }

  @Test
  fun `a book of a series offers the series after itself`() {
    assertEquals(listOf(DOWNLOAD, DOWNLOAD_SERIES), actions(inSeries = true))
    assertEquals(listOf(CANCEL, DOWNLOAD_SERIES, DELETE), actions(queued = true, cached = 1, inSeries = true))
    assertEquals(listOf(DELETE), actions(cached = 3, inSeries = true, offline = true))
  }

  @Test
  fun `a book whose series is not known yet offers no series`() {
    assertEquals(listOf(DOWNLOAD), actions(inSeries = null))
  }

  @Test
  fun `the snapshot gives each row its own state`() {
    val snapshot = DownloadsSnapshot(queued = setOf("q"), chapters = mapOf("p" to (1 to 3), "w" to (3 to 3)))

    assertEquals(listOf(DOWNLOAD), snapshot.actions(ActionSubject.Book("new", "New", inSeries = false)))
    assertEquals(listOf(DOWNLOAD_REST, DELETE), snapshot.actions(ActionSubject.Book("p", "Part", inSeries = false)))
    assertEquals(listOf(DELETE), snapshot.actions(ActionSubject.Book("w", "Whole", inSeries = false)))
    assertEquals(listOf(CANCEL), snapshot.actions(ActionSubject.Book("q", "Queued", inSeries = false)))
    assertEquals(listOf(DOWNLOAD_SERIES), snapshot.actions(ActionSubject.Series("s", "Saga")))
    assertEquals(emptyList<BookAction>(), snapshot.copy(offline = true).actions(ActionSubject.Series("s", "Saga")))
  }

  @Test
  fun `a card of Continue listening resets its progress last, online only`() {
    val snapshot = DownloadsSnapshot(chapters = mapOf("w" to (3 to 3)))
    val card = ActionSubject.Book("w", "Whole", inSeries = null, continueListening = true)

    assertEquals(listOf(DELETE, RESET_PROGRESS), snapshot.actions(card))
    assertEquals(listOf(DELETE), snapshot.copy(offline = true).actions(card))
    assertEquals(listOf(DELETE), snapshot.actions(card.copy(continueListening = false)))
  }
}
