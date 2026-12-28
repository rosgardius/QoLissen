package io.github.rosgardius.qolissen.downloads

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.grakovne.lissen.content.cache.persistent.dao.CachedBookDao
import org.grakovne.lissen.content.cache.persistent.entity.MediaProgressEntity
import org.grakovne.lissen.domain.MediaProgress
import org.grakovne.lissen.playback.PlaybackFixtures.podcast
import org.junit.jupiter.api.Test

/** A book is recorded with the progress it had when its download began; it may have been listened to since. */
class DownloadKeepsProgressTest {
  private val dao =
    mockk<CachedBookDao>(relaxed = true) {
      coEvery { fetchCachedBook(any()) } returns null
      coEvery { upsertCachedBook(any(), any(), any()) } coAnswers { callOriginal() }
    }

  private val book = podcast(progress = MediaProgress(currentTime = 10.0, isFinished = false, lastUpdate = 100L))

  @Test
  fun `a newer position on the device stays`() {
    record(onDevice = MediaProgressEntity("podcast", 90.0, false, 200L))

    coVerify(exactly = 0) { dao.upsertMediaProgress(any()) }
  }

  @Test
  fun `an older position gives way`() {
    record(onDevice = MediaProgressEntity("podcast", 5.0, false, 50L))

    coVerify(exactly = 1) { dao.upsertMediaProgress(MediaProgressEntity("podcast", 10.0, false, 100L)) }
  }

  @Test
  fun `a book without a position on the device gets the fetched one`() {
    record(onDevice = null)

    coVerify(exactly = 1) { dao.upsertMediaProgress(MediaProgressEntity("podcast", 10.0, false, 100L)) }
  }

  private fun record(onDevice: MediaProgressEntity?) =
    runBlocking {
      coEvery { dao.fetchMediaProgress(any<String>()) } returns onDevice
      dao.upsertCachedBook(book, emptyList(), emptyList())
    }
}
