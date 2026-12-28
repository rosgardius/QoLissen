package io.github.rosgardius.qolissen.sync

import android.os.Bundle
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.grakovne.lissen.channel.common.OperationError
import org.grakovne.lissen.channel.common.OperationResult
import org.grakovne.lissen.content.LissenMediaProvider
import org.grakovne.lissen.domain.DetailedItem
import org.grakovne.lissen.domain.MediaProgress
import org.grakovne.lissen.domain.PlaybackProgress
import org.grakovne.lissen.domain.PlaybackSession
import org.grakovne.lissen.domain.PlaybackSessionSource
import org.grakovne.lissen.persistence.preferences.SessionPreferences
import org.grakovne.lissen.playback.PlaybackFixtures.chapter
import org.grakovne.lissen.playback.PlaybackFixtures.podcast
import org.grakovne.lissen.playback.PlaybackFixtures.progress
import org.grakovne.lissen.playback.service.PlaybackService.Companion.CHAPTER_START_MS
import org.grakovne.lissen.playback.service.PlaybackSynchronizationService
import org.grakovne.lissen.playback.service.SyncStateStore
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** Listening on another device while this one holds the same book paused. Chapters: 0-30 s, 30-70 s, 70-120 s. */
@OptIn(ExperimentalCoroutinesApi::class)
class ParkedQueueSyncTest {
  private val scheduler = TestCoroutineScheduler()
  private val player = mockk<ExoPlayer>(relaxed = true)
  private val mediaProvider = mockk<LissenMediaProvider>()
  private val sessionPreferences = mockk<SessionPreferences>()
  private val listener = slot<Player.Listener>()
  private val events = mockk<Player.Events>()

  private val item = podcast()
  private val session = PlaybackSession(sessionId = "s1", itemId = item.id, sessionSource = PlaybackSessionSource.REMOTE)
  private val reports = mutableListOf<Double>()

  private var now = 0L
  private var index = 0
  private var positionMs = 10_000L
  private var playWhenReady = false

  private lateinit var service: PlaybackSynchronizationService

