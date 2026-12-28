package io.github.rosgardius.qolissen.recent

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.grakovne.lissen.channel.audiobookshelf.common.api.AudioBookShelfApiService
import org.grakovne.lissen.channel.audiobookshelf.common.model.MediaProgressResponse
import org.grakovne.lissen.channel.common.OperationError
import org.grakovne.lissen.channel.common.OperationResult
import org.grakovne.lissen.content.cache.persistent.api.OfflineSessionRepository
import org.grakovne.lissen.content.cache.persistent.dao.CachedBookDao
import org.grakovne.lissen.content.cache.persistent.dao.CachedFinishedMarkDao
import org.grakovne.lissen.content.cache.persistent.entity.CachedFinishedMarkEntity
import org.grakovne.lissen.domain.FinishedMarkSyncState
import org.grakovne.lissen.playback.MediaRepository
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class ProgressResetTest {
  private val api = mockk<AudioBookShelfApiService>()
  private val books = mockk<CachedBookDao>(relaxed = true)
  private val sessions = mockk<OfflineSessionRepository>(relaxed = true)
  private val ownMarks = mockk<CachedFinishedMarkDao>(relaxed = true)
  private val player = mockk<MediaRepository>()

  private val mark = CachedFinishedMarkEntity("a", 100.0, 900.0, 1, FinishedMarkSyncState.SYNCED)
  private val reset = ProgressReset(api, books, sessions, ownMarks, player)

  @BeforeEach
  fun setUp() {
    every { player.playingBook } returns MutableStateFlow(null)
    coEvery { ownMarks.fetchByLibraryItemId("a") } returns mark
  }

  @Test
  fun `the mark of the player goes with the progress`() =
    runTest {
      coEvery { api.makeRequest<Any>(any()) } returnsMany listOf(OperationResult.Success(progress), OperationResult.Success(Unit))

      assertTrue(reset.reset("a"))

      coVerifyOrder {
        ownMarks.delete("a", FinishedMarkSyncState.SYNCED)
        books.deleteMediaProgress("a")
      }
      coVerify(exactly = 0) { ownMarks.upsert(any()) }
    }

  @Test
  fun `the device keeps its progress and the mark when the server refuses`() =
    runTest {
      coEvery { api.makeRequest<Any>(any()) } returnsMany
        listOf(OperationResult.Success(progress), OperationResult.Error(OperationError.NetworkError))

      assertFalse(reset.reset("a"))

      coVerify { ownMarks.upsert(mark) }
      coVerify(exactly = 0) { books.deleteMediaProgress(any()) }
    }

  private val progress =
    MediaProgressResponse(
      id = "progress",
      libraryItemId = "a",
      episodeId = null,
      currentTime = 100.0,
      isFinished = true,
      lastUpdate = 1,
      progress = 0.5,
    )
}
