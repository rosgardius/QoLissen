package io.github.rosgardius.qolissen.stream

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream

class ChunkedDataSourceTest {
  private val data = ByteArray(25) { it.toByte() }
  private val uri = mockk<Uri>(relaxed = true)

  /** Serves [data]; an open-ended request answers the length unless [lengthKnown] is false. */
  private inner class Fake(
    private val lengthKnown: Boolean = true,
  ) : DataSource {
    val opens = mutableListOf<Pair<Long, Long>>()
    private var position = 0L
    private var end = 0L

    override fun addTransferListener(transferListener: TransferListener) {}

    override fun open(dataSpec: DataSpec): Long {
      opens += dataSpec.position to dataSpec.length
      position = dataSpec.position
      end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) data.size.toLong() else dataSpec.position + dataSpec.length
      return when {
        dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
        lengthKnown -> data.size - dataSpec.position
        else -> C.LENGTH_UNSET.toLong()
      }
    }

    override fun read(
      buffer: ByteArray,
      offset: Int,
      length: Int,
    ): Int {
      if (position >= end) return C.RESULT_END_OF_INPUT
      val count = minOf(length.toLong(), end - position).toInt()
      System.arraycopy(data, position.toInt(), buffer, offset, count)
      position += count
      return count
    }

    override fun getUri(): Uri = uri

    override fun close() {}
  }

  private fun readAll(
    source: DataSource,
    spec: DataSpec,
  ): Pair<Long, ByteArray> {
    val length = source.open(spec)
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(7)
    while (true) {
      val read = source.read(buffer, 0, buffer.size)
      if (read == C.RESULT_END_OF_INPUT) break
      out.write(buffer, 0, read)
    }
    source.close()
    return length to out.toByteArray()
  }

  @Test
  fun `an open-ended read goes in pieces after an open-ended first one, and gives the whole length`() {
    val fake = Fake()
    val (length, bytes) = readAll(ChunkedDataSource(fake, chunk = 10), DataSpec(uri, 3, C.LENGTH_UNSET.toLong()))

    assertEquals(22, length)
    assertArrayEquals(data.copyOfRange(3, 25), bytes)
    assertEquals(listOf(3L to -1L, 13L to 10L, 23L to 2L), fake.opens)
  }

  @Test
  fun `a request with a length and a file of unknown length are read as they are`() {
    val bounded = Fake()
    val (length, bytes) = readAll(ChunkedDataSource(bounded, chunk = 10), DataSpec(uri, 2, 20))
    assertEquals(20, length)
    assertArrayEquals(data.copyOfRange(2, 22), bytes)
    assertEquals(listOf(2L to 20L), bounded.opens)

    val unknown = Fake(lengthKnown = false)
    val (unknownLength, all) = readAll(ChunkedDataSource(unknown, chunk = 10), DataSpec(uri, 0, C.LENGTH_UNSET.toLong()))
    assertEquals(C.LENGTH_UNSET.toLong(), unknownLength)
    assertArrayEquals(data, all)
    assertEquals(1, unknown.opens.size)
  }
}
