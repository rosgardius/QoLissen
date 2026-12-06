package io.github.rosgardius.qolissen.downloads.ui

import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.MaterialTheme.typography
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import coil3.ImageLoader
import coil3.request.ImageRequest
import io.github.rosgardius.qolissen.a11y.moveAccessibilityFocus
import io.github.rosgardius.qolissen.downloads.DownloadNotices
import io.github.rosgardius.qolissen.update.ui.ScreenLayout
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.grakovne.lissen.R
import org.grakovne.lissen.domain.PlayingChapter
import org.grakovne.lissen.ui.components.AsyncShimmeringImage
import org.grakovne.lissen.ui.components.BookCoverKey
import org.grakovne.lissen.ui.components.ImageFetcher.Companion.LocalOnlyKey
import org.grakovne.lissen.ui.screens.settings.composable.SettingsTopAppBar
import org.grakovne.lissen.viewmodel.PlayerViewModel

/**
 * The download queue and the downloaded books, on two tabs that also follow a swipe. Replaces the upstream screen of
 * cached items: the books there now show their size, how many chapters are on the device, and can be downloaded to
 * the end.
 *
 * A row of a book is one node for a screen reader: Jieshuo walks the children of a merged node one by one, so the
 * children are cleared and the row says it all.
 */
@Composable
fun DownloadsScreen(
  onBack: () -> Unit,
  imageLoader: ImageLoader,
  viewModel: DownloadsViewModel = hiltViewModel(),
  playerViewModel: PlayerViewModel = hiltViewModel(),
) {
  val initialPage = rememberSaveable { DownloadsTab.take().ordinal }
  val pager = rememberPagerState(initialPage = initialPage) { DownloadsTab.entries.size }
  val scope = rememberCoroutineScope()

  Toasts(viewModel)

  // the player lets go of a book whose files go away, as upstream does
  fun releasePlayer(bookIds: Collection<String>) {
    if (playerViewModel.book.value?.id in bookIds) playerViewModel.clearPlayingBook()
  }

  ScreenLayout(
    topBar = { SettingsTopAppBar(title = stringResource(R.string.qol_downloads_title), onBack = onBack) },
  ) {
    PrimaryTabRow(selectedTabIndex = pager.currentPage) {
      DownloadsTab.entries.forEach { entry ->
        Tab(
          selected = pager.currentPage == entry.ordinal,
          onClick = { scope.launch { pager.animateScrollToPage(entry.ordinal) } },
          text = {
            Text(
              stringResource(
                when (entry) {
                  DownloadsTab.QUEUE -> R.string.qol_downloads_tab_queue
                  DownloadsTab.DOWNLOADED -> R.string.qol_downloads_tab_downloaded
                },
              ),
            )
          },
        )
      }
    }

    HorizontalPager(
      state = pager,
      modifier = Modifier.weight(1f).fillMaxWidth(),
    ) { page ->
      when (DownloadsTab.entries[page]) {
        DownloadsTab.QUEUE -> QueueTab(viewModel, imageLoader)
        DownloadsTab.DOWNLOADED -> DownloadedTab(viewModel, imageLoader, ::releasePlayer)
      }
    }
  }
}

