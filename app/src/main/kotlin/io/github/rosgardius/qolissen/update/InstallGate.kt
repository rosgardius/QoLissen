package io.github.rosgardius.qolissen.update

/** What the automatic install knows about listening; times are elapsed-realtime millis. */
data class ListeningSnapshot(
  val now: Long,
  /** A book plays or is about to (buffering). */
  val playing: Boolean,
  /** The player holds no book: its notification was dismissed, the app was swiped away, or the process is fresh. */
  val playerClosed: Boolean,
  val inCall: Boolean,
  /** The app is on screen: an install would close it under the user's hands. */
  val appVisible: Boolean,
  /** The phone charges and nobody uses it (a JobScheduler idle window). */
  val chargingIdle: Boolean,
  /** When playback last stopped, null while playing. */
  val stoppedAt: Long?,
  /** The last stop came from unplugged headphones. */
  val stoppedByNoisy: Boolean,
  /** When the sleep timer last fired, null once playback resumed. */
  val timerExpiredAt: Long?,
)

sealed interface GateDecision {
  data object Install : GateDecision

  /** [recheckAt]: the time a waiting rule matures, null when only an event can change the answer. */
  data class Wait(
    val recheckAt: Long?,
  ) : GateDecision
}

/**
 * When an automatic install may close the app: a book is not playing, no call goes on, the app
 * is not on screen, and the book seems put away for a while.
 */
object InstallGate {
  const val TIMER_GRACE_MS = 15 * 60 * 1000L
  const val NOISY_PAUSE_MS = 30 * 60 * 1000L
  const val LONG_PAUSE_MS = 60 * 60 * 1000L

  fun decide(s: ListeningSnapshot): GateDecision {
    if (s.playing || s.inCall || s.appVisible) return GateDecision.Wait(null)
    if (s.playerClosed || s.chargingIdle) return GateDecision.Install

    val matures =
      listOfNotNull(
        s.timerExpiredAt?.plus(TIMER_GRACE_MS),
        s.stoppedAt?.takeIf { s.stoppedByNoisy }?.plus(NOISY_PAUSE_MS),
        s.stoppedAt?.plus(LONG_PAUSE_MS),
      ).minOrNull() ?: return GateDecision.Wait(null)

    return when {
      s.now >= matures -> GateDecision.Install
      else -> GateDecision.Wait(matures)
    }
  }
}
