package io.github.rosgardius.qolissen.downloads.ui

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.rosgardius.qolissen.downloads.DownloadControl
import io.github.rosgardius.qolissen.downloads.DownloadNotices
import io.github.rosgardius.qolissen.downloads.DownloadProgress
import io.github.rosgardius.qolissen.downloads.DownloadQueue
import io.github.rosgardius.qolissen.downloads.DownloadTracker
import io.github.rosgardius.qolissen.downloads.QueuedDownload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.grakovne.lissen.R
import org.grakovne.lissen.content.LissenMediaProvider
import org.grakovne.lissen.content.cache.persistent.ContentCachingManager
import org.grakovne.lissen.content.cache.persistent.ContentCachingService
import org.grakovne.lissen.content.cache.persistent.LocalCacheStorage
import org.grakovne.lissen.content.cache.persistent.OfflineBookStorageProperties
import org.grakovne.lissen.content.cache.persistent.api.CachedBookRepository
import org.grakovne.lissen.domain.AllItemsDownloadOption
import org.grakovne.lissen.domain.ContentCachingTask
import org.grakovne.lissen.domain.DetailedItem
import org.grakovne.lissen.domain.PlayingChapter
import timber.log.Timber
import java.io.Serializable
import javax.inject.Inject

data class QueueRow(
  val itemId: String,
  val title: String,
  val status: String,
)

data class QueueState(
  /** Null when nothing is queued and nothing runs. */
  val summary: DownloadNotices.Summary?,
  val paused: Boolean,
  val rows: List<QueueRow>,
)

