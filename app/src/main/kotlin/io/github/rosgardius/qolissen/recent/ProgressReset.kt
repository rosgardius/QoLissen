package io.github.rosgardius.qolissen.recent

import io.github.rosgardius.qolissen.finished.withoutMarks
import org.grakovne.lissen.channel.audiobookshelf.common.api.AudioBookShelfApiService
import org.grakovne.lissen.channel.common.OperationError
import org.grakovne.lissen.channel.common.OperationResult
import org.grakovne.lissen.content.cache.persistent.api.OfflineSessionRepository
import org.grakovne.lissen.content.cache.persistent.dao.CachedBookDao
import org.grakovne.lissen.content.cache.persistent.dao.CachedFinishedMarkDao
import org.grakovne.lissen.playback.MediaRepository
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Resets the progress of a book, as the book page of the ABS web client does: the server deletes it, and so does the
 * device. Whatever would bring the old progress back goes first: the book in the player, its sessions not yet sent and
 * its mark of the player's settings.
 */
@Singleton
class ProgressReset
  @Inject
  constructor(
    private val api: AudioBookShelfApiService,
    private val books: CachedBookDao,
    private val sessions: OfflineSessionRepository,
    private val ownMarks: CachedFinishedMarkDao,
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

      player.closeBook(listOf(itemId))

      sessions.drop(sessions.fetch().filter { it.libraryItemId == itemId }.map { it.id })

      if (ownMarks.withoutMarks(listOf(itemId)) { progressId == null || delete(progressId) }.not()) return false

      books.deleteMediaProgress(itemId)
      Timber.d("Reset the progress of $itemId")
      return true
    }

    private suspend fun delete(progressId: String): Boolean =
      when (val deleted = api.makeRequest { it.dropLibraryItemProgress(progressId) }) {
        is OperationResult.Success -> true
        is OperationResult.Error -> deleted.code == OperationError.NotFoundError
      }
  }
