package io.github.rosgardius.qolissen.downloads

import kotlin.math.roundToLong
import kotlin.random.Random

/** Pauses before retrying an unreachable server: 5, 10, 20, 40, 80 s, then 120 s, each ±20 %. */
class Backoff(
  private val random: Random = Random.Default,
) {
  private var step = 0

  fun next(): Long {
    val base = STEPS_MS.getOrElse(step) { MAX_MS }
    step++
    return (base * random.nextDouble(1 - JITTER, 1 + JITTER)).roundToLong()
  }

  fun reset() {
    step = 0
  }

  companion object {
    private val STEPS_MS = listOf(5_000L, 10_000L, 20_000L, 40_000L, 80_000L)
    private const val MAX_MS = 120_000L
    private const val JITTER = 0.2
  }
}