data class DownloadedRow(
  val book: DetailedItem,
  val bytes: Long,
  val cachedChapters: Int,
  val chapters: Int,
) {
  val partial: Boolean get() = cachedChapters < chapters
}

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
@HiltViewModel
class DownloadsViewModel
  @Inject
  constructor(
    @param:ApplicationContext private val context: Context,
    private val queue: DownloadQueue,
    tracker: DownloadTracker,
    private val control: DownloadControl,
    private val notices: DownloadNotices,
    private val cachedBooks: CachedBookRepository,
    private val cachingManager: ContentCachingManager,
    private val storage: OfflineBookStorageProperties,
    private val mediaProvider: LissenMediaProvider,
    database: LocalCacheStorage,
  ) : ViewModel() {
    private val titles = MutableStateFlow<Map<String, String>>(emptyMap())
    private val titlesAsked = mutableSetOf<String>()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)

    /** Outcomes of the user's actions, for a toast. */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    val queueState: StateFlow<QueueState> =
      combine(queue.entries, queue.paused, tracker.progress, titles) { entries, paused, progress, known ->
        val user = entries.filterNot { it.auto }
        user.forEach { askTitle(it) }

        val summary =
          when {
            user.isEmpty() && (progress == null || progress.bookCount == 0) -> null
            else -> notices.summary(progress, userPaused = paused, queued = user.size)
          }

        QueueState(
          summary = summary,
          paused = paused,
          rows = user.map { QueueRow(it.itemId, it.title ?: known[it.itemId] ?: "…", status(it.itemId, paused, progress)) },
        )
      }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), QueueState(null, false, emptyList()))

    /** Null until the first load. Follows the cache: chapters recorded as they download, deleted books. */
    val downloaded: StateFlow<List<DownloadedRow>?> =
      database.invalidationTracker
        .createFlow(BOOKS_TABLE, CHAPTERS_TABLE)
        .debounce(RELOAD_DEBOUNCE_MS)
        .mapLatest { withContext(Dispatchers.IO) { loadDownloaded() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    private fun status(
      itemId: String,
      paused: Boolean,
      progress: DownloadProgress?,
    ): String =
      when {
        paused -> {
          context.getString(R.string.qol_downloads_state_paused)
        }

        progress?.state == DownloadProgress.State.Waiting -> {
          context.getString(R.string.qol_downloads_state_stopped)
        }

        progress?.itemId != itemId -> {
          context.getString(R.string.qol_downloads_state_queued)
        }

        progress.state is DownloadProgress.State.Paused -> {
          context.getString(R.string.qol_download_paused_title)
        }

        else -> {
          val total = progress.bookTotalBytes
          when {
            total != null -> {
              val bytes = context.getString(R.string.qol_download_progress_bytes, notices.size(progress.bookDoneBytes), notices.size(total))
              context.getString(R.string.qol_downloads_state_running_bytes, bytes)
            }

            else -> {
              context.getString(R.string.qol_downloads_state_running)
            }
          }
        }
      }

    // entries queued by an older version carry no title: the cache may know it, the server does
    private fun askTitle(entry: QueuedDownload) {
      if (entry.title != null || titlesAsked.add(entry.itemId).not()) return

      viewModelScope.launch {
        val title =
          cachedBooks.fetchBook(entry.itemId)?.title
            ?: mediaProvider.fetchBook(entry.itemId, entry.libraryType).fold(onSuccess = { it.title }, onFailure = { null })

        if (title != null) titles.update { it + (entry.itemId to title) }
      }
    }

    private suspend fun loadDownloaded(): List<DownloadedRow> =
      cachedBooks.fetchCachedItems().map { book ->
        DownloadedRow(
          book = book,
          bytes =
            storage
              .provideBookCache(book.id)
              .walkTopDown()
              .filter { it.isFile }
              .sumOf { it.length() },
          cachedChapters = book.chapters.count { it.available },
          chapters = book.chapters.size,
        )
      }

    fun pause() {
      control.pause()
      say(R.string.qol_download_user_paused_title)
    }

    fun resume() {
      control.resume()
      say(R.string.qol_downloads_toast_continued)
    }

    fun cancel(itemId: String) =
      viewModelScope.launch {
        control.cancel(itemId)
        say(R.string.qol_downloads_toast_cancelled)
      }

    fun cancelAll() =
      viewModelScope.launch {
        control.cancelAll()
        say(R.string.qol_downloads_toast_cancelled_all)
      }

    /** The whole book: a retry takes only the chapters that are missing. */
    fun downloadRest(book: DetailedItem) {
      Timber.d("User action: download the rest of ${book.id}")

      val task =
        ContentCachingTask(
          itemId = book.id,
          options = AllItemsDownloadOption,
          currentPosition = 0.0,
          libraryType = book.libraryType,
          title = book.title,
        )

      val intent =
        Intent(context, ContentCachingService::class.java).apply {
          action = ContentCachingService.CACHE_ITEM_ACTION
          putExtra(ContentCachingService.CACHING_TASK_EXTRA, task as Serializable)
        }

      if (ContentCachingService.requestStart(context, intent)) say(R.string.qol_downloads_toast_queued)
    }

    /** A queued book is cancelled first: its files are written until its download winds down. */
    fun delete(book: DetailedItem) =
      viewModelScope.launch {
        Timber.d("User action: delete the download of ${book.id}")
        if (queue.contains(book.id)) control.cancel(book.id)
        cachingManager.dropCache(book.id)
        say(R.string.qol_downloads_toast_deleted)
      }

    /** Every downloaded book, and the whole queue with it: the automatic downloads too. */
    fun deleteAll() =
      viewModelScope.launch {
        Timber.d("User action: delete all downloads")
        control.cancelAll()
        cachingManager.dropAllCache()
        say(R.string.qol_downloads_toast_deleted_all)
      }

    /** The last chapter on the device takes the book with it, as upstream does. */
    fun deleteChapter(
      book: DetailedItem,
      chapter: PlayingChapter,
    ) = viewModelScope.launch {
      val last = book.chapters.none { it.available && it.id != chapter.id }

      when {
        last -> {
          delete(book).join()
        }

        else -> {
          cachingManager.dropCache(book, chapter)
          say(R.string.qol_downloads_toast_chapter_deleted)
        }
      }
    }

    private fun say(text: Int) {
      _messages.tryEmit(context.getString(text))
    }

    private companion object {
      const val STOP_TIMEOUT_MS = 5_000L
      const val RELOAD_DEBOUNCE_MS = 500L
      const val BOOKS_TABLE = "detailed_books"
      const val CHAPTERS_TABLE = "book_chapters"
    }
  }
