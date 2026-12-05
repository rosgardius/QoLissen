package io.github.rosgardius.qolissen.covers

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CoverImagesTest {
  @Test
  fun `covers a pixel or two off square count as square`() {
    assertTrue(CoverImages.isNearSquare(3000, 3002))
    assertTrue(CoverImages.isNearSquare(1501, 1500))
    assertTrue(CoverImages.isNearSquare(1000, 1020))
    assertFalse(CoverImages.isNearSquare(1000, 1100))
    assertFalse(CoverImages.isNearSquare(1000, 1500))
  }

  @Test
  fun `keeps square covers that fit and redraws the rest`() {
    assertTrue(CoverImages.keepsAsIs(1024, 1024))
    assertTrue(CoverImages.keepsAsIs(400, 401))
    assertFalse(CoverImages.keepsAsIs(1500, 1501))
    assertFalse(CoverImages.keepsAsIs(800, 1000))
  }

  @Test
  fun `a square cover is never larger than the cover size`() {
    assertEquals(1024, CoverImages.squareSide(3000, 2000))
    assertEquals(1024, CoverImages.squareSide(1024, 1536))
    assertEquals(600, CoverImages.squareSide(400, 600))
  }

  @Test
  fun `subsamples while the long side stays at least the target`() {
    assertEquals(1, CoverImages.sampleSize(1500, 1500, 1024))
    assertEquals(2, CoverImages.sampleSize(3000, 3002, 1024))
    assertEquals(4, CoverImages.sampleSize(4096, 4096, 1024))
    assertEquals(1, CoverImages.sampleSize(600, 400, 600))
  }
}
