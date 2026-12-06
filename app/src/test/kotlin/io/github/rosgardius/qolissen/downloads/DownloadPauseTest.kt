package io.github.rosgardius.qolissen.downloads

import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

class DownloadPauseTest {
  private var network = true
  private var generation = 0L

  private fun TestScope.pause() = DownloadPause({ network }, { generation }, { testScheduler.currentTime }, Random(0))

  private fun stop(reason: StopReason): Nothing = throw DownloadStopped(reason, "test")

  @Test
  fun `without a network it waits for one however long it takes`() =
    runTest {
      network = false
      val pause = pause()
      val waiting = async { pause.await(StopReason.NO_NETWORK, Backoff(Random(0))) }

      advanceTimeBy(60 * 60 * 1000L)
      assertFalse(waiting.isCompleted)
      assertEquals(StopReason.NO_NETWORK, pause.reason.value)

      network = true
      generation++
      advanceTimeBy(1_001)

      assertTrue(waiting.await())
      assertEquals(StopReason.NO_NETWORK, pause.reason.value)

      pause.progressed()
      assertNull(pause.reason.value)
    }

  @Test
  fun `an unreachable server is retried after the backoff`() =
    runTest {
      val pause = pause()
      val waiting = async { pause.await(StopReason.SERVER_UNREACHABLE, Backoff(Random(0))) }

      advanceTimeBy(3_900)
      assertFalse(waiting.isCompleted)
      assertEquals(StopReason.SERVER_UNREACHABLE, pause.reason.value)

      advanceTimeBy(2_200)
      assertTrue(waiting.isCompleted)
      assertTrue(waiting.await())
    }

  @Test
  fun `a change of network cuts the backoff short and starts it over`() =
    runTest {
      val pause = pause()
      val backoff = Backoff(Random(0))
      repeat(5) { backoff.next() }
      val waiting = async { pause.await(StopReason.SERVER_UNREACHABLE, backoff) }

      advanceTimeBy(10_000)
      assertFalse(waiting.isCompleted)

      generation++
      advanceTimeBy(1_001)

      assertTrue(waiting.isCompleted)
      assertTrue(backoff.next() < 6_000)
    }

  @Test
  fun `a network lost while waiting for the server waits for the network`() =
    runTest {
      val pause = pause()
      val waiting = async { pause.await(StopReason.SERVER_UNREACHABLE, Backoff(Random(0))) }

      runCurrent()
      network = false
      advanceTimeBy(60_000)

      assertFalse(waiting.isCompleted)
      assertEquals(StopReason.NO_NETWORK, pause.reason.value)

      network = true
      advanceTimeBy(1_001)

      assertTrue(waiting.isCompleted)
    }

  @Test
  fun `the attempt runs until it ends, and a book failure ends it at once`() =
    runTest {
      val pause = pause()
      var calls = 0

      val done =
        pause.retrying {
          if (++calls < 3) stop(StopReason.SERVER_UNREACHABLE)
          // the retry runs with the pause still shown, until a byte arrives
          assertEquals(StopReason.SERVER_UNREACHABLE, pause.reason.value)
        }
      assertNull(done)
      assertEquals(3, calls)
      assertNull(pause.reason.value)

      calls = 0
      val failed = pause.retrying { calls++.also { stop(StopReason.BOOK_FAILED) } }
      assertEquals(StopReason.BOOK_FAILED, failed)
      assertEquals(1, calls)

      calls = 0
      val full = pause.retrying { calls++.also { stop(StopReason.NO_SPACE) } }
      assertEquals(StopReason.NO_SPACE, full)
      assertEquals(1, calls)
    }

  @Test
  fun `a rejected login is tried once more, and again only after progress`() =
    runTest {
      val pause = pause()
      var calls = 0

      val rejected = pause.retrying { calls++.also { stop(StopReason.UNAUTHORIZED) } }
      assertEquals(StopReason.UNAUTHORIZED, rejected)
      assertEquals(2, calls)

      calls = 0
      val renewed =
        pause.retrying {
          calls++
          when (calls) {
            1 -> stop(StopReason.UNAUTHORIZED)
            2 -> pause.progressed().also { stop(StopReason.UNAUTHORIZED) }
          }
        }
      assertNull(renewed)
      assertEquals(3, calls)
    }

  @Test
  fun `waiting gives up after 6 hours without a byte`() =
    runTest {
      val pause = pause()
      var calls = 0

      val result = pause.retrying { calls++.also { stop(StopReason.SERVER_UNREACHABLE) } }

      assertEquals(StopReason.SERVER_UNREACHABLE, result)
      assertTrue(testScheduler.currentTime >= DownloadPause.MAX_WAIT_MS, "${testScheduler.currentTime}")
      assertTrue(testScheduler.currentTime < DownloadPause.MAX_WAIT_MS + 2_000, "${testScheduler.currentTime}")
      assertTrue(calls > 100, "$calls")
    }

  @Test
  fun `progress starts the 6 hours anew`() =
    runTest {
      val pause = pause()
      var nextByteAt = HOURS_5

      // a byte every 5 hours between failures, for 12 hours
      val result =
        pause.retrying {
          if (testScheduler.currentTime >= nextByteAt) {
            pause.progressed()
            nextByteAt += HOURS_5
          }
          if (testScheduler.currentTime < 2 * DownloadPause.MAX_WAIT_MS) stop(StopReason.SERVER_UNREACHABLE)
        }

      assertNull(result)
      assertTrue(testScheduler.currentTime > DownloadPause.MAX_WAIT_MS, "${testScheduler.currentTime}")
    }

  private companion object {
    const val HOURS_5 = 5 * 60 * 60 * 1000L
  }
}