@Composable
private fun QueueTab(
  viewModel: DownloadsViewModel,
  imageLoader: ImageLoader,
) {
  val state by viewModel.queueState.collectAsState()
  var confirmCancel by remember { mutableStateOf(false) }
  val focusAfter = rememberFocusAfterRemoval(state.rows.map { it.itemId }.toSet())

  if (state.rows.isEmpty() && state.summary == null) {
    Empty(R.string.qol_downloads_queue_empty)
    return
  }

  LazyColumn(modifier = Modifier.fillMaxSize()) {
    state.summary?.let { summary ->
      item(key = "summary") { Summary(summary) }
    }

    if (state.rows.isNotEmpty()) {
      item(key = "controls") {
        Row(
          modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          OutlinedButton(
            onClick = { if (state.paused) viewModel.resume() else viewModel.pause() },
            modifier = Modifier.weight(1f),
          ) {
            Text(stringResource(if (state.paused) R.string.qol_download_action_continue else R.string.qol_download_action_pause))
          }

          OutlinedButton(onClick = { confirmCancel = true }, modifier = Modifier.weight(1f).testTag(CANCEL_ALL_TAG)) {
            Text(stringResource(R.string.qol_downloads_cancel_all))
          }
        }
        HorizontalDivider()
      }
    }

    itemsIndexed(state.rows, key = { _, row -> row.itemId }) { index, row ->
      Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Row(
          modifier =
            Modifier
              .weight(1f)
              .testTag(QUEUE_ROW_TAG + row.itemId)
              .clearAndSetSemantics { contentDescription = "${row.title}, ${row.status}" },
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Cover(row.itemId, imageLoader, localOnly = false, size = 48.dp)
          Spacer(Modifier.width(12.dp))
          Column {
            Text(row.title, style = typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(row.status, style = typography.bodyMedium, color = colorScheme.onBackground.copy(alpha = 0.7f))
          }
        }

        Spacer(Modifier.width(8.dp))

        OutlinedButton(
          onClick = {
            val target =
              when {
                state.rows.size == 1 -> EMPTY_TAG
                index == 0 -> CANCEL_ALL_TAG
                else -> QUEUE_ROW_TAG + state.rows[index - 1].itemId
              }
            focusAfter(row.itemId, target)
            viewModel.cancel(row.itemId)
          },
          modifier = Modifier.widthIn(min = BUTTON_MIN_WIDTH),
        ) {
          Text(stringResource(R.string.qol_downloads_cancel_book))
        }
      }
    }
  }

  if (confirmCancel) {
    Confirm(
      title = stringResource(R.string.qol_downloads_cancel_all_question),
      text = stringResource(R.string.qol_downloads_cancel_all_text),
      confirm = stringResource(R.string.qol_downloads_cancel_all),
      onConfirm = viewModel::cancelAll,
      onDismiss = { confirmCancel = false },
    )
  }
}

/** Three nodes, each read on its own: the book, the progress, the bytes and speed. */
@Composable
private fun Summary(summary: DownloadNotices.Summary) {
  Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
    Text(summary.heading, style = typography.titleMedium)

    summary.percent?.let { percent ->
      Spacer(Modifier.height(8.dp))
      LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
    }

    summary.details?.let {
      Spacer(Modifier.height(8.dp))
      Text(it, style = typography.bodyMedium)
    }
  }
}

@Composable
private fun DownloadedTab(
  viewModel: DownloadsViewModel,
  imageLoader: ImageLoader,
  releasePlayer: (Collection<String>) -> Unit,
) {
  val context = LocalContext.current
  val books by viewModel.downloaded.collectAsState()
  val queue by viewModel.queueState.collectAsState()
  val queued = queue.rows.map { it.itemId }.toSet()
  var confirmDelete by remember { mutableStateOf(false) }
  val focusAfter = rememberFocusAfterRemoval(books.orEmpty().map { it.book.id }.toSet())

  val list = books ?: return

  if (list.isEmpty()) {
    Empty(R.string.qol_downloads_downloaded_empty)
    return
  }

  val totalBytes = list.sumOf { it.bytes }

  LazyColumn(modifier = Modifier.fillMaxSize()) {
    item(key = "total") {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          pluralStringResource(R.plurals.qol_downloads_total, list.size, list.size, Formatter.formatShortFileSize(context, totalBytes)),
          style = typography.bodyLarge,
          modifier = Modifier.weight(1f),
        )
        OutlinedButton(
          onClick = { confirmDelete = true },
          modifier = Modifier.widthIn(min = BUTTON_MIN_WIDTH).testTag(DELETE_ALL_TAG),
        ) {
          Text(stringResource(R.string.qol_downloads_delete_all))
        }
      }
      HorizontalDivider()
    }

    itemsIndexed(list, key = { _, row -> row.book.id }) { index, row ->
      DownloadedBook(
        row = row,
        queued = row.book.id in queued,
        imageLoader = imageLoader,
        onRest = { viewModel.downloadRest(row.book) },
        onDelete = {
          val target =
            when {
              list.size == 1 -> EMPTY_TAG
              index == 0 -> DELETE_ALL_TAG
              else -> DOWNLOADED_ROW_TAG + list[index - 1].book.id
            }
          focusAfter(row.book.id, target)
          releasePlayer(listOf(row.book.id))
          viewModel.delete(row.book)
        },
        onDeleteChapter = { chapter ->
          releasePlayer(listOf(row.book.id))
          viewModel.deleteChapter(row.book, chapter)
        },
      )
      HorizontalDivider()
    }
  }

  if (confirmDelete) {
    val size = Formatter.formatShortFileSize(context, totalBytes)
    Confirm(
      title = stringResource(R.string.qol_downloads_delete_all_question),
      text =
        when (queue.rows.isEmpty()) {
          true -> stringResource(R.string.qol_downloads_delete_all_text, size)
          false -> stringResource(R.string.qol_downloads_delete_all_text_queue, size)
        },
      confirm = stringResource(R.string.qol_downloads_delete_all),
      onConfirm = {
        releasePlayer(list.map { it.book.id })
        viewModel.deleteAll()
      },
      onDismiss = { confirmDelete = false },
    )
  }
}

