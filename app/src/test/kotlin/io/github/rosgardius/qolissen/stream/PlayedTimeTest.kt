package io.github.rosgardius.qolissen.stream

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PlayedTimeTest {
  private var time = 0L
  private val played = PlayedTime { time }

  @Test
  fun `only playing time counts, and only for the book in the player`() {
    played.update("a", playing = true)
    time = 40_000
    played.update("a", playing = false)
    time = 100_000
    assertEquals(40_000, played.playedMs("a"))

    played.update("a", playing = true)
    time = 125_000
    assertEquals(65_000, played.playedMs("a"))
    assertEquals(0, played.playedMs("b"))
  }

  @Test
  fun `another book starts the count anew`() {
    played.update("a", playing = true)
    time = 50_000
    played.update("b", playing = true)
    time = 60_000

    assertEquals(10_000, played.playedMs("b"))
    assertEquals(0, played.playedMs("a"))
  }
}
