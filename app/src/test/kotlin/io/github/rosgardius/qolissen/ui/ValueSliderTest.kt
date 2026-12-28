package io.github.rosgardius.qolissen.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ValueSliderTest {
  /** Values a screen reader goes through, with the increment Compose takes from the range info. */
  private fun moves(
    from: Int,
    range: IntRange,
    step: Int,
    up: Boolean,
    count: Int,
  ) = generateSequence(from) { value ->
    val info = readerRange(value, range, step)
    val increment = (info.range.endInclusive - info.range.start) / (info.steps + 1)
    readerTarget(value, if (up) info.current + increment else info.current - increment, range, step)
  }.drop(1).take(count).toList()

  @Test
  fun `a screen reader steps by multiples of five within the range`() {
    assertEquals(listOf(5, 10, 15), moves(1, 1..60, step = 5, up = true, count = 3))
    assertEquals(listOf(25, 30), moves(22, 1..60, step = 5, up = true, count = 2))
    assertEquals(listOf(60, 60), moves(55, 1..60, step = 5, up = true, count = 2))
    assertEquals(listOf(20, 15), moves(22, 1..60, step = 5, up = false, count = 2))
    assertEquals(listOf(5, 1, 1), moves(10, 1..60, step = 5, up = false, count = 3))
  }

  @Test
  fun `the values below zero of the sleep timer are reached one by one`() {
    assertEquals(listOf(5, 0, -1, -1), moves(10, -1..120, step = 5, up = false, count = 4))
    assertEquals(listOf(0, 5), moves(-1, -1..120, step = 5, up = true, count = 2))
  }

  @Test
  fun `the chapters of the sleep timer go one by one, the minutes by five`() {
    assertEquals(listOf(5, 0, -1, -2, -3), moves(10, -12..120, step = 5, up = false, count = 5))
    assertEquals(listOf(-2, -1, 0, 5, 10), moves(-3, -12..120, step = 5, up = true, count = 5))
    assertEquals(listOf(-12, -12), moves(-11, -12..120, step = 5, up = false, count = 2))
  }

  @Test
  fun `a range that is not a multiple of the step ends at its last value`() {
    assertEquals(listOf(995, 999, 999), moves(990, 0..999, step = 5, up = true, count = 3))
    assertEquals(listOf(995), moves(999, 0..999, step = 5, up = false, count = 1))
  }

  @Test
  fun `a step of two takes an odd value to the nearest even one`() {
    assertEquals(listOf(22, 24), moves(21, 10..60, step = 2, up = true, count = 2))
    assertEquals(listOf(20, 18), moves(21, 10..60, step = 2, up = false, count = 2))
  }

  @Test
  fun `a step of one goes through every value`() {
    assertEquals(listOf(21, 22), moves(20, 10..60, step = 1, up = true, count = 2))
    assertEquals(listOf(11, 10, 10), moves(12, 10..60, step = 1, up = false, count = 3))
  }

  @Test
  fun `a value set directly is taken as it is`() {
    assertEquals(47, readerTarget(value = 10, target = 47f, range = 1..60, step = 5))
    assertEquals(60, readerTarget(value = 10, target = 300f, range = 1..60, step = 5))
  }
}
