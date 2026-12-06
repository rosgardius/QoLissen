package io.github.rosgardius.qolissen.tempo

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * The splice of the engine: a raised cosine from one segment to another. It sums to one sample by sample, which is
 * right for two segments the search has aligned.
 */
internal object Crossfade {
  /** destination[i] = fadeOut[i] * (1 - w[i]) + fadeIn[i] * w[i]. */
  fun mix(
    fadeOut: FloatArray,
    fadeOutOffset: Int,
    fadeIn: FloatArray,
    fadeInOffset: Int,
    weights: FloatArray,
    destination: FloatArray,
    destinationOffset: Int,
    count: Int,
  ) {
    for (index in 0 until count) {
      val w = weights[index]
      destination[destinationOffset + index] =
        (fadeOut[fadeOutOffset + index] * (1f - w)) + (fadeIn[fadeInOffset + index] * w)
    }
  }

  /** Sampled at the middle of every output frame, so the curve is symmetric and never reaches 0 or 1. */
  fun weights(
    weights: FloatArray,
    count: Int,
  ) {
    val step = PI / count
    for (index in 0 until count) {
      weights[index] = (0.5 - (0.5 * cos(step * (index + 0.5)))).toFloat()
    }
  }
}

internal object SimilarityKernels {
  /** real + i imaginary becomes conj(reference) * (real + i imaginary), elementwise. */
  fun correlate(
    referenceReal: FloatArray,
    referenceImaginary: FloatArray,
    real: FloatArray,
    imaginary: FloatArray,
    count: Int,
  ) {
    for (index in 0 until count) {
      val a = referenceReal[index]
      val b = referenceImaginary[index]
      val c = real[index]
      val d = imaginary[index]
      real[index] = (a * c) + (b * d)
      imaginary[index] = (a * d) - (b * c)
    }
  }

  /** The dot products of the reference with [count] consecutive lags of the candidates. */
  fun dots(
    data: FloatArray,
    reference: Int,
    candidates: Int,
    length: Int,
    products: FloatArray,
    count: Int,
  ) {
    for (lag in 0 until count) {
      var sum = 0f
      val start = candidates + lag
      for (index in 0 until length) {
        sum += data[reference + index] * data[start + index]
      }
      products[lag] = sum
    }
  }
}

internal object SearchKernels {
  /** Sums every [factor] samples into one. */
  fun decimate(
    source: FloatArray,
    sourceOffset: Int,
    destination: FloatArray,
    destinationOffset: Int,
    count: Int,
    factor: Int,
  ) {
    for (index in 0 until count) {
      var sum = 0f
      val start = sourceOffset + (index * factor)
      for (step in 0 until factor) {
        sum += source[start + step]
      }
      destination[destinationOffset + index] = sum
    }
  }

  fun normalize(
    product: Float,
    first: Double,
    second: Double,
  ): Double {
    val energy = first * second
    return if (energy > 1e-30) product / sqrt(energy) else 0.0
  }

  /**
   * A peak between two lags, from the parabola through the best score and its neighbours; zero at the edge of the
   * range or where the three are not a maximum.
   */
  fun parabola(
    scores: DoubleArray,
    count: Int,
    best: Int,
  ): Double {
    if (best <= 0 || best >= count - 1) return 0.0
    val before = scores[best - 1]
    val after = scores[best + 1]
    val curvature = before - (2.0 * scores[best]) + after
    if (curvature >= 0.0) return 0.0
    return (0.5 * (before - after) / curvature).coerceIn(-0.5, 0.5)
  }

  /** The best score wins; among equal scores the one closest to the preferred lag, then the smaller lag. */
  fun pick(
    scores: DoubleArray,
    count: Int,
    preferred: Long,
  ): Int {
    var best = 0
    for (lag in 1 until count) {
      val score = scores[lag]
      if (score > scores[best] || (score == scores[best] && abs(lag - preferred) < abs(best - preferred))) {
        best = lag
      }
    }
    return best
  }

  fun quantize(position: Double): Double = Math.rint(position * FractionalDelay.PHASES) / FractionalDelay.PHASES

  fun sumSquares(
    samples: FloatArray,
    offset: Int,
    count: Int,
  ): Double {
    var sum = 0.0
    for (index in offset until offset + count) {
      sum += samples[index] * samples[index]
    }
    return sum
  }
}
