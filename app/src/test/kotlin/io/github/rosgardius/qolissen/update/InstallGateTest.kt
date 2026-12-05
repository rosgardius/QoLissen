package io.github.rosgardius.qolissen.update

import io.github.rosgardius.qolissen.update.InstallGate.LONG_PAUSE_MS
import io.github.rosgardius.qolissen.update.InstallGate.NOISY_PAUSE_MS
import io.github.rosgardius.qolissen.update.InstallGate.TIMER_GRACE_MS
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class InstallGateTest {
  private val now = 10 * LONG_PAUSE_MS

  private fun paused(
    sinceMs: Long,
    noisy: Boolean = false,
    timerMsAgo: Long? = null,
  ) = ListeningSnapshot(
    now = now,
    playing = false,
    playerClosed = false,
    inCall = false,
    appVisible = false,
    chargingIdle = false,
    stoppedAt = now - sinceMs,
    stoppedByNoisy = noisy,
    timerExpiredAt = timerMsAgo?.let { now - it },
  )

  @Test
  fun `never while playing, in a call or on screen`() {
    val closed = paused(LONG_PAUSE_MS).copy(playerClosed = true, chargingIdle = true)

    assertEquals(GateDecision.Wait(null), InstallGate.decide(closed.copy(playing = true, stoppedAt = null)))
    assertEquals(GateDecision.Wait(null), InstallGate.decide(closed.copy(inCall = true)))
    assertEquals(GateDecision.Wait(null), InstallGate.decide(closed.copy(appVisible = true)))
  }

  @Test
  fun `a closed player or a charging idle phone installs at once`() {
    assertEquals(GateDecision.Install, InstallGate.decide(paused(0).copy(playerClosed = true)))
    assertEquals(GateDecision.Install, InstallGate.decide(paused(0).copy(chargingIdle = true)))
  }

  @Test
  fun `the sleep timer installs after its grace`() {
    assertEquals(GateDecision.Wait(now + 5 * 60_000L), InstallGate.decide(paused(10 * 60_000L, timerMsAgo = 10 * 60_000L)))
    assertEquals(GateDecision.Install, InstallGate.decide(paused(TIMER_GRACE_MS, timerMsAgo = TIMER_GRACE_MS)))
  }

  @Test
  fun `unplugged headphones install after half an hour`() {
    assertEquals(GateDecision.Wait(now + 10 * 60_000L), InstallGate.decide(paused(NOISY_PAUSE_MS - 10 * 60_000L, noisy = true)))
    assertEquals(GateDecision.Install, InstallGate.decide(paused(NOISY_PAUSE_MS, noisy = true)))
  }

  @Test
  fun `any pause installs after an hour`() {
    assertEquals(GateDecision.Wait(now + 60 * 60_000L - NOISY_PAUSE_MS), InstallGate.decide(paused(NOISY_PAUSE_MS)))
    assertEquals(GateDecision.Install, InstallGate.decide(paused(LONG_PAUSE_MS)))
  }
}
