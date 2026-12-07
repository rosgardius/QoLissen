package io.github.rosgardius.qolissen.stream

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReserveWindowStateTest {
  @Test
  fun `the window survives its text form`() {
    val kept =
      listOf(
        KeptRange("http://host:13380/api/items/a/file/1", 0, 1_000),
        KeptRange("https://host/abs/api/items/a/file/2?x=1", 5, 70_000_000_000),
      )

    assertEquals(kept, ReserveWindowState.decode(ReserveWindowState.encode(kept)))
  }

  @Test
  fun `nothing or broken lines give no ranges`() {
    assertTrue(ReserveWindowState.decode(null).isEmpty())
    assertTrue(ReserveWindowState.decode("").isEmpty())
    assertEquals(
      listOf(KeptRange("k", 1, 2)),
      ReserveWindowState.decode("x 2 k\n1 2 k\n3 4\n"),
    )
  }
}
