package io.github.rosgardius.qolissen.tempo

import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Reads a plane at a position between two samples: a crossfade between two segments misaligned by half a sample is
 * a dip of a few decibels on a tone of a few kilohertz, and the search can align them to a fraction of a sample only
 * if the segment can then be taken there.
 *
 * A Kaiser-windowed sinc with its cutoff at Nyquist, so that phase 0 is exactly a unit impulse and a position on a
 * sample is read by copying it. Positions are kept as multiples of 1 / [PHASES] by the engine, so a phase is an index.
 */
internal object FractionalDelay {
  const val PHASES = 128
  const val TAPS = 32

  /** Samples the filter reads after the position. */
  const val REACH_AFTER = TAPS / 2

  /** Samples the filter reads before the position: the centre tap is TAPS / 2 - 1. */
  const val REACH_BEFORE = TAPS / 2 - 1

  // About 63 dB of stopband with 32 taps.
  private const val BETA = 6.0

  private val table: FloatArray = buildTable()

  /**
   * destination[i] = plane(index + phase / PHASES + i) for i < count, where the plane starts at [planeOffset].
   */
  fun read(
    plane: FloatArray,
    planeOffset: Int,
    index: Int,
    phase: Int,
    destination: FloatArray,
    destinationOffset: Int,
    count: Int,
  ) {
    if (phase == 0) {
      System.arraycopy(plane, planeOffset + index, destination, destinationOffset, count)
      return
    }
    val input = planeOffset + index - REACH_BEFORE
    val row = phase * TAPS
    var done = 0
    // Four outputs a pass give the adder independent chains.
    while (done + 4 <= count) {
      var sum0 = 0f
      var sum1 = 0f
      var sum2 = 0f
      var sum3 = 0f
      val start = input + done
      for (tap in 0 until TAPS) {
        val coefficient = table[row + tap]
        val sample = start + tap
        sum0 += coefficient * plane[sample]
        sum1 += coefficient * plane[sample + 1]
        sum2 += coefficient * plane[sample + 2]
        sum3 += coefficient * plane[sample + 3]
      }
      val target = destinationOffset + done
      destination[target] = sum0
      destination[target + 1] = sum1
      destination[target + 2] = sum2
      destination[target + 3] = sum3
      done += 4
    }
    while (done < count) {
      var sum = 0f
      val start = input + done
      for (tap in 0 until TAPS) {
        sum += table[row + tap] * plane[start + tap]
      }
      destination[destinationOffset + done] = sum
      done++
    }
  }

  private fun bessel0(value: Double): Double {
    val half = value * 0.5
    var term = 1.0
    var sum = 1.0
    for (order in 1 until 64) {
      term *= half / order
      val contribution = term * term
      sum += contribution
      if (contribution < sum * 1e-17) break
    }
    return sum
  }

  // Each row is normalised to a DC gain of exactly one; row 0 is the impulse it is.
  private fun buildTable(): FloatArray {
    val table = FloatArray(PHASES * TAPS)
    val inverseBessel = 1.0 / bessel0(BETA)
    val half = TAPS * 0.5
    val row = DoubleArray(TAPS)
    table[REACH_BEFORE] = 1f
    for (phase in 1 until PHASES) {
      val offset = phase / PHASES.toDouble()
      var sum = 0.0
      for (tap in 0 until TAPS) {
        val position = tap - REACH_BEFORE - offset
        val normalized = position / half
        val window = bessel0(BETA * sqrt(max(0.0, 1.0 - (normalized * normalized)))) * inverseBessel
        val sinc = sin(PI * position) / (PI * position)
        row[tap] = sinc * window
        sum += row[tap]
      }
      for (tap in 0 until TAPS) {
        table[(phase * TAPS) + tap] = (row[tap] / sum).toFloat()
      }
    }
    return table
  }
}
