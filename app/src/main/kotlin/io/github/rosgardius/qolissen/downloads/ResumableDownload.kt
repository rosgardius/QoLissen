package io.github.rosgardius.qolissen.downloads

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * Fetches a file into `<file>.part` and renames it when complete. A part left by an interrupted attempt is continued
 * with `Range` and `If-Range` (the ETag of its first response, kept in `<file>.etag`); a 200 instead of a 206 means
 * the file changed on the server, and it is fetched anew. Failures throw [DownloadStopped].
 */
class ResumableDownload(
  client: OkHttpClient,
  private val hasNetwork: () -> Boolean,
  /** Every chunk read, without suspending: the tracker counts bytes and speed from it. */
  private val onReceived: (Long) -> Unit = {},
) {
  // a stalled connection is a failure to retry, not a wait of two minutes
  private val client = client.newBuilder().readTimeout(READ_TIMEOUT_S, TimeUnit.SECONDS).build()

  /** [onBytes] gets the bytes already on disk first, then the bytes read, in batches of [REPORT_BYTES]. */
  suspend fun fetch(
    url: String,
    dest: File,
    size: Long?,
    onBytes: suspend (Long) -> Unit,
  ) = withContext(Dispatchers.IO) {
    if (dest.exists() && (size == null || dest.length() == size)) {
      onBytes(dest.length())
      return@withContext
    }

    dest.parentFile?.mkdirs()
    val part = File(dest.parentFile, "${dest.name}.part")
    val etag = File(dest.parentFile, "${dest.name}.etag")

    var restarted = false

    while (true) {
      val offset = resumableOffset(part, etag, size)
      Timber.d("Fetching ${dest.name} from byte $offset of $size")
      val response = execute(url, offset, etag)

      // a refused range, or a range from another byte: the part is dropped and the file fetched whole, once
      val wrongRange = response.code == HTTP_PARTIAL && response.rangeStart() != offset

      when {
        (response.code == HTTP_RANGE_NOT_SATISFIABLE || wrongRange) && !restarted -> {
          response.close()
          Timber.w("The server did not continue ${dest.name} from $offset (HTTP ${response.code}), fetching it anew")
          discard(part, etag)
          restarted = true
          continue
        }

        wrongRange -> {
          response.close()
          throw DownloadStopped(StopReason.BOOK_FAILED, "Unexpected range for ${dest.name}")
        }

        !response.isSuccessful -> {
          response.close()
          throw DownloadStopped(DownloadStops.ofHttp(response.code, hasNetwork()), "HTTP ${response.code} for ${dest.name}")
        }
      }

      val append = response.code == HTTP_PARTIAL
      if (offset > 0 && !append) Timber.w("${dest.name} changed on the server, fetching it anew")

      when (val tag = response.header("ETag")) {
        null -> etag.delete()
        else -> if (!append) writeOrStop(etag, tag)
      }

      onBytes(if (append) offset else 0)
      response.use { copy(it.body.byteStream(), part, append, onBytes) }
      break
    }

    if (size != null && part.length() != size) {
      Timber.e("${dest.name}: got ${part.length()} bytes, expected $size")
      discard(part, etag)
      throw DownloadStopped(StopReason.BOOK_FAILED, "Size mismatch for ${dest.name}")
    }

    // an outdated file of another size is replaced
    if (dest.exists()) dest.delete()
    if (!part.renameTo(dest)) throw DownloadStopped(StopReason.BOOK_FAILED, "Unable to rename ${part.name}")
    etag.delete()
  }

  internal fun readTimeoutMillis() = client.readTimeoutMillis

  private fun resumableOffset(
    part: File,
    etag: File,
    size: Long?,
  ): Long {
    val offset = if (part.exists() && etag.exists()) part.length() else 0L

    return when {
      offset > 0 && (size == null || offset < size) -> {
        offset
      }

      else -> {
        discard(part, etag)
        0L
      }
    }
  }

  private fun execute(
    url: String,
    offset: Long,
    etag: File,
  ): Response {
    val request =
      Request
        .Builder()
        .url(url)
        // byte offsets are offsets of the file, not of a compressed stream
        .header("Accept-Encoding", "identity")
        .apply {
          if (offset > 0) {
            header("Range", "bytes=$offset-")
            header("If-Range", etag.readText())
          }
        }.build()

    return try {
      client.newCall(request).execute()
    } catch (error: IOException) {
      throw DownloadStopped(DownloadStops.ofRead(hasNetwork()), "Request failed: ${error.message}", error)
    }
  }

  private suspend fun copy(
    input: InputStream,
    part: File,
    append: Boolean,
    onBytes: suspend (Long) -> Unit,
  ) {
    val output =
      try {
        FileOutputStream(part, append)
      } catch (error: IOException) {
        throw DownloadStopped(DownloadStops.ofWrite(error), "Unable to open ${part.name}: ${error.message}", error)
      }

    output.use {
      input.use {
        val buffer = ByteArray(BUFFER_SIZE)

        var unreported = 0L

        while (true) {
          currentCoroutineContext().ensureActive()

          val read =
            try {
              input.read(buffer)
            } catch (error: IOException) {
              throw DownloadStopped(DownloadStops.ofRead(hasNetwork()), "Read failed: ${error.message}", error)
            }

          if (read < 0) break

          try {
            output.write(buffer, 0, read)
          } catch (error: IOException) {
            throw DownloadStopped(DownloadStops.ofWrite(error), "Write failed: ${error.message}", error)
          }

          onReceived(read.toLong())

          unreported += read
          if (unreported >= REPORT_BYTES) {
            onBytes(unreported)
            unreported = 0
          }
        }

        if (unreported > 0) onBytes(unreported)
      }
    }
  }

  private fun Response.rangeStart(): Long? =
    header("Content-Range")
      ?.let { RANGE.find(it) }
      ?.groupValues
      ?.get(1)
      ?.toLongOrNull()

  private fun discard(vararg files: File) = files.forEach { it.delete() }

  private fun writeOrStop(
    file: File,
    text: String,
  ) {
    try {
      file.writeText(text)
    } catch (error: IOException) {
      throw DownloadStopped(DownloadStops.ofWrite(error), "Unable to write ${file.name}: ${error.message}", error)
    }
  }

  companion object {
    const val READ_TIMEOUT_S = 30L
    const val REPORT_BYTES = 256 * 1024L
    private const val BUFFER_SIZE = 64 * 1024
    private const val HTTP_PARTIAL = 206
    private const val HTTP_RANGE_NOT_SATISFIABLE = 416
    private val RANGE = Regex("""bytes\s+(\d+)-""")

    /** Bytes still to fetch for [dest]: a complete file needs none, a part that can be continued needs the rest. */
    fun missingBytes(
      dest: File,
      size: Long,
    ): Long {
      if (dest.exists() && dest.length() == size) return 0

      val part = File(dest.parentFile, "${dest.name}.part")
      val etag = File(dest.parentFile, "${dest.name}.etag")
      val offset = if (part.exists() && etag.exists()) part.length() else 0L

      return if (offset in 1 until size) size - offset else size
    }
  }
}
