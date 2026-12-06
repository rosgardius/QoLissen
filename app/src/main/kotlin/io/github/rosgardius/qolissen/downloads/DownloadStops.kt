package io.github.rosgardius.qolissen.downloads

import org.grakovne.lissen.channel.common.OperationError
import java.io.IOException
import java.net.URI

/** Why an attempt at a book stopped. */
enum class StopReason {
  /** No network at all: wait for one. */
  NO_NETWORK,

  /** A network is there, the server does not answer or fails: wait with a backoff. */
  SERVER_UNREACHABLE,

  /** This book cannot be fetched: it fails, the queue goes on. */
  BOOK_FAILED,

  /** The server does not accept the login: the queue stops. */
  UNAUTHORIZED,

  /** The storage is full: the queue stops. */
  NO_SPACE,
  ;

  val transient: Boolean get() = this == NO_NETWORK || this == SERVER_UNREACHABLE

  val stopsQueue: Boolean get() = this == UNAUTHORIZED || this == NO_SPACE
}

class DownloadStopped(
  val reason: StopReason,
  message: String,
  cause: Throwable? = null,
) : Exception(message, cause)

object DownloadStops {
  fun ofHttp(
    code: Int,
    hasNetwork: Boolean,
  ): StopReason =
    when {
      code == 401 -> StopReason.UNAUTHORIZED
      code == 408 || code == 429 || code >= 500 -> unreachable(hasNetwork)
      else -> StopReason.BOOK_FAILED
    }

  /** A failure to read from the server; a failure to write the file goes through [ofWrite]. */
  fun ofRead(hasNetwork: Boolean): StopReason = unreachable(hasNetwork)

  fun ofWrite(error: IOException): StopReason =
    when (error.isNoSpace()) {
      true -> StopReason.NO_SPACE
      false -> StopReason.BOOK_FAILED
    }

  fun ofApi(
    error: OperationError,
    hasNetwork: Boolean,
  ): StopReason =
    when (error) {
      OperationError.NetworkError, OperationError.InternalError -> unreachable(hasNetwork)

      OperationError.Unauthorized,
      OperationError.ClientCertificateError,
      OperationError.InvalidCredentialsHost,
      OperationError.MissingCredentialsHost,
      OperationError.MissingCredentialsUsername,
      OperationError.MissingCredentialsPassword,
      -> StopReason.UNAUTHORIZED

      else -> StopReason.BOOK_FAILED
    }

  private fun unreachable(hasNetwork: Boolean) =
    when (hasNetwork) {
      true -> StopReason.SERVER_UNREACHABLE
      false -> StopReason.NO_NETWORK
    }
}

// ErrnoException puts the errno name into its message: "write failed: ENOSPC (No space left on device)"
internal fun Throwable.isNoSpace(): Boolean =
  generateSequence(this) { it.cause }.any { error ->
    error.message?.let { it.contains("ENOSPC") || it.contains("No space left", ignoreCase = true) } == true
  }

/** True for a server address that only a local network reaches; names are not resolved. */
fun isLocalServer(url: String): Boolean {
  val host =
    runCatching { URI(url).host }
      .getOrNull()
      ?.lowercase()
      ?.removeSurrounding("[", "]")
      ?: return false

  if (host == "localhost" || LOCAL_SUFFIXES.any { host.endsWith(it) }) return true
  if (host.contains(':')) return host == "::1" || host.startsWith("fe80:") || host.startsWith("fc") || host.startsWith("fd")

  val octets = host.split('.').map { it.toIntOrNull() ?: return false }
  if (octets.size != 4 || octets.any { it !in 0..255 }) return false

  val (a, b) = octets
  return a == 10 || a == 127 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254)
}

private val LOCAL_SUFFIXES = listOf(".local", ".lan", ".home.arpa", ".internal")
