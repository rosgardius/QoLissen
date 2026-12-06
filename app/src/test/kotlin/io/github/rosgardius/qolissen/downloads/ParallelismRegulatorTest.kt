package io.github.rosgardius.qolissen.downloads

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ParallelismRegulatorTest {
  private val mb = 1_000_000L

  /** A link whose total speed depends only on the number of files in flight. */
  private class Link(
    private val speeds: Map<Int, Long>,
  ) {
    var time = 0L
    var bytes = 0L

    fun run(
      regulator: ParallelismRegulator,
      seconds: Int,
      saturated: Boolean = true,
    ): List<Int> =
      List(seconds) {
        bytes += speeds.getValue(regulator.level)
        time += 1_000
        regulator.sample(time, bytes, saturated)
      }
  }

  @Test
  fun `climbs while more files pay off and comes back from the one that does not`() {
    val link = Link(mapOf(1 to 2 * mb, 2 to 4 * mb, 3 to 6 * mb, 4 to 6_200_000))
    val regulator = ParallelismRegulator()

    val levels = link.run(regulator, 70)

    assertEquals(2, levels.first())
    assertTrue(4 in levels)
    assertEquals(3, levels.last())
  }

  @Test
  fun `a probe that gains too little goes back, and later a lower level that loses little is kept`() {
    val link = Link(mapOf(1 to 5 * mb, 2 to 5 * mb, 3 to 5_500_000, 4 to 5 * mb))
    val regulator = ParallelismRegulator()

    link.run(regulator, 42)
    // the probe of 3 is measured at 42 s: 10 % more is not enough
    val held = link.run(regulator, 299)
    assertTrue(held.all { it == 2 }, "$held")

    link.run(regulator, 60)
    assertEquals(1, regulator.level)
  }

  @Test
  fun `seconds with a free slot say nothing about the level`() {
    val link = Link(mapOf(1 to mb, 2 to 2 * mb, 3 to 3 * mb, 4 to 4 * mb))
    val regulator = ParallelismRegulator()

    val levels = link.run(regulator, 600, saturated = false)

    assertTrue(levels.all { it == 2 })
  }

  @Test
  fun `a change of network and a pause start over at two`() =
    runTest {
      var generation = 0L
      var fixed: Int? = null
      val slots = DownloadSlots(2)
      val parallelism = DownloadParallelism(slots, { generation }, { testScheduler.currentTime }, { fixed })
      val speeds = mapOf(1 to mb, 2 to 2 * mb, 3 to 3 * mb, 4 to 4 * mb)
      val holders = List(4) { launch { slots.withSlot { awaitCancellation() } } }
      runCurrent()
      var bytes = 0L

      fun run(
        seconds: Int,
        paused: Boolean = false,
      ) = repeat(seconds) {
        bytes += speeds.getValue(slots.limit)
        testScheduler.advanceTimeBy(1_000)
        parallelism.tick(bytes, paused)
      }

      parallelism.reset()
      run(70)
      assertEquals(4, slots.limit)

      generation++
      run(1)
      assertEquals(2, slots.limit)

      run(70)
      assertEquals(4, slots.limit)
      run(3, paused = true)
      run(1)
      assertEquals(2, slots.limit)

      fixed = 3
      parallelism.reset()
      run(120)
      assertEquals(3, slots.limit)

      holders.forEach { it.cancel() }
    }
}
