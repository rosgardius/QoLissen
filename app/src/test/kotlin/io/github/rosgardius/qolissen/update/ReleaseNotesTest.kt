package io.github.rosgardius.qolissen.update

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ReleaseNotesTest {
  private val notes = mapOf("en" to "## New\n- Updates from the app", "ru" to "## Новое\n- Обновления из приложения")

  @Test
  fun `picks the language of the phone`() {
    assertEquals("## Новое\n- Обновления из приложения", ReleaseNotes.localized(notes, "ru"))
  }

  @Test
  fun `falls back to English`() {
    assertEquals("## New\n- Updates from the app", ReleaseNotes.localized(notes, "de"))
  }

  @Test
  fun `no notes give no text`() {
    assertEquals("", ReleaseNotes.localized(emptyMap(), "ru"))
  }

  @Test
  fun `parses headings, items and lines`() {
    val blocks = ReleaseNotes.parse("## Fixed\n- **Bold** and `code` and [a link](https://x)\n\n---\nPlain line")

    assertEquals(
      listOf(
        NotesBlock.Heading("Fixed"),
        NotesBlock.Item("Bold and code and a link"),
        NotesBlock.Paragraph("Plain line"),
      ),
      blocks,
    )
  }
}
