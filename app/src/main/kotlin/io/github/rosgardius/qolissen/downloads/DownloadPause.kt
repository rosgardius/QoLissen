package io.github.rosgardius.qolissen.downloads

import android.os.SystemClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.grakovne.lissen.common.NetworkService
import timber.log.Timber
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/**
 * Retries a book after a lost network or an unreachable server: without a network it waits for one, with a network
 * it waits out a [Backoff] that a change of network cuts short. Waiting gives up after [MAX_WAIT_MS] without a byte.
 */
@Singleton
class DownloadPause internal constructor(
  private val networkPresent: () -> Boolean,
  private val networkGeneration: () -> Long,
  private val now: () -> Long,
  private val random: Random,
) {
  @Inject
  constructor(network: NetworkService) : this(
    networkPresent = network::isNetworkAvailable,
    networkGeneration = network::getNetworkGeneration,
    now = SystemClock::elapsedRealtime,
    random = Random.Default,
  )

  private val _reason = MutableStateFlow<StopReason?>(null)

  /** Why downloads wait, from the stop to the first byte after it; null while they run. */
  val reason: StateFlow<StopReason?> = _reason.asStateFlow()

  private val progress = AtomicLong()

  @Volatile
  private var waitingSince: Long? = null

  /** Any network that may reach the server, validated or not: a server on a local network needs no internet. */
  fun hasNetwork(): Boolean = networkPresent()

  /** Bytes arrived: backoff and the limit on waiting start anew. */
  fun progressed() {
    progress.incrementAndGet()
    waitingSince = null
    _reason.value = null
  }

  fun reset() {
    waitingSince = null
    _reason.value = null
  }

  /**
   * Runs [attempt] until it ends without [DownloadStopped], waiting out network and server stops in between.
   * Returns null when it ended, or the reason it stopped for good: a transient reason means waiting gave up.
   * A rejected login is retried once after progress: the next attempt refreshes the token.
   */
  suspend fun retrying(attempt: suspend () -> Unit): StopReason? {
    val backoff = Backoff(random)
    var loginRetriedAt: Long? = null
    var lastFailureAt = progress.get()

    while (true) {
      val reason =
        try {
          attempt()
          _reason.value = null
          return null
        } catch (stopped: DownloadStopped) {
          Timber.w("Download stopped: ${stopped.reason}, ${stopped.message}")
          stopped.reason
        }

      val marker = progress.get()
      if (marker != lastFailureAt) backoff.reset()
      lastFailureAt = marker

      when {
        reason == StopReason.UNAUTHORIZED && loginRetriedAt != marker -> loginRetriedAt = marker
        reason.transient -> if (!await(reason, backoff)) return reason
        else -> return reason.also { _reason.value = null }
      }
    }
  }

  /** False when waiting gave up. */
  internal suspend fun await(
    stop: StopReason,
    backoff: Backoff,
  ): Boolean {
    val since = waitingSince ?: now().also { waitingSince = it }
    val deadline = since + MAX_WAIT_MS
    val start = now()
    val generation = networkGeneration()
    val backoffMs = backoff.next()
    var reason = stop

    while (true) {
      // set on every turn: another book that ended meanwhile may have cleared it
      _reason.value = reason

      val time = now()
      if (time >= deadline) return false

      if (networkGeneration() != generation) {
        backoff.reset()
        return true
      }

      when {
        !hasNetwork() -> {
          reason = StopReason.NO_NETWORK
          _reason.value = reason
        }

        reason == StopReason.NO_NETWORK -> {
          backoff.reset()
          return true
        }

        time - start >= backoffMs -> {
          return true
        }
      }

      delay(minOf(POLL_MS, deadline - time))
    }
  }

  companion object {
    const val MAX_WAIT_MS = 6 * 60 * 60 * 1000L
    private const val POLL_MS = 1_000L
  }
}
