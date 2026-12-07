package io.github.rosgardius.qolissen.downloads.ui

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.MaterialTheme.typography
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rosgardius.qolissen.downloads.DownloadControl
import io.github.rosgardius.qolissen.downloads.DownloadQueue
import io.github.rosgardius.qolissen.downloads.SeriesDownloads
import io.github.rosgardius.qolissen.recent.ProgressReset
import io.github.rosgardius.qolissen.ui.ConfirmDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.grakovne.lissen.R
import org.grakovne.lissen.content.LissenMediaProvider
import org.grakovne.lissen.content.cache.persistent.LocalCacheStorage
import org.grakovne.lissen.content.cache.persistent.api.CachedBookRepository
import org.grakovne.lissen.domain.LibraryType
import org.grakovne.lissen.domain.downloadableSeries
import org.grakovne.lissen.persistence.preferences.LibraryPreferences
import org.grakovne.lissen.ui.components.LissenModalBottomSheet
import javax.inject.Inject

/** What the long press on a book or a series offers. */
enum class BookAction { DOWNLOAD, DOWNLOAD_REST, CANCEL, DOWNLOAD_SERIES, DELETE, RESET_PROGRESS }

/** The state of a book's download. [inSeries] null: not known until the book is fetched. */
data class BookDownloadState(
  val queued: Boolean,
  val cachedChapters: Int,
  val chapters: Int,
  val offline: Boolean,
  val inSeries: Boolean? = false,
) {
  /** Downloading needs the network: "Downloaded only" offers none, as the player does. */
  val actions: List<BookAction>
    get() =
      listOfNotNull(
        when {
          queued -> BookAction.CANCEL
          offline -> null
          cachedChapters == 0 -> BookAction.DOWNLOAD
          cachedChapters < chapters -> BookAction.DOWNLOAD_REST
          else -> null
        },
        BookAction.DOWNLOAD_SERIES.takeIf { inSeries == true && offline.not() },
        BookAction.DELETE.takeIf { cachedChapters > 0 },
      )
}

/** What a long press is on. */
sealed interface ActionSubject {
  val title: String

  data class Book(
    val itemId: String,
    override val title: String,
    /** Null when the row does not tell (a card of "Continue listening"): the sheet asks the book. */
    val inSeries: Boolean?,
    /** A card of "Continue listening": its progress can be reset there. */
    val continueListening: Boolean = false,
  ) : ActionSubject

  data class Series(
    val seriesId: String,
    override val title: String,
  ) : ActionSubject
}

