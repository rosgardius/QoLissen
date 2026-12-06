package io.github.rosgardius.qolissen.downloads

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.grakovne.lissen.common.RunningComponent
import org.grakovne.lissen.content.cache.persistent.api.CachedBookRepository
import org.grakovne.lissen.domain.DetailedItem
import org.grakovne.lissen.playback.MediaRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A book played from the cache keeps the availability of its chapters from the moment it was opened, and the player
 * neither seeks into nor selects a chapter that is not available. Chapters arrive while the book downloads, so the
 * availability of the playing book follows the cache.
 */
@Singleton
class PlayingChapterAvailability
  @Inject
  constructor(
    private val mediaRepository: MediaRepository,
    private val bookRepository: CachedBookRepository,
  ) : RunningComponent {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun onCreate() {
      scope.launch {
        mediaRepository.playingBook
          .map { book -> book?.takeIf { it.localProvided }?.id }
          .distinctUntilChanged()
          .flatMapLatest { bookId ->
            when (bookId) {
              null -> emptyFlow()
              else -> bookRepository.provideCachedChapterIds(bookId).map { bookId to it.toSet() }
            }
          }.collect { (bookId, cachedIds) -> mediaRepository.updateChapterAvailability(bookId, cachedIds) }
      }
    }

    companion object {
      /** [book] with the chapters in [cachedIds] available and the rest not, or null when nothing changes. */
      fun withCachedChapters(
        book: DetailedItem,
        cachedIds: Set<String>,
      ): DetailedItem? {
        if (book.chapters.all { it.available == (it.id in cachedIds) }) return null
        return book.copy(chapters = book.chapters.map { it.copy(available = it.id in cachedIds) })
      }
    }
  }

@Module
@InstallIn(SingletonComponent::class)
interface PlayingChapterAvailabilityModule {
  @Binds
  @IntoSet
  fun bindPlayingChapterAvailability(component: PlayingChapterAvailability): RunningComponent
}
