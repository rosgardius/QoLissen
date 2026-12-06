package io.github.rosgardius.qolissen.downloads

import org.grakovne.lissen.content.cache.common.findRelatedFiles
import org.grakovne.lissen.domain.BookFile
import org.grakovne.lissen.domain.PlayingChapter

/**
 * The chapters of a download that become playable as its files are done: a chapter is given out once, when the
 * last of its files is on disk. A chapter without files of its own is never given out here.
 */
class ReadyChapters(
  chapters: List<PlayingChapter>,
  files: List<BookFile>,
) {
  private val waiting: MutableMap<PlayingChapter, MutableSet<String>> =
    chapters
      .associateWithTo(LinkedHashMap()) { chapter -> findRelatedFiles(chapter, files).mapTo(HashSet()) { it.id } }
      .filterTo(LinkedHashMap()) { (_, missing) -> missing.isNotEmpty() }

  /** The chapters whose last missing file is [fileId], in the order they were given. */
  fun fileDone(fileId: String): List<PlayingChapter> {
    val ready = waiting.filter { (_, missing) -> missing.remove(fileId) && missing.isEmpty() }.keys.toList()
    ready.forEach { waiting.remove(it) }
    return ready
  }
}
