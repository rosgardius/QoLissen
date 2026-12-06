package io.github.rosgardius.qolissen.downloads

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DownloadSlotsTest {
  @Test
  fun `files take free slots in the order they asked, automatic ones first`() =
    runTest {
      val slots = DownloadSlots(1)
      val started = mutableListOf<String>()
      val gates = mutableMapOf<String, CompletableDeferred<Unit>>()

      fun file(
        name: String,
        auto: Boolean = false,
      ) = launch(DownloadPriority(auto)) {
        slots.withSlot {
          started += name
          gates.getOrPut(name) { CompletableDeferred() }.await()
        }
      }

      file("q1")
      runCurrent()
      file("q2")
      file("q3")
      file("a1", auto = true)
      runCurrent()
      assertEquals(listOf("q1"), started)
      assertTrue(slots.saturated)

      gates.getOrPut("q1") { CompletableDeferred() }.complete(Unit)
      runCurrent()
      assertEquals(listOf("q1", "a1"), started)

      slots.limit = 3
      runCurrent()
      assertEquals(listOf("q1", "a1", "q2", "q3"), started)

      gates.values.forEach { it.complete(Unit) }
      runCurrent()
      assertFalse(slots.saturated)
    }

  @Test
  fun `a file cancelled while waiting takes no slot`() =
    runTest {
      val slots = DownloadSlots(1)
      val gate = CompletableDeferred<Unit>()
      val ran = mutableListOf<String>()

      val first = launch { slots.withSlot { gate.await() } }
      runCurrent()
      val cancelled = launch { slots.withSlot { ran += "cancelled" } }
      val next = launch { slots.withSlot { ran += "next" } }
      runCurrent()

      cancelled.cancel()
      gate.complete(Unit)
      runCurrent()

      assertEquals(listOf("next"), ran)
      assertTrue(first.isCompleted && next.isCompleted)
      assertFalse(slots.saturated)

      // both slots are free again
      slots.limit = 2
      val a = CompletableDeferred<Unit>()
      val b = CompletableDeferred<Unit>()
      launch { slots.withSlot { a.await() } }
      launch { slots.withSlot { b.await() } }
      runCurrent()
      assertTrue(slots.saturated)
      a.complete(Unit)
      b.complete(Unit)
    }
}
