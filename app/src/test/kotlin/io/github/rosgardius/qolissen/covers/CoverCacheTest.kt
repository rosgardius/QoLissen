package io.github.rosgardius.qolissen.covers

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class CoverCacheTest {
  private val day = 24 * 60 * 60 * 1000L

  @Test
  fun `writes over an existing file and leaves no temp file`(
    @TempDir dir: File,
  ) {
    val dest = File(dir, "cover").apply { writeText("old") }

    CoverCache.writeAtomically(dest) { it.writeText("new") }

    assertEquals("new", dest.readText())
    assertEquals(listOf("cover"), dir.list()!!.toList())
  }

  @Test
  fun `keeps the old file and leaves no temp file when the write fails`(
    @TempDir dir: File,
  ) {
    val dest = File(dir, "cover").apply { writeText("old") }

    runCatching { CoverCache.writeAtomically(dest) { error("broken") } }

    assertEquals("old", dest.readText())
    assertEquals(listOf("cover"), dir.list()!!.toList())
  }

  @Test
  fun `evicts the least recently used covers down to the trim target`(
    @TempDir dir: File,
  ) {
    val now = System.currentTimeMillis()
    val files =
      (0 until 10).map { index ->
        File(dir, "c$index").apply {
          writeBytes(ByteArray(100))
          setLastModified(now - (10 - index) * day)
        }
      }

    CoverCache.trim(dir, 900)

    // 80 % of the limit: the three oldest go
    assertEquals(listOf(false, false, false), files.take(3).map { it.exists() })
    assertTrue(files.drop(3).all { it.exists() })
  }

  @Test
  fun `a touched cover outlives older untouched ones`(
    @TempDir dir: File,
  ) {
    val now = System.currentTimeMillis()
    val old = File(dir, "old").apply { writeBytes(ByteArray(100)) }.apply { setLastModified(now - 3 * day) }
    val used = File(dir, "used").apply { writeBytes(ByteArray(100)) }.apply { setLastModified(now - 5 * day) }

    CoverCache.touch(used, now)
    CoverCache.trim(dir, 150)

    assertFalse(old.exists())
    assertTrue(used.exists())
  }

  @Test
  fun `trims when added files take the folder over the limit`(
    @TempDir dir: File,
  ) {
    val now = System.currentTimeMillis()
    val first = File(dir, "first").apply { writeBytes(ByteArray(100)) }.apply { setLastModified(now - day) }
    CoverCache.added(first, 250)
    val second = File(dir, "second").apply { writeBytes(ByteArray(100)) }
    CoverCache.added(second, 250)
    assertTrue(first.exists())

    val third = File(dir, "third").apply { writeBytes(ByteArray(100)) }
    CoverCache.added(third, 250)

    assertFalse(first.exists())
    assertTrue(second.exists())
    assertTrue(third.exists())
  }

  @Test
  fun `names series covers by series and books`(
    @TempDir dir: File,
  ) {
    val cover = CoverCache.groupCoverFile(dir, "ser-1", listOf("b1", "b2"))

    assertTrue(CoverCache.isGroupCoverName(cover.name))
    assertTrue(cover.name.startsWith(CoverCache.groupCoverFile(dir, "ser-1", listOf("b3")).name.substringBefore('-')))
    assertFalse(cover.name == CoverCache.groupCoverFile(dir, "ser-2", listOf("b1", "b2")).name)
    assertFalse(CoverCache.isGroupCoverName(CoverCache.partialGroupCoverFile(dir, "ser-1", listOf("b1")).name))
  }

  @Test
  fun `deletes old temp and partial files and files of an earlier naming`(
    @TempDir dir: File,
  ) {
    val now = System.currentTimeMillis()
    val current = CoverCache.groupCoverFile(dir, "ser-1", listOf("b1")).apply { writeText("x") }
    val oldTemp = File(dir, "group_cover_123.tmp").apply { writeText("x") }.apply { setLastModified(now - day) }
    val freshTemp = File(dir, "cover-456.tmp").apply { writeText("x") }
    val oldPartial = CoverCache.partialGroupCoverFile(dir, "ser-2", listOf("b1")).apply { writeText("x") }
    oldPartial.setLastModified(now - day)
    val earlierNaming = File(dir, "a".repeat(64)).apply { writeText("x") }

    val deleted = CoverCache.deleteLeftovers(dir, now, CoverCache::isGroupCoverName)

    assertEquals(3, deleted)
    assertTrue(current.exists())
    assertTrue(freshTemp.exists())
    assertFalse(oldTemp.exists())
    assertFalse(oldPartial.exists())
    assertFalse(earlierNaming.exists())
  }
}