/** The downloads of every book at once, for the actions of the rows. */
data class DownloadsSnapshot(
  /** Books of the user in the queue; an automatic download is no download of the user. */
  val queued: Set<String> = emptySet(),
  /** Cached and all chapters by book. */
  val chapters: Map<String, Pair<Int, Int>> = emptyMap(),
  val offline: Boolean = false,
) {
  fun state(subject: ActionSubject.Book): BookDownloadState {
    val (cached, all) = chapters[subject.itemId] ?: (0 to 0)
    return BookDownloadState(subject.itemId in queued, cached, all, offline, subject.inSeries)
  }

  fun actions(subject: ActionSubject): List<BookAction> =
    when (subject) {
      is ActionSubject.Book -> {
        state(subject).actions +
          listOfNotNull(BookAction.RESET_PROGRESS.takeIf { subject.continueListening && offline.not() })
      }

      is ActionSubject.Series -> {
        listOfNotNull(BookAction.DOWNLOAD_SERIES.takeIf { offline.not() })
      }
    }
}

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
@HiltViewModel
class BookActionsViewModel
  @Inject
  constructor(
    queue: DownloadQueue,
    database: LocalCacheStorage,
    private val cachedBooks: CachedBookRepository,
    private val mediaProvider: LissenMediaProvider,
    private val control: DownloadControl,
    private val series: SeriesDownloads,
    private val preferences: LibraryPreferences,
    private val progressReset: ProgressReset,
  ) : ViewModel() {
    private val chapters =
      database.invalidationTracker
        .createFlow(CHAPTERS_TABLE)
        .debounce(RELOAD_DEBOUNCE_MS)
        .mapLatest { withContext(Dispatchers.IO) { database.chapterCounts() } }

    val snapshot: StateFlow<DownloadsSnapshot> =
      combine(queue.entries, chapters, preferences.forceCacheFlow) { entries, counts, offline ->
        DownloadsSnapshot(
          queued = entries.filterNot { it.auto }.mapTo(HashSet()) { it.itemId },
          chapters = counts,
          offline = offline,
        )
      }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), DownloadsSnapshot())

    /** Podcasts have none: a whole podcast may be hundreds of episodes. */
    fun available(): Boolean = preferences.getPreferredLibraryType() == LibraryType.LIBRARY

    /** Whether the book is in a series, from the cache or the server; null when neither tells. */
    suspend fun inSeries(itemId: String): Boolean? {
      val book =
        cachedBooks.fetchBook(itemId)
          ?: mediaProvider.fetchBook(itemId, LibraryType.LIBRARY).fold(onSuccess = { it }, onFailure = { null })
          ?: return null

      return book.downloadableSeries() != null
    }

    /** The outcome for a toast. */
    suspend fun run(
      action: BookAction,
      subject: ActionSubject,
    ): Message? =
      when {
        action == BookAction.DOWNLOAD_SERIES -> {
          downloadSeries(subject)
        }

        subject !is ActionSubject.Book -> {
          null
        }

        action == BookAction.CANCEL -> {
          control.cancel(subject.itemId)
          Message(R.string.qol_downloads_toast_cancelled)
        }

        action == BookAction.RESET_PROGRESS -> {
          when (progressReset.reset(subject.itemId)) {
            true -> Message(R.string.qol_progress_reset_done, removed = subject.itemId)
            false -> Message(R.string.qol_progress_reset_failed)
          }
        }

        action == BookAction.DELETE -> {
          control.delete(subject.itemId)
          Message(R.string.qol_downloads_toast_deleted)
        }

        else -> {
          Message(R.string.qol_downloads_toast_queued).takeIf {
            control.download(subject.itemId, subject.title, LibraryType.LIBRARY)
          }
        }
      }

    private suspend fun downloadSeries(subject: ActionSubject): Message {
      val libraryId = preferences.getPreferredLibrary()?.id ?: return Message(R.string.qol_groups_download_failed)

      val target =
        when (subject) {
          is ActionSubject.Series -> {
            subject.seriesId to subject.title
          }

          is ActionSubject.Book -> {
            val book =
              cachedBooks.fetchBook(subject.itemId)
                ?: mediaProvider.fetchBook(subject.itemId, LibraryType.LIBRARY).fold(onSuccess = { it }, onFailure = { null })
            book?.downloadableSeries()?.let { found -> found.id?.let { it to found.name } }
          }
        } ?: return Message(R.string.qol_groups_download_failed)

      return when (val outcome = series.download(libraryId, target.first, target.second)) {
        is SeriesDownloads.Outcome.Queued -> Message(R.plurals.qol_groups_download_queued, outcome.books)
        SeriesDownloads.Outcome.NothingToDo -> Message(R.string.qol_groups_download_nothing)
        SeriesDownloads.Outcome.Failed -> Message(R.string.qol_groups_download_failed)
      }
    }

    /** A string, or a plural when [count] is given. */
    data class Message(
      val text: Int,
      val count: Int? = null,
      /** The book whose card leaves "Continue listening": its progress is gone. */
      val removed: String? = null,
    )

    private companion object {
      const val STOP_TIMEOUT_MS = 5_000L
      const val RELOAD_DEBOUNCE_MS = 300L
      const val CHAPTERS_TABLE = "book_chapters"

      fun LocalCacheStorage.chapterCounts(): Map<String, Pair<Int, Int>> =
        query("SELECT bookId, SUM(isCached), COUNT(*) FROM book_chapters GROUP BY bookId", null).use { cursor ->
          buildMap { while (cursor.moveToNext()) put(cursor.getString(0), cursor.getInt(1) to cursor.getInt(2)) }
        }
    }
  }

