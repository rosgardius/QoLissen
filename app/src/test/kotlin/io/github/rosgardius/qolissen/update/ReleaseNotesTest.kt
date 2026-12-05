package io.github.rosgardius.qolissen.update

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ReleaseNotesTest {
  private val body =
    """
    <!-- notes:en -->
    ## New
    - Updates from the app
    <!-- /notes:en -->

    ---

    ### Русский

    <!-- notes:ru -->
    ## Новое
    - Обновления из приложения
    <!-- /notes:ru -->
    """.trimIndent()

  @Test
  fun `picks the language of the phone`() {
    assertEquals("## Новое\n- Обновления из приложения", ReleaseNotes.localized(body, "ru"))
  }

  @Test
  fun `falls back to English`() {
    assertEquals("## New\n- Updates from the app", ReleaseNotes.localized(body, "de"))
  }

  @Test
  fun `reads a language hidden in a comment`() {
    val hidden =
      """
      <!-- notes:en -->
      ## New
      - Updates from the app
      <!-- /notes:en -->

      <!-- notes:ru
      ## Новое
      - Обновления из приложения
      /notes:ru -->
      """.trimIndent()

    assertEquals("## Новое\n- Обновления из приложения", ReleaseNotes.localized(hidden, "ru"))
    assertEquals("## New\n- Updates from the app", ReleaseNotes.localized(hidden, "de"))
  }

  @Test
  fun `a body without markers is shown whole`() {
    assertEquals("Based on Lissen 1.13.6.\n\n- fix: a thing", ReleaseNotes.localized("Based on Lissen 1.13.6.\n\n- fix: a thing", "ru"))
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
