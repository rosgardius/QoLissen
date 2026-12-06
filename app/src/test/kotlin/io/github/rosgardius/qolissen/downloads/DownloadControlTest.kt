package io.github.rosgardius.qolissen.downloads

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class DownloadControlTest {
  @TempDir
  lateinit var dir: File

  @Test
  fun `a cancel drops the parts of files and keeps the complete ones`() {
    listOf("f1", "f2.part", "f2.etag", "cover.img").forEach { File(dir, it).writeText("x") }

    DownloadControl.dropParts(dir)

    assertEquals(setOf("f1", "cover.img"), dir.list()!!.toSet())
  }

  @Test
  fun `a book without a folder is fine`() {
    DownloadControl.dropParts(File(dir, "missing"))
  }
}