/** The long press and the screen reader's actions of one row. */
class RowActions(
  /** For the screen reader: what the long press does. */
  val label: String,
  val onLongClick: () -> Unit,
  /** Each action of the sheet on its own: Jieshuo lists them in its menu of actions. */
  val custom: List<CustomAccessibilityAction>,
  /** Of a card of "Continue listening": the screen reader's focus is put on it when a card next to it goes. */
  val testTag: String? = null,
)

/** Makes the actions of rows; the sheet is shown by [rememberBookActions] that made it. */
class BookActions internal constructor(
  private val label: String,
  private val snapshot: DownloadsSnapshot,
  private val names: Map<BookAction, String>,
  private val onOpen: (ActionSubject) -> Unit,
  private val onRun: (BookAction, ActionSubject) -> Unit,
) {
  /** Null when there is nothing to do with it. */
  fun row(subject: ActionSubject): RowActions? {
    val actions = snapshot.actions(subject)
    // a card does not tell the series: the sheet asks, the reader's actions go without it
    val unknownSeries = subject is ActionSubject.Book && subject.inSeries == null
    if (actions.isEmpty() && unknownSeries.not()) return null

    return RowActions(
      label = label,
      onLongClick = { onOpen(subject) },
      custom =
        actions.map { action ->
          CustomAccessibilityAction(names.getValue(action)) {
            onRun(action, subject)
            true
          }
        },
      testTag = (subject as? ActionSubject.Book)?.takeIf { it.continueListening }?.let { continueListeningTag(it.itemId) },
    )
  }

  fun book(
    itemId: String,
    title: String,
    series: String?,
  ) = row(ActionSubject.Book(itemId, title, inSeries = series.isNullOrBlank().not()))
}

private data class Target(
  val subject: ActionSubject,
  val actions: List<BookAction>,
  val state: BookDownloadState?,
)

/** False where there is no Hilt to give the view model: tests of the rows in a plain activity. */
val LocalBookActionsEnabled = staticCompositionLocalOf { true }

/** The test tag of the card of [itemId] in "Continue listening". */
fun continueListeningTag(itemId: String) = "$CONTINUE_LISTENING_TAG$itemId"

/**
 * Null where books have no actions (a podcast library). Shows the sheet of the row it opened, and asks before an action
 * that cannot be undone. [onProgressReset] gets the book whose progress was reset.
 */