/** The book is one node with its actions beside it, one under the other; expanded, its chapters on the device. */
@Composable
private fun DownloadedBook(
  row: DownloadedRow,
  queued: Boolean,
  imageLoader: ImageLoader,
  onRest: () -> Unit,
  onDelete: () -> Unit,
  onDeleteChapter: (PlayingChapter) -> Unit,
) {
  val context = LocalContext.current
  var expanded by rememberSaveable(row.book.id) { mutableStateOf(false) }
  val book = row.book

  val facts =
    listOfNotNull(
      Formatter.formatShortFileSize(context, row.bytes),
      if (row.partial) pluralStringResource(R.plurals.qol_downloads_chapters_of, row.chapters, row.cachedChapters, row.chapters) else null,
      if (queued) stringResource(R.string.qol_downloads_in_queue) else null,
    ).joinToString(", ")

  val author = book.author?.takeIf { it.isNotBlank() }
  val description = listOfNotNull(book.title, author, facts).joinToString(", ")
  val expandedText = stringResource(if (expanded) R.string.qol_downloads_expanded else R.string.qol_downloads_collapsed)

  Column(modifier = Modifier.fillMaxWidth()) {
    // as tall as the book: the actions share its height
    Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
      Row(
        modifier =
          Modifier
            .weight(1f)
            .fillMaxHeight()
            .testTag(DOWNLOADED_ROW_TAG + book.id)
            .clickable(role = Role.Button) { expanded = !expanded }
            .clearAndSetSemantics {
              contentDescription = description
              stateDescription = expandedText
              role = Role.Button
              onClick {
                expanded = !expanded
                true
              }
            }.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Cover(book.id, imageLoader, localOnly = true, size = 56.dp)

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
          Text(
            book.title,
            style = typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
          author?.let {
            Text(it, style = typography.bodyMedium, color = colorScheme.onBackground.copy(alpha = 0.6f), maxLines = 1)
          }
          Text(facts, style = typography.bodySmall, color = colorScheme.onBackground.copy(alpha = 0.7f))
        }

        Icon(
          imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
          contentDescription = null,
          modifier = Modifier.size(24.dp),
        )
      }

      Column(
        modifier = Modifier.width(ACTIONS_WIDTH).fillMaxHeight().padding(end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        if (row.partial && !queued) {
          Action(R.string.qol_downloads_download_rest, onRest)
        }
        Action(R.string.qol_downloads_delete, onDelete)
      }
    }

    if (expanded) {
      book.chapters.filter { it.available }.forEach { chapter ->
        Row(
          modifier = Modifier.fillMaxWidth().padding(start = 84.dp, end = 16.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(chapter.title, style = typography.bodyMedium, modifier = Modifier.weight(1f))
          TextButton(onClick = { onDeleteChapter(chapter) }) {
            Text(stringResource(R.string.qol_downloads_delete_chapter))
          }
        }
      }

      Spacer(Modifier.height(8.dp))
    }
  }
}

/** Takes its share of the column's height: alone, all of it. */
@Composable
private fun ColumnScope.Action(
  text: Int,
  onClick: () -> Unit,
) {
  OutlinedButton(
    onClick = onClick,
    modifier = Modifier.weight(1f).fillMaxWidth(),
    contentPadding = PaddingValues(horizontal = 8.dp),
  ) {
    Text(stringResource(text), maxLines = 2, textAlign = TextAlign.Center)
  }
}

@Composable
private fun Cover(
  bookId: String,
  imageLoader: ImageLoader,
  localOnly: Boolean,
  size: Dp,
) {
  val context = LocalContext.current

  val request =
    remember(bookId, localOnly) {
      ImageRequest
        .Builder(context)
        .data(BookCoverKey(bookId))
        .apply { if (localOnly) extras[LocalOnlyKey] = true }
        .build()
    }

  AsyncShimmeringImage(
    imageRequest = request,
    imageLoader = imageLoader,
    contentDescription = null,
    contentScale = ContentScale.FillBounds,
    modifier = Modifier.size(size).clip(RoundedCornerShape(4.dp)),
    error = painterResource(R.drawable.cover_fallback),
  )
}

@Composable
private fun Confirm(
  title: String,
  text: String,
  confirm: String,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(text) },
    // both buttons in one row, composed as they stand: Material composes the confirm button first
    confirmButton = {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = onDismiss) { Text(stringResource(R.string.qol_downloads_no)) }
        TextButton(onClick = {
          onDismiss()
          onConfirm()
        }) { Text(confirm) }
      }
    },
  )
}

