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

/**
 * Release descriptions. The release workflow puts each language between hidden markers:
 * `<!-- notes:en -->` … `<!-- /notes:en -->`, the same for `ru`. Older releases have none,
 * their whole body is shown.
 */
object ReleaseNotes {
  private const val DEFAULT_LANGUAGE = "en"

  private val comment = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
  private val heading = Regex("^#{1,6}\\s+(.*)$")
  private val item = Regex("^[-*+]\\s+(.*)$")
  private val link = Regex("\\[([^\\]]+)]\\([^)]*\\)")

  /** The text in [language], else in English, else the whole body. */
  fun localized(
    body: String,
    language: String,
  ): String =
    section(body, language)
      ?: section(body, DEFAULT_LANGUAGE)
      ?: body.replace(comment, "")

  private fun section(
    body: String,
    language: String,
  ): String? {
    val start = "<!-- notes:$language -->"
    val end = "<!-- /notes:$language -->"
    val from = body.indexOf(start).takeIf { it >= 0 } ?: return null
    val to = body.indexOf(end, from).takeIf { it >= 0 } ?: return null
    return body.substring(from + start.length, to).trim()
  }

  /** Headings, list items and plain lines of a small markdown text. */
  fun parse(text: String): List<NotesBlock> =
    text
      .replace(comment, "")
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
