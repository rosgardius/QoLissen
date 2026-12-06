package io.github.rosgardius.qolissen.tempo

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * A real FFT of a power-of-two length: the samples are packed into a complex transform of half the length (even
 * samples real, odd imaginary), which runs as radix-4 stages and a final radix-2 one, then split into the bins.
 * The inverse goes the other way and scales by 1 / length.
 */
internal class RealFft(
  val length: Int,
) {
  private val half = length / 2
  private val plane = half + PLANE_PADDING
  private val work = FloatArray(4 * plane)
  private val stageTwiddles = FloatArray(stageTwiddleCount(half))
  private val splitCosines = FloatArray(half / 2)
  private val splitSines = FloatArray(half / 2)

  val binCount: Int get() = half + 1

  init {
    require(length in MIN_LENGTH..MAX_LENGTH && Integer.bitCount(length) == 1) {
      "The length of a real FFT must be a power of two from $MIN_LENGTH to $MAX_LENGTH."
    }
    buildStageTwiddles()
    buildSplitTwiddles()
  }

  fun forward(
    input: FloatArray,
    real: FloatArray,
    imaginary: FloatArray,
  ) {
    for (index in 0 until half) {
      work[index] = input[2 * index]
      work[plane + index] = input[(2 * index) + 1]
    }
    val result = transform(0, plane)
    splitForward(result, result + plane, real, imaginary)
  }

  fun inverse(
    real: FloatArray,
    imaginary: FloatArray,
    output: FloatArray,
  ) {
    splitInverse(real, imaginary, 0, plane)
    val result = transform(plane, 0)
    for (index in 0 until half) {
      output[2 * index] = work[result + index]
      output[(2 * index) + 1] = work[result + plane + index]
    }
  }

  private fun buildSplitTwiddles() {
    for (bin in splitCosines.indices) {
      val angle = -2.0 * PI * bin / length
      splitCosines[bin] = cos(angle).toFloat()
      splitSines[bin] = sin(angle).toFloat()
    }
  }

  private fun buildStageTwiddles() {
    var offset = 0
    var length = half
    while (length >= 4) {
      val quarter = length / 4
      if (quarter == 1) break
      val planar = length == half
      for (butterfly in 0 until quarter) {
        for (power in 1..3) {
          val angle = -2.0 * PI * power * butterfly / length
          val cosine = cos(angle)
          val sine = sin(angle)
          val value = 2 * (power - 1)
          if (planar) {
            stageTwiddles[offset + (value * quarter) + butterfly] = cosine.toFloat()
            stageTwiddles[offset + ((value + 1) * quarter) + butterfly] = sine.toFloat()
          } else {
            stageTwiddles[offset + (butterfly * TWIDDLES_PER_BUTTERFLY) + value] = cosine.toFloat()
            stageTwiddles[offset + (butterfly * TWIDDLES_PER_BUTTERFLY) + value + 1] = sine.toFloat()
          }
        }
      }
      offset += quarter * TWIDDLES_PER_BUTTERFLY
      length /= 4
    }
  }

  private fun splitForward(
    zr: Int,
    zi: Int,
    real: FloatArray,
    imaginary: FloatArray,
  ) {
    val middle = half / 2
    real[0] = work[zr] + work[zi]
    imaginary[0] = 0f
    real[half] = work[zr] - work[zi]
    imaginary[half] = 0f
    real[middle] = work[zr + middle]
    imaginary[middle] = -work[zi + middle]
    for (bin in 1 until middle) {
      val mirror = half - bin
      val ar = work[zr + bin]
      val ai = work[zi + bin]
      val br = work[zr + mirror]
      val bi = work[zi + mirror]
      val evenR = 0.5f * (ar + br)
      val evenI = 0.5f * (ai - bi)
      val oddR = 0.5f * (ai + bi)
      val oddI = 0.5f * (br - ar)
      val wr = splitCosines[bin]
      val wi = splitSines[bin]
      val tr = (oddR * wr) - (oddI * wi)
      val ti = (oddR * wi) + (oddI * wr)
      real[bin] = evenR + tr
      imaginary[bin] = evenI + ti
      real[mirror] = evenR - tr
      imaginary[mirror] = ti - evenI
    }
  }

  private fun splitInverse(
    real: FloatArray,
    imaginary: FloatArray,
    zr: Int,
    zi: Int,
  ) {
    val middle = half / 2
    val scale = 1f / length
    work[zr] = (real[0] + real[half]) * scale
    work[zi] = (real[0] - real[half]) * scale
    work[zr + middle] = (real[middle] + real[middle]) * scale
    work[zi + middle] = -(imaginary[middle] + imaginary[middle]) * scale
    for (bin in 1 until middle) {
      val mirror = half - bin
      val ar = real[bin]
      val ai = imaginary[bin]
      val br = real[mirror]
      val bi = imaginary[mirror]
      val sumR = ar + br
      val sumI = ai - bi
      val diffR = ar - br
      val diffI = ai + bi
      val wr = splitCosines[bin]
      val wi = splitSines[bin]
      val tr = (diffR * wr) + (diffI * wi)
      val ti = (diffI * wr) - (diffR * wi)
      work[zr + bin] = (sumR - ti) * scale
      work[zi + bin] = (sumI + tr) * scale
      work[zr + mirror] = (sumR + ti) * scale
      work[zi + mirror] = (tr - sumI) * scale
    }
  }

  // Runs the complex transform of the planes at realPlane and imaginaryPlane; returns where the result is.
  private fun transform(
    realPlane: Int,
    imaginaryPlane: Int,
  ): Int {
    var source = 0
    var target = 2 * plane
    var length = half
    var stride = 1
    var offset = 0
    while (length >= 4) {
      val quarter = length / 4
      val xr = source + realPlane
      val xi = source + imaginaryPlane
      val yr = target + realPlane
      val yi = target + imaginaryPlane
      if (quarter == 1) {
        radix4Last(xr, xi, yr, yi, stride)
      } else if (stride == 1) {
        radix4First(xr, xi, yr, yi, quarter)
        offset += quarter * TWIDDLES_PER_BUTTERFLY
      } else {
        radix4(xr, xi, yr, yi, offset, quarter, stride)
        offset += quarter * TWIDDLES_PER_BUTTERFLY
      }
      length = quarter
      stride *= 4
      val swap = source
      source = target
      target = swap
    }
    if (length == 2) {
      radix2(source + realPlane, source + imaginaryPlane, target + realPlane, target + imaginaryPlane, stride)
      source = target
    }
    return source
  }

  private fun radix2(
    xr: Int,
    xi: Int,
    yr: Int,
    yi: Int,
    stride: Int,
  ) {
    val w = work
    for (q in 0 until stride) {
      val ar = w[xr + q]
      val ai = w[xi + q]
      val br = w[xr + q + stride]
      val bi = w[xi + q + stride]
      w[yr + q] = ar + br
      w[yi + q] = ai + bi
      w[yr + q + stride] = ar - br
      w[yi + q + stride] = ai - bi
    }
  }

  private fun radix4(
    xr: Int,
    xi: Int,
    yr: Int,
    yi: Int,
    twiddles: Int,
    quarter: Int,
    stride: Int,
  ) {
    val w = work
    val t = stageTwiddles
    val span = stride * quarter
    for (p in 0 until quarter) {
      val row = twiddles + (p * TWIDDLES_PER_BUTTERFLY)
      val w1r = t[row]
      val w1i = t[row + 1]
      val w2r = t[row + 2]
      val w2i = t[row + 3]
      val w3r = t[row + 4]
      val w3i = t[row + 5]
      val read = stride * p
      val write = 4 * stride * p
      for (q in 0 until stride) {
        val a = read + q
        val ar = w[xr + a]
        val ai = w[xi + a]
        val br = w[xr + a + span]
        val bi = w[xi + a + span]
        val cr = w[xr + a + (2 * span)]
        val ci = w[xi + a + (2 * span)]
        val dr = w[xr + a + (3 * span)]
        val di = w[xi + a + (3 * span)]
        val sumAcR = ar + cr
        val sumAcI = ai + ci
        val diffAcR = ar - cr
        val diffAcI = ai - ci
        val sumBdR = br + dr
        val sumBdI = bi + di
        val diffBdR = br - dr
        val diffBdI = bi - di
        val t1r = diffAcR + diffBdI
        val t1i = diffAcI - diffBdR
        val t2r = sumAcR - sumBdR
        val t2i = sumAcI - sumBdI
        val t3r = diffAcR - diffBdI
        val t3i = diffAcI + diffBdR
        val o = write + q
        w[yr + o] = sumAcR + sumBdR
        w[yi + o] = sumAcI + sumBdI
        w[yr + o + stride] = (t1r * w1r) - (t1i * w1i)
        w[yi + o + stride] = (t1r * w1i) + (t1i * w1r)
        w[yr + o + (2 * stride)] = (t2r * w2r) - (t2i * w2i)
        w[yi + o + (2 * stride)] = (t2r * w2i) + (t2i * w2r)
        w[yr + o + (3 * stride)] = (t3r * w3r) - (t3i * w3i)
        w[yi + o + (3 * stride)] = (t3r * w3i) + (t3i * w3r)
      }
    }
  }

  private fun radix4First(
    xr: Int,
    xi: Int,
    yr: Int,
    yi: Int,
    quarter: Int,
  ) {
    val w = work
    val t = stageTwiddles
    val m = quarter
    for (p in 0 until m) {
      val w1r = t[p]
      val w1i = t[p + m]
      val w2r = t[p + (2 * m)]
      val w2i = t[p + (3 * m)]
      val w3r = t[p + (4 * m)]
      val w3i = t[p + (5 * m)]
      val ar = w[xr + p]
      val ai = w[xi + p]
      val br = w[xr + p + m]
      val bi = w[xi + p + m]
      val cr = w[xr + p + (2 * m)]
      val ci = w[xi + p + (2 * m)]
      val dr = w[xr + p + (3 * m)]
      val di = w[xi + p + (3 * m)]
      val sumAcR = ar + cr
      val sumAcI = ai + ci
      val diffAcR = ar - cr
      val diffAcI = ai - ci
      val sumBdR = br + dr
      val sumBdI = bi + di
      val diffBdR = br - dr
      val diffBdI = bi - di
      val t1r = diffAcR + diffBdI
      val t1i = diffAcI - diffBdR
      val t2r = sumAcR - sumBdR
      val t2i = sumAcI - sumBdI
      val t3r = diffAcR - diffBdI
      val t3i = diffAcI + diffBdR
      val o = 4 * p
      w[yr + o] = sumAcR + sumBdR
      w[yi + o] = sumAcI + sumBdI
      w[yr + o + 1] = (t1r * w1r) - (t1i * w1i)
      w[yi + o + 1] = (t1r * w1i) + (t1i * w1r)
      w[yr + o + 2] = (t2r * w2r) - (t2i * w2i)
      w[yi + o + 2] = (t2r * w2i) + (t2i * w2r)
      w[yr + o + 3] = (t3r * w3r) - (t3i * w3i)
      w[yi + o + 3] = (t3r * w3i) + (t3i * w3r)
    }
  }

  private fun radix4Last(
    xr: Int,
    xi: Int,
    yr: Int,
    yi: Int,
    stride: Int,
  ) {
    val w = work
    for (q in 0 until stride) {
      val ar = w[xr + q]
      val ai = w[xi + q]
      val br = w[xr + q + stride]
      val bi = w[xi + q + stride]
      val cr = w[xr + q + (2 * stride)]
      val ci = w[xi + q + (2 * stride)]
      val dr = w[xr + q + (3 * stride)]
      val di = w[xi + q + (3 * stride)]
      val sumAcR = ar + cr
      val sumAcI = ai + ci
      val diffAcR = ar - cr
      val diffAcI = ai - ci
      val sumBdR = br + dr
      val sumBdI = bi + di
      val diffBdR = br - dr
      val diffBdI = bi - di
      w[yr + q] = sumAcR + sumBdR
      w[yi + q] = sumAcI + sumBdI
      w[yr + q + stride] = diffAcR + diffBdI
      w[yi + q + stride] = diffAcI - diffBdR
      w[yr + q + (2 * stride)] = sumAcR - sumBdR
      w[yi + q + (2 * stride)] = sumAcI - sumBdI
      w[yr + q + (3 * stride)] = diffAcR - diffBdI
      w[yi + q + (3 * stride)] = diffAcI + diffBdR
    }
  }

  companion object {
    const val MAX_LENGTH = 65536
    const val MIN_LENGTH = 16
    private const val PLANE_PADDING = 16
    private const val TWIDDLES_PER_BUTTERFLY = 6

    private fun stageTwiddleCount(half: Int): Int {
      var count = 0
      var length = half
      while (length >= 4) {
        val quarter = length / 4
        if (quarter > 1) count += quarter * TWIDDLES_PER_BUTTERFLY
        length /= 4
      }
      return count
    }
  }
}
