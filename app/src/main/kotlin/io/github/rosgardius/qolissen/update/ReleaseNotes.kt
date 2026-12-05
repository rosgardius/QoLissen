package io.github.rosgardius.qolissen.update

sealed interface NotesBlock {
  val text: String

  data class Heading(
    override val text: String,
  ) : NotesBlock

  data class Item(
    override val text: String,
  ) : NotesBlock

  data class Paragraph(
    override val text: String,
  ) : NotesBlock
}

/** Release descriptions: the release manifest carries them in markdown, by language. */
object ReleaseNotes {
  private const val DEFAULT_LANGUAGE = "en"

  private val heading = Regex("^#{1,6}\\s+(.*)$")
  private val item = Regex("^[-*+]\\s+(.*)$")
  private val link = Regex("\\[([^\\]]+)]\\([^)]*\\)")

  /** The text in [language], else in English, else none. */
  fun localized(
    notes: Map<String, String>,
    language: String,
  ): String = notes[language] ?: notes[DEFAULT_LANGUAGE] ?: ""

  /** Headings, list items and plain lines of a small markdown text. */
  fun parse(text: String): List<NotesBlock> =
    text
      .lines()
      .map { it.trim() }
      .filter { it.isNotEmpty() && !it.all { char -> char == '-' || char == '*' || char == '_' } }
      .map { line ->
        heading.matchEntire(line)?.let { return@map NotesBlock.Heading(plain(it.groupValues[1])) }
        item.matchEntire(line)?.let { return@map NotesBlock.Item(plain(it.groupValues[1])) }
        NotesBlock.Paragraph(plain(line))
      }

  private fun plain(text: String): String =
    text
      .replace(link, "$1")
      .replace("**", "")
      .replace("`", "")
      .trim()
}
