package io.github.rosgardius.qolissen.recent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ContinueListeningActionsTest {
  @Test
  fun `the focus goes to the next card, or the one before the last`() {
    assertEquals("b", neighbour(listOf("a", "b", "c"), "a"))
    assertEquals("c", neighbour(listOf("a", "b", "c"), "b"))
    assertEquals("b", neighbour(listOf("a", "b", "c"), "c"))
  }

  @Test
  fun `no card is left or the card is not shown`() {
    assertNull(neighbour(listOf("a"), "a"))
    assertNull(neighbour(listOf("a", "b"), "x"))
  }
}
