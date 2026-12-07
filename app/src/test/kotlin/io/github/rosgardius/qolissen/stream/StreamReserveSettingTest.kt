package io.github.rosgardius.qolissen.stream

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class StreamReserveSettingTest {
  private fun steps(
    from: Int,
    up: Boolean,
    count: Int,
  ) = generateSequence(from) { StreamReserveSetting.readerStep(it, up) }.drop(1).take(count).toList()

  @Test
  fun `a screen reader steps by multiples of five within the range`() {
    assertEquals(listOf(5, 10, 15), steps(1, up = true, count = 3))
    assertEquals(listOf(25, 30), steps(22, up = true, count = 2))
    assertEquals(listOf(60, 60), steps(55, up = true, count = 2))
    assertEquals(listOf(20, 15), steps(22, up = false, count = 2))
    assertEquals(listOf(5, 1, 1), steps(10, up = false, count = 3))
  }
}
