package io.github.rosgardius.qolissen.finished

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.grakovne.lissen.channel.audiobookshelf.common.api.AudioBookShelfApiService
import org.grakovne.lissen.channel.audiobookshelf.common.api.AudioBookshelfRepository
import org.grakovne.lissen.channel.audiobookshelf.common.model.MediaProgressResponse
import org.grakovne.lissen.channel.audiobookshelf.common.model.user.UserResponse
import org.grakovne.lissen.channel.common.OperationError
import org.grakovne.lissen.channel.common.OperationResult
import org.grakovne.lissen.content.LissenMediaProvider
import org.grakovne.lissen.content.cache.persistent.api.CachedBookRepository
import org.grakovne.lissen.content.cache.persistent.dao.CachedBookDao
import org.grakovne.lissen.content.cache.persistent.dao.CachedFinishedMarkDao
import org.grakovne.lissen.content.cache.persistent.entity.CachedFinishedMarkEntity
import org.grakovne.lissen.domain.Book
import org.grakovne.lissen.domain.FinishedMarkSyncState
import org.grakovne.lissen.domain.MediaProgress
import org.grakovne.lissen.playback.MediaRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class FinishedMarksTest {
  private val api = mockk<AudioBookShelfApiService>()
  private val repository = mockk<AudioBookshelfRepository>()
  private val mediaProvider = mockk<LissenMediaProvider>()
  private val cachedBooks = mockk<CachedBookRepository>()
  private val books = mockk<CachedBookDao>(relaxed = true)
  private val ownMarks = mockk<CachedFinishedMarkDao>(relaxed = true)
  private val player = mockk<MediaRepository>()

  private val marks = FinishedMarks(api, repository, mediaProvider, cachedBooks, books, ownMarks, player)

  @BeforeEach
  fun setUp() {
    every { player.playingBook } returns MutableStateFlow(null)
    coEvery { cachedBooks.fetchMediaProgress(any()) } returns null
    coEvery { ownMarks.fetchByLibraryItemId(any()) } returns null
    coEvery { api.makeRequest<Unit>(any()) } returns OperationResult.Success(Unit)
    serverHas()
  }

  @Test
  fun `a marked book keeps its newest position on the device`() =
    runTest {
      serverHas(progress("a", 100.0, finished = false, at = 1))
      coEvery { cachedBooks.fetchMediaProgress("a") } returns MediaProgress(250.0, false, 2)

      assertEquals(FinishedMarks.Outcome.Marked(1), marks.markBook("a"))

      coVerify { books.upsertMediaProgress(match { it.bookId == "a" && it.currentTime == 250.0 && it.isFinished }) }
      assertEquals(setOf("a"), marks.leftRecent.value)
    }

  @Test
  fun `the card that asked is not dropped twice`() =
    runTest {
      marks.markBook("a", fromCard = true)

      assertEquals(emptySet<String>(), marks.leftRecent.value)
    }

  @Test
  fun `only the unfinished books of a series are marked`() =
    runTest {
      serverHas(progress("a", 100.0, finished = true, at = 1))
      coEvery { mediaProvider.fetchSeriesItems("lib", "s", any(), true) } returns
        OperationResult.Success(listOf(book("a"), book("b"), book("c")))

      assertEquals(FinishedMarks.Outcome.Marked(2), marks.markSeries("lib", "s"))

      coVerify(exactly = 1) { api.makeRequest<Unit>(any()) }
      coVerify(exactly = 0) { books.upsertMediaProgress(match { it.bookId == "a" }) }
      coVerify { books.upsertMediaProgress(match { it.bookId == "b" && it.currentTime == 0.0 && it.isFinished }) }
    }

  @Test
  fun `a finished series asks the server for nothing`() =
    runTest {
      serverHas(progress("a", 100.0, finished = true, at = 1))
      coEvery { mediaProvider.fetchSeriesItems("lib", "s", any(), true) } returns OperationResult.Success(listOf(book("a")))

      assertEquals(FinishedMarks.Outcome.NothingToDo, marks.markSeries("lib", "s"))

      coVerify(exactly = 0) { api.makeRequest<Unit>(any()) }
    }

  @Test
  fun `the device keeps its progress when the server refuses`() =
    runTest {
      coEvery { api.makeRequest<Unit>(any()) } returns OperationResult.Error(OperationError.NetworkError)

      assertEquals(FinishedMarks.Outcome.Failed, marks.markBook("a"))

      coVerify(exactly = 0) { books.upsertMediaProgress(any()) }
      assertEquals(emptySet<String>(), marks.leftRecent.value)
    }

  @Test
  fun `a mark dropped in the player does not undo a later one`() =
    runTest {
      coEvery { ownMarks.fetchByLibraryItemId("a") } returns dropped

      marks.markBook("a")

      coVerify { ownMarks.delete("a", FinishedMarkSyncState.PENDING_DELETE) }
      coVerify(exactly = 0) { ownMarks.upsert(any()) }
    }

  @Test
  fun `a mark dropped in the player stays when the server refuses`() =
    runTest {
      coEvery { ownMarks.fetchByLibraryItemId("a") } returns dropped
      coEvery { api.makeRequest<Unit>(any()) } returns OperationResult.Error(OperationError.NetworkError)

      marks.markBook("a")

      coVerify { ownMarks.upsert(dropped) }
    }

  @Test
  fun `a book listened to again after the end counts as unfinished`() {
    val positions =
      unfinishedPositions(
        itemIds = listOf("a", "b"),
        remote = mapOf("a" to MediaProgress(900.0, true, 1), "b" to MediaProgress(900.0, true, 5)),
        local = mapOf("a" to MediaProgress(30.0, false, 2), "b" to MediaProgress(30.0, false, 2)),
      )

    assertEquals(mapOf("a" to 30.0), positions)
  }

  private val dropped = CachedFinishedMarkEntity("a", 100.0, 900.0, 1, FinishedMarkSyncState.PENDING_DELETE)

  private fun serverHas(vararg progress: MediaProgressResponse) {
    coEvery { repository.fetchUserInfoResponse() } returns OperationResult.Success(UserResponse(progress.toList()))
  }

  private fun progress(
    id: String,
    position: Double,
    finished: Boolean,
    at: Long,
  ) = MediaProgressResponse(
    libraryItemId = id,
    episodeId = null,
    currentTime = position,
    isFinished = finished,
    lastUpdate = at,
    progress = 0.5,
  )

  private fun book(id: String) = Book(id = id, subtitle = null, series = "Saga", title = id, author = null)
}
