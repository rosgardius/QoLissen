package io.github.rosgardius.qolissen.stream

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.UnknownHostException

class StreamRetryPolicyTest {
  private var time = 0L
  private val policy = StreamRetryPolicy { time }
  private val spec = DataSpec(mockk<Uri>(relaxed = true))

  private fun lost() =
    HttpDataSource.HttpDataSourceException(UnknownHostException(), spec, 0, HttpDataSource.HttpDataSourceException.TYPE_OPEN)

  private fun status(code: Int) = HttpDataSource.InvalidResponseCodeException(code, null, null, emptyMap(), spec, ByteArray(0))

  private fun info(
    error: IOException,
    count: Int,
    task: Long = 1,
  ) = LoadErrorInfo(
    LoadEventInfo(task, spec, 0),
    MediaLoadData(C.DATA_TYPE_MEDIA),
    error,
    count,
  )

  @Test
  fun `a lost network, a busy or failing server are waited out, other answers are not`() {
    assertTrue(StreamRetryPolicy.isNetworkError(lost()))
    assertTrue(StreamRetryPolicy.isNetworkError(status(408)))
    assertTrue(StreamRetryPolicy.isNetworkError(status(429)))
    assertTrue(StreamRetryPolicy.isNetworkError(status(500)))
    assertTrue(StreamRetryPolicy.isNetworkError(status(503)))
    assertFalse(StreamRetryPolicy.isNetworkError(status(401)))
    assertFalse(StreamRetryPolicy.isNetworkError(status(404)))
    assertFalse(StreamRetryPolicy.isNetworkError(status(499)))
    assertFalse(StreamRetryPolicy.isNetworkError(IOException()))
    assertFalse(StreamRetryPolicy.isNetworkError(HttpDataSource.CleartextNotPermittedException(IOException(), spec)))
  }

  @Test
  fun `the loader never gives up on its own`() {
    assertEquals(Int.MAX_VALUE, policy.getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA))
  }

  @Test
  fun `a lost network is retried with a growing delay for ten minutes since the first error`() {
    assertEquals(1_000, policy.getRetryDelayMsFor(info(lost(), 1)))
    assertEquals(2_000, policy.getRetryDelayMsFor(info(lost(), 2)))
    assertEquals(4_000, policy.getRetryDelayMsFor(info(lost(), 3)))
    assertEquals(5_000, policy.getRetryDelayMsFor(info(lost(), 4)))
    assertEquals(5_000, policy.getRetryDelayMsFor(info(lost(), 100)))

    time = StreamRetryPolicy.WAIT_MS - 1
    assertEquals(5_000, policy.getRetryDelayMsFor(info(lost(), 101)))
    time = StreamRetryPolicy.WAIT_MS
    assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(info(lost(), 102)))
  }

  @Test
  fun `a load that made progress starts a new series, and so does another load`() {
    policy.getRetryDelayMsFor(info(lost(), 1))
    time = 1_000
    policy.getRetryDelayMsFor(info(lost(), 1, task = 2))

    // task 1 loaded something: its count starts anew
    time = StreamRetryPolicy.WAIT_MS - 1
    assertEquals(1_000, policy.getRetryDelayMsFor(info(lost(), 1)))

    time = StreamRetryPolicy.WAIT_MS + 1_000
    assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(info(lost(), 5, task = 2)))
    assertEquals(5_000, policy.getRetryDelayMsFor(info(lost(), 5)))
  }

  @Test
  fun `other errors fail after three retries`() {
    assertEquals(1_000, policy.getRetryDelayMsFor(info(status(404), 2)))
    assertEquals(2_000, policy.getRetryDelayMsFor(info(status(404), 3)))
    assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(info(status(404), 4)))
    assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(info(ParserException.createForMalformedContainer(null, null), 1)))
  }
}