  @BeforeEach
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher(scheduler))
    mockkStatic(SystemClock::class)
    every { SystemClock.elapsedRealtime() } answers { now }

    every { player.addListener(capture(listener)) } just Runs
    every { player.currentMediaItem } answers { mediaItem(startMs = item.chapters[index].start.toLong() * 1000) }
    every { player.currentMediaItemIndex } answers { index }
    every { player.currentPosition } answers { positionMs }
    every { player.playWhenReady } answers { playWhenReady }
    every { player.isPlaying } answers { playWhenReady }
    every { player.seekTo(any(), any()) } answers { seek(firstArg(), secondArg()) }
    every { events.contains(any()) } returns true

    every { sessionPreferences.getDeviceId() } returns "device"
    coEvery { mediaProvider.startPlayback(any(), any(), any(), any(), any()) } returns OperationResult.Success(session)
    coEvery { mediaProvider.syncProgress(any(), any(), any(), any(), any()) } answers {
      reports += arg<PlaybackProgress>(3).currentTotalTime
      OperationResult.Success(Unit)
    }
    serverHas(null)

    service =
      PlaybackSynchronizationService(player, mediaProvider, sessionPreferences, SyncStateStore()).apply {
        ioDispatcher = StandardTestDispatcher(scheduler)
      }
    service.startPlaybackSynchronization(item)
  }

  @AfterEach
  fun tearDown() {
    service.cancelSynchronization()
    unmockkStatic(SystemClock::class)
    Dispatchers.resetMain()
  }

  @Test
  fun `a player stopped long after the pause reports nothing`() {
    listenTo(20_000L)
    assertEquals(20.0, reports.last())
    val reported = reports.size

    now += HOUR_MS
    // the player settles a little after the pause
    positionMs -= 90L
    playerEvent()

    assertEquals(reported, reports.size)
  }

  @Test
  fun `a seek of a paused queue is still reported`() {
    listenTo(20_000L)

    seek(0, 5_000L)
    scheduler.runCurrent()

    assertEquals(5.0, reports.last())
  }

  @Test
  fun `playback started long after the pause moves to the server's position and reports no other`() {
    listenTo(20_000L)
    val reported = reports.size
    serverHas(progress(100.0))

    now += HOUR_MS
    play()

    verify(exactly = 1) { player.seekTo(2, 30_000L) }
    assertEquals(reported, reports.size)

    positionMs += 5_000L
    playerEvent()
    assertEquals(105.0, reports.last())
  }

  @Test
  fun `nothing is reported while the server is asked`() {
    listenTo(20_000L)
    val reported = reports.size
    val answer = CompletableDeferred<Unit>()
    coEvery { mediaProvider.fetchBookFromServer(any(), any()) } coAnswers {
      answer.await()
      OperationResult.Success(podcast(progress = progress(20.0)))
    }

    now += HOUR_MS
    play()
    positionMs = 23_000L
    playerEvent()
    assertEquals(reported, reports.size)

    answer.complete(Unit)
    scheduler.runCurrent()

    verify(exactly = 0) { player.seekTo(any(), any()) }
    assertEquals(23.0, reports.last())
  }

  @Test
  fun `a server that does not answer does not hold the reports for long`() {
    listenTo(20_000L)
    val reported = reports.size
    coEvery { mediaProvider.fetchBookFromServer(any(), any()) } coAnswers { CompletableDeferred<Nothing>().await() }

    now += HOUR_MS
    play()
    assertEquals(reported, reports.size)

    scheduler.advanceTimeBy(SERVER_POSITION_TIMEOUT_MS + 1)
    scheduler.runCurrent()

    assertEquals(20.0, reports.last())
    assert(reports.size > reported)
  }

  @Test
  fun `an unreachable server does not stop the reports`() {
    listenTo(20_000L)
    val reported = reports.size
    coEvery { mediaProvider.fetchBookFromServer(any(), any()) } returns OperationResult.Error(OperationError.NetworkError)

    now += HOUR_MS
    play()

    assertEquals(reported + 1, reports.size)
  }

  @Test
  fun `a short pause does not ask the server`() {
    listenTo(20_000L)
    now += 5_000L
    play()

    coVerify(exactly = 0) { mediaProvider.fetchBookFromServer(any(), any()) }
  }

  @Test
  fun `a book opened and left unplayed asks the server too`() {
    serverHas(progress(100.0))

    now += HOUR_MS
    play()

    verify(exactly = 1) { player.seekTo(2, 30_000L) }
    assertEquals(emptyList<Double>(), reports)
  }

  @Test
  fun `a book opened from the device asks the server at once`() {
    service.startPlaybackSynchronization(item.copy(localProvided = true))
    serverHas(progress(100.0))

    play()

    verify(exactly = 1) { player.seekTo(2, 30_000L) }
  }

  @Test
  fun `a chapter opened by the user is kept`() {
    val opened = MediaProgress(currentTime = 10.0, isFinished = false, lastUpdate = 1_000L)
    service.startPlaybackSynchronization(item.copy(localProvided = true, progress = opened))
    serverHas(progress(100.0))

    play()

    verify(exactly = 0) { player.seekTo(any(), any()) }
    assertEquals(10.0, reports.last())
  }

  @Test
  fun `a seek made while the server is asked is kept`() {
    listenTo(20_000L)
    val answer = CompletableDeferred<Unit>()
    coEvery { mediaProvider.fetchBookFromServer(any(), any()) } coAnswers {
      answer.await()
      OperationResult.Success(podcast(progress = progress(100.0)))
    }

    now += HOUR_MS
    play()
    seek(1, 2_000L)
    answer.complete(Unit)
    scheduler.runCurrent()

    verify(exactly = 0) { player.seekTo(any(), any()) }
    assertEquals(32.0, reports.last())
  }

  @Test
  fun `a pause that rewinds does not bring the old position back`() {
    listenTo(20_000L)
    val reported = reports.size
    val answer = CompletableDeferred<Unit>()
    coEvery { mediaProvider.fetchBookFromServer(any(), any()) } coAnswers {
      answer.await()
      OperationResult.Success(podcast(progress = progress(100.0)))
    }

    now += HOUR_MS
    play()
    playWhenReady = false
    seek(0, 15_000L)
    playerEvent()
    answer.complete(Unit)
    scheduler.runCurrent()

    verify(exactly = 1) { player.seekTo(2, 30_000L) }
    assertEquals(reported, reports.size)
  }

  @Test
  fun `a server position in a chapter not on the device is not jumped over`() {
    val partial =
      podcast(
        chapters =
          listOf(
            chapter(id = "c0", index = 0, duration = 30.0, publishedAt = 1L),
            chapter(id = "c1", index = 1, duration = 40.0, publishedAt = 2L, available = false),
            chapter(id = "c2", index = 2, duration = 50.0, publishedAt = 3L),
          ),
      ).copy(localProvided = true)
    service.startPlaybackSynchronization(partial)
    serverHas(progress(50.0))

    play()

    verify(exactly = 0) { player.seekTo(any(), any()) }
  }

  private fun serverHas(progress: MediaProgress?) {
    coEvery { mediaProvider.fetchBookFromServer(any(), any()) } returns OperationResult.Success(podcast(progress = progress))
  }

  /** Plays up to [toMs] of the first chapter and pauses. */
  private fun listenTo(toMs: Long) {
    play()
    now += 10_000L
    positionMs = toMs
    playWhenReady = false
    playerEvent()
  }

  private fun play() {
    playWhenReady = true
    playerEvent()
  }

  private fun playerEvent() {
    listener.captured.onEvents(player, events)
    scheduler.runCurrent()
  }

  private fun seek(
    toIndex: Int,
    toMs: Long,
  ) {
    val from = position()
    index = toIndex
    positionMs = toMs
    listener.captured.onPositionDiscontinuity(from, position(), Player.DISCONTINUITY_REASON_SEEK)
  }

  private fun position() = Player.PositionInfo(null, index, null, null, index, positionMs, positionMs, -1, -1)

  private fun mediaItem(startMs: Long): MediaItem {
    val extras = mockk<Bundle>()
    every { extras.getLong(CHAPTER_START_MS, -1) } returns startMs
    return MediaItem.Builder().setMediaMetadata(MediaMetadata.Builder().setExtras(extras).build()).build()
  }

  private companion object {
    const val HOUR_MS = 3_600_000L
  }
}
