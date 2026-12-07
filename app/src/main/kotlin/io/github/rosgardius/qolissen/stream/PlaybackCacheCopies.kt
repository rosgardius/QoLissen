package io.github.rosgardius.qolissen.stream

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import org.grakovne.lissen.content.LissenMediaProvider
import org.grakovne.lissen.domain.BookFile
import org.grakovne.lissen.domain.DetailedItem
import org.grakovne.lissen.playback.MediaRepository
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Drops the copy that the player's cache holds of a book file which the downloads have put on disk: the player reads
 * the downloaded file, and the copy would only take the place twice. The file the player reads now and the next one
 * are left: the player may be writing them.
 */
@Singleton
@OptIn(UnstableApi::class)
class PlaybackCacheCopies
  @Inject
  constructor(
    private val cache: Cache,
    private val mediaProvider: LissenMediaProvider,
    private val mediaRepository: MediaRepository,
  ) {
    fun drop(
      bookId: String,
      fileId: String,
    ) {
      val playing = mediaRepository.playingBook.value
      if (playing?.id == bookId && fileId in readNow(playing)) return

      val key =
        runCatching { mediaProvider.providePreferredChannel().provideFileUri(bookId, fileId).toString() }.getOrNull()
          ?: return
      if (cache.getCachedSpans(key).isEmpty()) return

      Timber.d("Dropping the playback cache copy of $bookId/$fileId: it is downloaded")
      cache.removeResource(key)
    }

    private fun readNow(book: DetailedItem): Set<String> {
      val index = fileAt(book.files, mediaRepository.totalPosition.value)
      return book.files
        .drop(index)
        .take(2)
        .map { it.id }
        .toSet()
    }

    companion object {
      /** The index of the file playing at [position] of the book. */
      fun fileAt(
        files: List<BookFile>,
        position: Double,
      ): Int {
        var start = 0.0
        files.forEachIndexed { index, file ->
          start += file.duration
          if (position < start) return index
        }
        return (files.size - 1).coerceAtLeast(0)
      }
    }
  }