/** In the middle of the page, which is one node: a touch anywhere on the page finds it. */
@Composable
private fun Empty(text: Int) {
  val label = stringResource(text)

  Box(
    modifier =
      Modifier
        .fillMaxSize()
        .testTag(EMPTY_TAG)
        .clearAndSetSemantics { contentDescription = label },
    contentAlignment = Alignment.Center,
  ) {
    Text(label, style = typography.bodyLarge, textAlign = TextAlign.Center, modifier = Modifier.padding(24.dp))
  }
}

/**
 * The screen reader's focus would fall to the top of the screen when the focused book goes away; instead it goes to
 * the node that stood before it. Returns what to call on the removal: the key of the book and the test tag of that
 * node.
 */
@Composable
private fun rememberFocusAfterRemoval(keys: Set<String>): (removed: String, target: String) -> Unit {
  val view = LocalView.current
  var pending by remember { mutableStateOf<Pair<String, String>?>(null) }

  LaunchedEffect(keys, pending) {
    val (removed, target) = pending ?: return@LaunchedEffect
    if (removed in keys) return@LaunchedEffect

    // the list and an empty page settle a little after the book goes; clearing [pending] restarts this effect, so last
    var attempt = 0
    while (attempt++ < FOCUS_ATTEMPTS) {
      delay(FOCUS_STEP_MS)
      if (view.moveAccessibilityFocus(target)) break
    }
    pending = null
  }

  return { removed, target -> pending = removed to target }
}

/** Outcomes of actions: a toast is spoken by every screen reader, wherever the focus is. */
@Composable
private fun Toasts(viewModel: DownloadsViewModel) {
  val context = LocalContext.current
  val shown = remember { arrayOfNulls<Toast>(1) }

  LaunchedEffect(viewModel) {
    viewModel.messages.collect { text ->
      // let the screen reader finish with the button first
      delay(ANNOUNCE_DELAY_MS)
      shown[0]?.cancel()
      shown[0] = Toast.makeText(context, text, Toast.LENGTH_LONG).also { it.show() }
    }
  }
}

private val BUTTON_MIN_WIDTH = 120.dp

private const val EMPTY_TAG = "qol_downloads_empty"
private const val CANCEL_ALL_TAG = "qol_downloads_cancel_all"
private const val DELETE_ALL_TAG = "qol_downloads_delete_all"
private const val QUEUE_ROW_TAG = "qol_downloads_queued_"
private const val DOWNLOADED_ROW_TAG = "qol_downloads_book_"
private const val FOCUS_ATTEMPTS = 20
private const val FOCUS_STEP_MS = 100L
private val ACTIONS_WIDTH = 136.dp
private const val ANNOUNCE_DELAY_MS = 500L
