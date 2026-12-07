package io.github.rosgardius.qolissen.autoplay

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.grakovne.lissen.channel.common.OperationError
import org.grakovne.lissen.channel.common.OperationResult
import org.grakovne.lissen.content.LissenMediaProvider
import org.grakovne.lissen.domain.Book
import org.grakovne.lissen.domain.BookSeries
import org.grakovne.lissen.domain.DetailedItem
import org.grakovne.lissen.domain.LibraryType
import org.grakovne.lissen.domain.SeekTime
import org.grakovne.lissen.persistence.preferences.LibraryPreferences
import org.grakovne.lissen.persistence.preferences.PlaybackPreferences
import org.grakovne.lissen.playback.MainThread
import org.grakovne.lissen.playback.MediaRepository
import org.grakovne.lissen.playback.PlaybackEventBus
import org.grakovne.lissen.playback.PlaybackFixtures.podcast
import org.grakovne.lissen.playback.PlayerConnection
import org.grakovne.lissen.playback.autoskip.AutoSkipConfiguration
import org.grakovne.lissen.playback.autoskip.AutoSkipPreferences
import org.grakovne.lissen.playback.autoskip.PlaybackSteps
import org.grakovne.lissen.playback.service.DefaultTimerActivator
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SeriesAutoplayTest {
  private val series = BookSeries(serialNumber = "2", name = "Saga", id = "saga")

  private fun item(
    id: String,
    series: List<BookSeries> = listOf(this.series),
    libraryType: LibraryType = LibraryType.LIBRARY,
  ): DetailedItem = podcast(id = id).copy(series = series, libraryType = libraryType)

  private fun book(
    id: String,
    sequence: Int,
  ) = Book(id = id, subtitle = null, series = "Saga #$sequence", title = id, author = null)

  @Nested
  inner class NextBook {
    private val mediaChannel = mockk<LissenMediaProvider>()
    private val autoplay = SeriesAutoplay(mockk(relaxed = true), mediaChannel, mockk<LibraryPreferences>(relaxed = true))

    @BeforeEach
    fun setUp() {
      // out of order, as the server may list them
      coEvery { mediaChannel.fetchSeriesItems("lib", "saga", LibraryType.LIBRARY, true) } returns
        OperationResult.Success(listOf(book("b3", 3), book("b1", 1), book("b2", 2)))
      coEvery { mediaChannel.fetchBook(any(), LibraryType.LIBRARY) } answers { OperationResult.Success(item(firstArg())) }
    }

    @Test
    fun `the book after the finished one in series order is fetched`() =
      runTest {
        assertEquals("b2", autoplay.nextBook(item("b1"))?.id)
      }

    @Test
    fun `the last book of a series has no next book`() =
      runTest {
        assertNull(autoplay.nextBook(item("b3")))
      }

    @Test
    fun `a book out of a series has no next book`() =
      runTest {
        assertNull(autoplay.nextBook(item("b1", series = emptyList())))
      }

    @Test
    fun `a podcast has no next book`() =
      runTest {
        assertNull(autoplay.nextBook(item("b1", libraryType = LibraryType.PODCAST)))
      }

    @Test
    fun `no next book when the series or the book can't be fetched`() =
      runTest {
        coEvery { mediaChannel.fetchBook("b2", LibraryType.LIBRARY) } returns OperationResult.Error(OperationError.NetworkError)
        assertNull(autoplay.nextBook(item("b1")))

        coEvery { mediaChannel.fetchSeriesItems(any(), any(), any(), any()) } returns OperationResult.Error(OperationError.NetworkError)
        assertNull(autoplay.nextBook(item("b1")))
      }
  }

  @Nested
  inner class OnEnded {
    private val player = FakePlayer()
    private val preferences = mockk<PlaybackPreferences>(relaxed = true)
    private val autoSkipPreferences = mockk<AutoSkipPreferences>(relaxed = true)
    private val autoplay = mockk<SeriesAutoplay>(relaxed = true)
    private lateinit var repository: MediaRepository

    private val finished = item("b1")
    private val next = item("b2")

    @BeforeEach
    fun setUp() {
      Dispatchers.setMain(UnconfinedTestDispatcher())

      every { preferences.getPlaybackSpeed() } returns 1f
      every { preferences.getSeekTime() } returns SeekTime.Default
      every { autoSkipPreferences.get(any()) } returns AutoSkipConfiguration.disabled

      repository =
        MediaRepository(
          preferences,
          autoSkipPreferences,
          mockk(relaxed = true),
          PlaybackEventBus(),
          DefaultTimerActivator(preferences),
          player,
          InlineMainThread(),
          PlaybackSteps(),
          autoplay,
        ).apply { ioDispatcher = UnconfinedTestDispatcher() }

      repository.registerPlayingBook(finished)
    }

    @AfterEach
    fun tearDown() {
      Dispatchers.resetMain()
    }

    @Test
    fun `with the setting off the suggestion is offered`() {
      every { autoplay.isEnabled() } returns false

      player.listener.onEnded()

      assertEquals(finished, repository.finishedBook.value)
      coVerify(exactly = 0) { autoplay.nextBook(any()) }
    }

    @Test
    fun `the next book of the series is prepared and played instead of the suggestion`() {
      every { autoplay.isEnabled() } returns true
      coEvery { autoplay.nextBook(finished) } returns next

      player.listener.onEnded()

      assertNull(repository.finishedBook.value)
      assertEquals(next, repository.playingBook.value)
      assertFalse(repository.isPlaybackReady.value)
      verify { autoplay.advanced(finished, next) }
    }

    @Test
    fun `the suggestion is offered when there is no next book`() {
      every { autoplay.isEnabled() } returns true
      coEvery { autoplay.nextBook(finished) } returns null

      player.listener.onEnded()

      assertEquals(finished, repository.finishedBook.value)
      assertEquals(finished, repository.playingBook.value)
    }

    @Test
    fun `nothing happens when the user started playing meanwhile`() {
      every { autoplay.isEnabled() } returns true
      coEvery { autoplay.nextBook(finished) } coAnswers {
        player.listener.onIsPlayingChanged(true)
        next
      }

      player.listener.onEnded()

      assertNull(repository.finishedBook.value)
      assertEquals(finished, repository.playingBook.value)
      verify(exactly = 0) { autoplay.advanced(any(), any()) }
    }
  }

  private class FakePlayer : PlayerConnection {
    lateinit var listener: PlayerConnection.Listener

    override val isConnected = true
    override val isPlaying = false
    override val currentMediaItemIndex = 0
    override val currentPositionMs = 0L

    override fun connect(
      listener: PlayerConnection.Listener,
      onConnected: () -> Unit,
    ) {
      this.listener = listener
      onConnected()
    }

    override fun whenConnected(action: () -> Unit) = action()

    override fun play(speed: Float) = Unit

    override fun pause() = Unit

    override fun seekTo(
      mediaItemIndex: Int,
      positionMs: Long,
    ) = Unit

    override fun setPlaybackSpeed(speed: Float) = Unit

    override fun clear() = Unit

    override fun release() = Unit
  }

  private class InlineMainThread : MainThread {
    override fun run(action: () -> Unit) = action()

    override fun postDelayed(
      runnable: Runnable,
      delayMs: Long,
    ) = Unit

    override fun cancel(runnable: Runnable) = Unit
  }
}
