package io.github.rosgardius.qolissen.recent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.grakovne.lissen.channel.audiobookshelf.common.api.AudioBookShelfApiService
import org.grakovne.lissen.channel.common.OperationError
import org.grakovne.lissen.channel.common.OperationResult
import org.grakovne.lissen.content.cache.persistent.api.OfflineSessionRepository
import org.grakovne.lissen.content.cache.persistent.dao.CachedBookDao
import org.grakovne.lissen.playback.MediaRepository
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Resets the progress of a book, as the book page of the ABS web client does: the server deletes it, and so does the
 * device. Whatever would bring the old position back goes first: the book in the player and its sessions not yet sent.
 */
@Singleton
class ProgressReset
  @Inject
  constructor(
    private val api: AudioBookShelfApiService,
    private val books: CachedBookDao,
    private val sessions: OfflineSessionRepository,
    private val player: MediaRepository,
  ) {
    /** False when the server could not be asked or did not delete it; the device keeps its progress then. */
    suspend fun reset(itemId: String): Boolean {
      // the server finds the progress by its own id; none there: only the device has one
      val progressId =
        when (val found = api.makeRequest { it.fetchLibraryItemProgress(itemId) }) {
          is OperationResult.Success -> found.data.id ?: return false
          is OperationResult.Error -> if (found.code == OperationError.NotFoundError) null else return false
        }

      if (player.playingBook.value?.id == itemId) {
        withContext(Dispatchers.Main) { player.clearPlayingBook() }
        // the player reports its position once more as it stops
        delay(PLAYER_SETTLE_MS)
      }

      sessions.drop(sessions.fetch().filter { it.libraryItemId == itemId }.map { it.id })

      if (progressId != null && delete(progressId).not()) return false

      books.deleteMediaProgress(itemId)
      Timber.d("Reset the progress of $itemId")
      return true
    }

    private suspend fun delete(progressId: String): Boolean =
      when (val deleted = api.makeRequest { it.dropLibraryItemProgress(progressId) }) {
        is OperationResult.Success -> true
        is OperationResult.Error -> deleted.code == OperationError.NotFoundError
      }

    private companion object {
      const val PLAYER_SETTLE_MS = 1_500L
    }
  }
