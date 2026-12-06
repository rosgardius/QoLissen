package io.github.rosgardius.qolissen.downloads

import org.grakovne.lissen.channel.common.OperationError
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import kotlin.random.Random

class DownloadStopsTest {
  @Test
  fun `http codes tell a book failure from a server failure`() {
    assertEquals(StopReason.UNAUTHORIZED, DownloadStops.ofHttp(401, hasNetwork = true))
    assertEquals(StopReason.BOOK_FAILED, DownloadStops.ofHttp(403, hasNetwork = true))
    assertEquals(StopReason.BOOK_FAILED, DownloadStops.ofHttp(404, hasNetwork = true))
    assertEquals(StopReason.BOOK_FAILED, DownloadStops.ofHttp(499, hasNetwork = true))
    assertEquals(StopReason.SERVER_UNREACHABLE, DownloadStops.ofHttp(408, hasNetwork = true))
    assertEquals(StopReason.SERVER_UNREACHABLE, DownloadStops.ofHttp(429, hasNetwork = true))
    assertEquals(StopReason.SERVER_UNREACHABLE, DownloadStops.ofHttp(500, hasNetwork = true))
    assertEquals(StopReason.SERVER_UNREACHABLE, DownloadStops.ofHttp(503, hasNetwork = true))
    assertEquals(StopReason.NO_NETWORK, DownloadStops.ofHttp(502, hasNetwork = false))
  }

  @Test
  fun `a failed read waits for the server or for a network`() {
    assertEquals(StopReason.SERVER_UNREACHABLE, DownloadStops.ofRead(hasNetwork = true))
    assertEquals(StopReason.NO_NETWORK, DownloadStops.ofRead(hasNetwork = false))
  }

  @Test
  fun `a full storage stops the queue, another write failure fails the book`() {
    val enospc = IOException("write failed", IOException("write failed: ENOSPC (No space left on device)"))

    assertEquals(StopReason.NO_SPACE, DownloadStops.ofWrite(enospc))
    assertEquals(StopReason.NO_SPACE, DownloadStops.ofWrite(IOException("No space left on device")))
    assertEquals(StopReason.BOOK_FAILED, DownloadStops.ofWrite(IOException("write failed: EIO (I/O error)")))
  }

  @Test
  fun `api errors map to the same reasons`() {
    assertEquals(StopReason.SERVER_UNREACHABLE, DownloadStops.ofApi(OperationError.NetworkError, hasNetwork = true))
    assertEquals(StopReason.NO_NETWORK, DownloadStops.ofApi(OperationError.NetworkError, hasNetwork = false))
    assertEquals(StopReason.SERVER_UNREACHABLE, DownloadStops.ofApi(OperationError.InternalError, hasNetwork = true))
    assertEquals(StopReason.UNAUTHORIZED, DownloadStops.ofApi(OperationError.Unauthorized, hasNetwork = true))
    assertEquals(StopReason.UNAUTHORIZED, DownloadStops.ofApi(OperationError.MissingCredentialsHost, hasNetwork = true))
    assertEquals(StopReason.BOOK_FAILED, DownloadStops.ofApi(OperationError.NotFoundError, hasNetwork = true))
  }

  @Test
  fun `only network and server stops are waited out, only login and storage stop the queue`() {
    assertEquals(
      listOf(StopReason.NO_NETWORK, StopReason.SERVER_UNREACHABLE),
      StopReason.entries.filter { it.transient },
    )
    assertEquals(
      listOf(StopReason.UNAUTHORIZED, StopReason.NO_SPACE),
      StopReason.entries.filter { it.stopsQueue },
    )
  }

  @Test
  fun `local servers are told by address`() {
    listOf(
      "http://192.168.0.5:13378",
      "http://10.0.2.2:13380/abs",
      "https://172.16.0.1",
      "https://172.31.255.255",
      "http://127.0.0.1",
      "http://169.254.1.1",
      "http://localhost:8080",
      "http://nas.local",
      "http://abs.lan",
      "http://[fd00::1]:80",
      "http://[::1]",
    ).forEach { assertTrue(isLocalServer(it), it) }

    listOf(
      "https://abs.example.com",
      "http://172.32.0.1",
      "http://172.15.0.1",
      "http://192.169.0.1",
      "http://8.8.8.8",
      "http://[2001:db8::1]",
      "http://fd00.example.com",
      "not a url",
    ).forEach { assertFalse(isLocalServer(it), it) }
  }

  @Test
  fun `backoff doubles from 5 seconds to 120 within 20 percent, and starts over on reset`() {
    val backoff = Backoff(Random(1))
    val expected = listOf(5_000L, 10_000L, 20_000L, 40_000L, 80_000L, 120_000L, 120_000L)

    repeat(50) {
      backoff.reset()
      expected.forEach { base ->
        val delay = backoff.next()
        assertTrue(delay in (base * 0.8).toLong()..(base * 1.2).toLong(), "$delay for $base")
      }
    }

    val spread = List(200) { Backoff(Random(it)).next() }
    assertTrue(spread.min() < 4_300 && spread.max() > 5_700, "jitter spans the range: ${spread.min()}..${spread.max()}")
  }

  @Test
  fun `the resume job asks at once, then after 15, 30 and 60 minutes`() {
    val minutes = (0..5).map { DownloadResumeJobs.resumeDelayMs(it) / 60_000 }

    assertEquals(listOf(0L, 15L, 30L, 60L, 60L, 60L), minutes)
  }
}
