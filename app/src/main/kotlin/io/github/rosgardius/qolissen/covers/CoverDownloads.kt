package io.github.rosgardius.qolissen.covers

import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Dispatcher

/**
 * Keeps cover downloads from crowding out the library's requests. OkHttp lets 5 calls to a host run at once
 * and queues the rest, so a screen of covers held back the next page of the list. Covers now take at most
 * [COVER_SLOTS] of [REQUESTS_PER_HOST].
 */
object CoverDownloads {
  const val COVER_SLOTS = 4
  const val REQUESTS_PER_HOST = 16

  private val slots = Semaphore(COVER_SLOTS)

  /** Runs a cover download once a slot is free; a request cancelled while it waits takes none. */
  suspend fun <T> limited(block: suspend () -> T): T = slots.withPermit { block() }

  /** The dispatcher of the server's HTTP client. */
  fun dispatcher(): Dispatcher = Dispatcher().apply { maxRequestsPerHost = REQUESTS_PER_HOST }
}