@Composable
fun rememberBookActions(onProgressReset: (String) -> Unit = {}): BookActions? {
  if (LocalBookActionsEnabled.current.not()) return null

  val viewModel: BookActionsViewModel = hiltViewModel()
  if (remember(viewModel) { viewModel.available() }.not()) return null

  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val snapshot by viewModel.snapshot.collectAsStateWithLifecycle()
  val label = stringResource(R.string.qol_book_actions)
  val names = BookAction.entries.associateWith { stringResource(it.text) }
  var target by remember { mutableStateOf<Target?>(null) }
  var asking by remember { mutableStateOf<Pair<BookAction, ActionSubject>?>(null) }
  val onRemoved by rememberUpdatedState(onProgressReset)

  val perform: (BookAction, ActionSubject) -> Unit = { action, subject ->
    scope.launch {
      val message = viewModel.run(action, subject) ?: return@launch
      message.removed?.let(onRemoved)
      announce(context, message)
    }
  }

  val run: (BookAction, ActionSubject) -> Unit = { action, subject ->
    when (action) {
      BookAction.RESET_PROGRESS -> asking = action to subject
      else -> perform(action, subject)
    }
  }

  val open: (ActionSubject) -> Unit = { subject ->
    scope.launch {
      val known =
        when {
          subject is ActionSubject.Book && subject.inSeries == null -> subject.copy(inSeries = viewModel.inSeries(subject.itemId))
          else -> subject
        }
      val current = viewModel.snapshot.value
      val actions = current.actions(known)
      if (actions.isNotEmpty()) target = Target(known, actions, (known as? ActionSubject.Book)?.let { current.state(it) })
    }
  }

  target?.let { shown ->
    BookActionsSheet(
      target = shown,
      onAction = { action ->
        target = null
        run(action, shown.subject)
      },
      onDismiss = { target = null },
    )
  }

  asking?.let { (action, subject) ->
    ConfirmDialog(
      title = stringResource(R.string.qol_progress_reset_question),
      text = stringResource(R.string.qol_progress_reset_text, subject.title),
      confirm = stringResource(R.string.qol_progress_reset_confirm),
      onConfirm = { perform(action, subject) },
      onDismiss = { asking = null },
      dismiss = stringResource(R.string.qol_progress_reset_cancel),
    )
  }

  return BookActions(label, snapshot, names, open, run)
}

// let the screen reader finish with the sheet first
private suspend fun announce(
  context: Context,
  message: BookActionsViewModel.Message,
) {
  delay(ANNOUNCE_DELAY_MS)

  val text =
    when (val count = message.count) {
      null -> context.getString(message.text)
      else -> context.resources.getQuantityString(message.text, count, count)
    }

  Toast.makeText(context, text, Toast.LENGTH_LONG).show()
}

@Composable
private fun BookActionsSheet(
  target: Target,
  onAction: (BookAction) -> Unit,
  onDismiss: () -> Unit,
) {
  val state = target.state
  val facts =
    listOfNotNull(
      if (state != null && state.cachedChapters in 1 until state.chapters) {
        pluralStringResource(R.plurals.qol_downloads_chapters_of, state.chapters, state.cachedChapters, state.chapters)
      } else {
        null
      },
      if (state?.queued == true) stringResource(R.string.qol_downloads_in_queue) else null,
    ).joinToString(", ")

  LissenModalBottomSheet(onDismissRequest = onDismiss, scrollable = false) {
    Column(
      modifier =
        Modifier
          .fillMaxWidth()
          .padding(horizontal = 16.dp)
          .padding(bottom = 16.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Text(
        text = target.subject.title,
        style = typography.bodyLarge,
        modifier = Modifier.semantics { heading() },
      )

      if (facts.isNotEmpty()) {
        Text(
          text = facts,
          style = typography.bodyMedium,
          color = colorScheme.onBackground.copy(alpha = 0.6f),
        )
      }

      target.actions.forEachIndexed { index, action ->
        if (index > 0) HorizontalDivider()

        ListItem(
          headlineContent = { Text(text = stringResource(action.text), style = typography.bodyMedium) },
          modifier =
            Modifier
              .fillMaxWidth()
              .testTag("$ACTION_TAG${action.name}")
              .clickable(role = Role.Button) { onAction(action) },
        )
      }
    }
  }
}

private val BookAction.text: Int
  get() =
    when (this) {
      BookAction.DOWNLOAD -> R.string.qol_book_actions_download
      BookAction.DOWNLOAD_REST -> R.string.qol_downloads_download_rest
      BookAction.CANCEL -> R.string.qol_book_actions_cancel
      BookAction.DOWNLOAD_SERIES -> R.string.qol_groups_download_series
      BookAction.DELETE -> R.string.qol_book_actions_delete
      BookAction.RESET_PROGRESS -> R.string.qol_progress_reset
    }

private const val ACTION_TAG = "qol_book_action_"
private const val CONTINUE_LISTENING_TAG = "qol_continue_listening_"

private const val ANNOUNCE_DELAY_MS = 500L
