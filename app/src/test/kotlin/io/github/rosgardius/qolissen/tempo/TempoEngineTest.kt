package io.github.rosgardius.qolissen.tempo

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class TempoEngineTest {
  private val rate = 44100

  @ParameterizedTest
  @ValueSource(floats = [0.25f, 0.5f, 0.8f, 1.25f, 1.5f, 2f, 3f, 4f])
  fun `the output is as long as the timeline says`(tempo: Float) {
    val frames = 3 * rate + 123
    val input = sine(220.0, rate, frames)

    val output = stretch(input, rate, 1, tempo)

    assertEquals(Math.rint(frames / tempo.toDouble()).roundToLong(), output.size.toLong())
  }

  @ParameterizedTest
  @ValueSource(ints = [1, 7, 333, 1000])
  fun `the output does not depend on the block size`(block: Int) {
    val random = Random(5)
    val frames = rate * 2
    val input = FloatArray(frames * 2) { index -> 0.3f * sin(index * 0.01f) + 0.05f * (random.nextFloat() - 0.5f) }

    val whole = stretch(input, rate, 2, 1.5f)
    val blocks = stretch(input, rate, 2, 1.5f, block = block)

    assertArrayEquals(whole, blocks)
  }

  @ParameterizedTest
  @ValueSource(floats = [0.5f, 1.5f, 2f, 3f])
  fun `a tone keeps its pitch and level`(tempo: Float) {
    val input = sine(1000.0, rate, rate * 4)

    val output = stretch(input, rate, 1, tempo)

    // Away from both ends, the tone is one sine: one frequency, one level.
    val middle = output.copyOfRange(output.size / 4, output.size * 3 / 4)
    val crossings = (1 until middle.size).count { middle[it - 1] < 0f && middle[it] >= 0f }
    val frequency = crossings * rate.toDouble() / middle.size
    assertEquals(1000.0, frequency, 5.0)
    val window = rate / 50
    for (start in 0 until middle.size - window step window) {
      val rms = sqrt((start until start + window).sumOf { middle[it].toDouble() * middle[it] } / window)
      val decibels = 20 * log10(rms / (0.5 / sqrt(2.0)))
      assertTrue(abs(decibels) < 1.0, "level off by $decibels dB at $start")
    }
  }

  @Test
  fun `the fft matches a direct transform and inverts`() {
    val length = 64
    val fft = RealFft(length)
    val random = Random(1)
    val input = FloatArray(length) { random.nextFloat() - 0.5f }
    val real = FloatArray(fft.binCount)
    val imaginary = FloatArray(fft.binCount)

    fft.forward(input, real, imaginary)

    for (bin in 0 until fft.binCount) {
      var expectedReal = 0.0
      var expectedImaginary = 0.0
      for (index in 0 until length) {
        val angle = -2.0 * PI * bin * index / length
        expectedReal += input[index] * cos(angle)
        expectedImaginary += input[index] * sin(angle)
      }
      assertEquals(expectedReal, real[bin].toDouble(), 1e-4)
      assertEquals(expectedImaginary, imaginary[bin].toDouble(), 1e-4)
    }
    val back = FloatArray(length)
    fft.inverse(real, imaginary, back)
    for (index in 0 until length) assertEquals(input[index], back[index], 1e-5f)
  }

  @Test
  fun `the fractional delay copies at phase zero and interpolates between samples`() {
    val plane = sine(500.0, rate, 4096)
    val copy = FloatArray(100)
    FractionalDelay.read(plane, 0, 1000, 0, copy, 0, copy.size)
    assertArrayEquals(plane.copyOfRange(1000, 1100), copy)

    val half = FloatArray(100)
    FractionalDelay.read(plane, 0, 1000, FractionalDelay.PHASES / 2, half, 0, half.size)
    for (index in half.indices) {
      val expected = 0.5 * sin(2.0 * PI * 500.0 * (1000.5 + index) / rate)
      assertEquals(expected, half[index].toDouble(), 1e-4)
    }
  }
}
