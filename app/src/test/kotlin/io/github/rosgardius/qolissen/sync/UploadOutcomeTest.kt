package io.github.rosgardius.qolissen.sync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class UploadOutcomeTest {
  @Test
  fun `a transient failure is retried`() {
    assertEquals(UploadOutcome.RETRY, uploadOutcome(retry = true, remainingIds = listOf("a"), writtenId = null))
  }

  @Test
  fun `done when everything went up`() {
    assertEquals(UploadOutcome.DONE, uploadOutcome(retry = false, remainingIds = emptyList(), writtenId = "w"))
  }

  @Test
  fun `looks again later when only the session being written is left`() {
    assertEquals(UploadOutcome.LATER, uploadOutcome(retry = false, remainingIds = listOf("w"), writtenId = "w"))
  }

  @Test
  fun `sessions a retry would not fix wait for the next trigger`() {
    assertEquals(UploadOutcome.DONE, uploadOutcome(retry = false, remainingIds = listOf("a"), writtenId = null))
    assertEquals(UploadOutcome.DONE, uploadOutcome(retry = false, remainingIds = listOf("a", "w"), writtenId = "w"))
  }
}
