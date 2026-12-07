package io.github.rosgardius.qolissen.stream

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener

/**
 * Reads an open-ended request of the player in pieces of [chunk] bytes, each a request of its own to [inner].
 *
 * A cache data source locks in the cache everything it has not cached from its position on; an open-ended read of the
 * player would lock the whole rest of the file, and [StreamReserve] could write none of it. The first piece goes as
 * requested, open-ended: its answer gives the length of the file, which the player needs. A request with a length, or
 * a file whose length is unknown, is read as it is.
 */
@OptIn(UnstableApi::class)
class ChunkedDataSource(
  private val inner: DataSource,
  private val chunk: Long = CHUNK_BYTES,
) : DataSource {
  private var spec: DataSpec? = null
  private var position = 0L
  private var end = UNSET
  private var chunkLeft = UNSET

  override fun addTransferListener(transferListener: TransferListener) = inner.addTransferListener(transferListener)

  override fun open(dataSpec: DataSpec): Long {
    spec = dataSpec
    position = dataSpec.position
    end = UNSET
    chunkLeft = UNSET

    val length = inner.open(dataSpec)

    if (dataSpec.length == UNSET && length != UNSET) {
      end = position + length
      chunkLeft = minOf(chunk, length)
    }

    return length
  }

  override fun read(
    buffer: ByteArray,
    offset: Int,
    length: Int,
  ): Int {
    if (length == 0) return 0
    if (chunkLeft == UNSET) return inner.read(buffer, offset, length)

    if (chunkLeft == 0L) {
      if (position >= end) return C.RESULT_END_OF_INPUT
      openNext()
    }

    val read = inner.read(buffer, offset, minOf(length.toLong(), chunkLeft).toInt())
    if (read == C.RESULT_END_OF_INPUT) return read

    position += read
    chunkLeft -= read
    return read
  }

  private fun openNext() {
    val spec = checkNotNull(spec)
    val next = minOf(chunk, end - position)

    inner.close()
    inner.open(spec.subrange(position - spec.position, next))
    chunkLeft = next
  }

  override fun getUri(): Uri? = inner.uri

  override fun getResponseHeaders(): Map<String, List<String>> = inner.responseHeaders

  override fun close() {
    spec = null
    chunkLeft = UNSET
    inner.close()
  }

  companion object {
    const val CHUNK_BYTES = 1024L * 1024
    private const val UNSET = C.LENGTH_UNSET.toLong()
  }
}
