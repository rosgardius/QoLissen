package io.github.rosgardius.qolissen.groups

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.MaterialTheme.typography
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import coil3.ImageLoader
import coil3.request.ImageRequest
import io.github.rosgardius.qolissen.covers.coversShown
import io.github.rosgardius.qolissen.downloads.ui.DownloadsBanner
import io.github.rosgardius.qolissen.downloads.ui.rememberBookActions
import io.github.rosgardius.qolissen.ui.Scaffold
import kotlinx.coroutines.delay
import org.grakovne.lissen.R
import org.grakovne.lissen.common.LibraryGrouping
import org.grakovne.lissen.ui.components.AsyncShimmeringImage
import org.grakovne.lissen.ui.components.AuthorCoverKey
import org.grakovne.lissen.ui.extensions.spokenDuration
import org.grakovne.lissen.ui.navigation.AppNavigationService
import org.grakovne.lissen.ui.screens.library.composables.BookMetadataComposable
import org.grakovne.lissen.ui.screens.library.composables.GroupCoverStack
import org.grakovne.lissen.ui.screens.library.composables.GroupDrawableCover
import org.grakovne.lissen.ui.screens.library.composables.LibraryItemCoverSize
import org.grakovne.lissen.ui.screens.library.composables.LibraryItemRowComposable
import org.grakovne.lissen.ui.screens.library.composables.MiniPlayerComposable
import org.grakovne.lissen.viewmodel.PlayerViewModel
import kotlin.math.roundToInt

/** Registers the group screen in the app's navigation graph. */
fun NavGraphBuilder.groupScreen(
  navigation: AppNavigationService,
  imageLoader: ImageLoader,
) {
  composable(
    route = ROUTE_GROUP_PATTERN,
    arguments =
      GROUP_PATH_ARGS.map { navArgument(it) { type = NavType.StringType } } +
        GROUP_QUERY_ARGS.map {
          navArgument(it) {
            type = NavType.StringType
            nullable = true
          }
        },
  ) {
    GroupScreen(navigation = navigation, imageLoader = imageLoader)
  }
}

/** A series, author, genre, narrator or playlist on a screen of its own: totals, downloads and its books. */
@Composable
fun GroupScreen(
  navigation: AppNavigationService,
  imageLoader: ImageLoader,
  viewModel: GroupViewModel = hiltViewModel(),
  playerViewModel: PlayerViewModel = hiltViewModel(),
) {
  val ref = viewModel.ref

  if (ref == null) {
    LaunchedEffect(Unit) { navigation.goBack() }
    return
  }

  val state by viewModel.state.collectAsState()
  val playingBook by playerViewModel.book.collectAsState()

  // shown again after the player: the progress may have changed
  LaunchedEffect(Unit) {
    playerViewModel.updatePlayingItem()
    viewModel.refresh()
  }

  DownloadToasts(viewModel)

  Scaffold(
    topBar = { GroupTopBar(title = ref.title, onBack = navigation::goBack) },
    bottomBar = {
      Column {
        DownloadsBanner(onOpen = { navigation.showCachedItemsSettings() })

        playingBook?.let {
          Surface(shadowElevation = 4.dp) {
            MiniPlayerComposable(
              navController = navigation,
              book = it,
              imageLoader = imageLoader,
              playerViewModel = playerViewModel,
              libraryType = it.libraryType,
            )
          }
        }
      }
    },
    modifier =
      Modifier
        .testTag("qolGroupScreen")
        .systemBarsPadding()
        .fillMaxSize(),
  ) { innerPadding ->
    LazyColumn(
      modifier =
        Modifier
          .padding(innerPadding)
          .fillMaxSize(),
      contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    ) {
      item(key = "header") {
        GroupHeader(ref = ref, state = state, imageLoader = imageLoader)
      }

      if (ref.kind == GroupKind.SERIES && state.items.isNotEmpty() && !viewModel.offline()) {
        item(key = "download") {
          OutlinedButton(
            onClick = viewModel::downloadSeries,
            modifier =
              Modifier
                .padding(top = 8.dp, bottom = 4.dp)
                .testTag("qolGroupDownload"),
          ) {
            Icon(imageVector = Icons.Outlined.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.qol_groups_download_series))
          }
        }
      }

      when {
        state.items.isEmpty() && state.loading -> {
          item(key = "loading") { LoadingRow() }
        }

        state.items.isEmpty() -> {
          item(key = "empty") {
            Text(
              text = stringResource(if (state.failed) R.string.qol_groups_failed else R.string.qol_groups_empty),
              style = typography.bodyMedium,
              modifier = Modifier.padding(vertical = 16.dp),
            )
          }
        }

        else -> {
          val sequenceWidth = "0".repeat(state.items.maxOf { (it as? GroupItem.BookItem)?.sequence?.length ?: 1 })

          items(state.items, key = { item -> "item_${item.book.id}_${(item as? GroupItem.EpisodeItem)?.episodeId.orEmpty()}" }) { item ->
            when (item) {
              is GroupItem.BookItem -> {
                GroupBookRow(
                  item = item,
                  facts = state.facts[item.book.id],
                  grouping = ref.kind.grouping(),
                  sequenceWidth = sequenceWidth,
                  imageLoader = imageLoader,
                  navigation = navigation,
                )
              }

              is GroupItem.EpisodeItem -> {
                GroupEpisodeRow(item = item, imageLoader = imageLoader, navigation = navigation)
              }
            }
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GroupTopBar(
  title: String,
  onBack: () -> Unit,
) {
  TopAppBar(
    title = {
      Text(
        text = title,
        style = typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.semantics { heading() },
        color = colorScheme.onSurface,
      )
    },
    navigationIcon = {
      IconButton(onClick = onBack) {
        Icon(
          imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
          contentDescription = stringResource(R.string.a11y_back),
          tint = colorScheme.onSurface,
        )
      }
    },
  )
}

@Composable
private fun GroupHeader(
  ref: GroupRef,
  state: GroupState,
  imageLoader: ImageLoader,
) {
  val secondary =
    typography.bodyMedium.copy(color = colorScheme.onBackground.copy(alpha = 0.7f))

  Row(
    modifier =
      Modifier
        .fillMaxWidth()
        .padding(horizontal = 4.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (coversShown()) {
      GroupCover(ref = ref, state = state, imageLoader = imageLoader)

      Spacer(Modifier.width(16.dp))
    }

    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      ref.subtitle?.let { Text(text = it, style = secondary) }

      if (state.items.isNotEmpty()) {
        val count = state.items.size
        val plurals = if (ref.kind == GroupKind.PLAYLIST) R.plurals.playlist_items_count else R.plurals.series_books_count
        Text(text = pluralStringResource(plurals, count, count), style = secondary)
      }

      state.totals?.let { totals ->
        Text(text = stringResource(R.string.qol_groups_duration, roundedDuration(totals.duration)), style = secondary)

        when {
          totals.finished == totals.books -> {
            Text(text = stringResource(R.string.qol_groups_all_finished), style = secondary)
          }

          totals.remaining < totals.duration -> {
            Text(text = stringResource(R.string.qol_groups_remaining, roundedDuration(totals.remaining)), style = secondary)
          }
        }

        if (totals.finished in 1 until totals.books) {
          Text(text = stringResource(R.string.qol_groups_finished_count, totals.finished, totals.books), style = secondary)
        }
      }
    }
  }
}

@Composable
private fun GroupCover(
  ref: GroupRef,
  state: GroupState,
  imageLoader: ImageLoader,
) {
  when (ref.kind) {
    GroupKind.SERIES, GroupKind.PLAYLIST -> {
      val coverIds =
        ref.coverItemIds.ifEmpty {
          state.items
            .map { it.book.id }
            .distinct()
            .take(3)
        }
      if (coverIds.isEmpty()) {
        // the vector has no size of its own, and an Image with FillBounds fails to draw it
        GroupDrawableCover(R.drawable.cover_fallback_png)
      } else {
        GroupCoverStack(groupId = ref.id, coverItemIds = coverIds, imageLoader = imageLoader)
      }
    }

    GroupKind.AUTHOR -> {
      val context = LocalContext.current
      val request = remember(ref.id) { ImageRequest.Builder(context).data(AuthorCoverKey(ref.id)).build() }
      AsyncShimmeringImage(
        imageRequest = request,
        imageLoader = imageLoader,
        contentDescription = null,
        contentScale = ContentScale.FillBounds,
        modifier =
          Modifier
            .size(LibraryItemCoverSize)
            .aspectRatio(1f)
            .clip(RoundedCornerShape(4.dp)),
        error = painterResource(R.drawable.author_fallback),
      )
    }

    GroupKind.GENRE -> {
      GroupDrawableCover(R.drawable.genre_fallback)
    }

    GroupKind.NARRATOR -> {
      GroupDrawableCover(R.drawable.narrator_fallback)
    }
  }
}

@Composable
private fun GroupBookRow(
  item: GroupItem.BookItem,
  facts: BookFacts?,
  grouping: LibraryGrouping,
  sequenceWidth: String,
  imageLoader: ImageLoader,
  navigation: AppNavigationService,
) {
  val book = item.book
  val actions = rememberBookActions()

  LibraryItemRowComposable(
    coverItemId = book.id,
    title = book.title,
    testTag = "bookItem_${book.id}",
    imageLoader = imageLoader,
    onClick = { navigation.showPlayer(book.id, book.title, book.subtitle) },
    leading = item.sequence?.let { { SequenceLabel(number = it, widthReserve = sequenceWidth) } },
    actions = actions?.book(book.id, book.title, book.series),
    metadata = {
      BookMetadataComposable(book, grouping)

      facts?.let {
        Text(
          text = factsLine(it),
          style = typography.bodyMedium.copy(color = colorScheme.onBackground.copy(alpha = 0.6f)),
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
      }
    },
  )
}

@Composable
private fun factsLine(facts: BookFacts): String {
  val duration = roundedDuration(facts.duration)
  return when {
    facts.finished -> stringResource(R.string.qol_groups_book_finished, duration)
    facts.started -> stringResource(R.string.qol_groups_book_left, duration, roundedDuration(facts.remaining))
    else -> duration
  }
}

@Composable
private fun GroupEpisodeRow(
  item: GroupItem.EpisodeItem,
  imageLoader: ImageLoader,
  navigation: AppNavigationService,
) {
  val podcast = item.book

  LibraryItemRowComposable(
    coverItemId = podcast.id,
    title = item.title,
    testTag = "playlistEpisodeItem_${podcast.id}_${item.episodeId}",
    imageLoader = imageLoader,
    onClick = { navigation.showPlayer(podcast.id, podcast.title, podcast.subtitle, chapterId = item.episodeId) },
    metadata = {
      Text(
        text = podcast.title,
        style = typography.bodyMedium.copy(color = colorScheme.onBackground.copy(alpha = 0.6f)),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    },
  )
}

/** The number of a book in its series, right-aligned in the width of the longest one (as the library shows it). */
@Composable
private fun SequenceLabel(
  number: String,
  widthReserve: String,
) {
  val style =
    MaterialTheme.typography.bodyMedium.copy(
      fontWeight = FontWeight.Medium,
      color = colorScheme.onBackground.copy(alpha = 0.5f),
    )

  Box(
    modifier = Modifier.padding(end = 10.dp),
    contentAlignment = Alignment.CenterEnd,
  ) {
    Text(text = widthReserve, style = style, maxLines = 1, modifier = Modifier.alpha(0f))
    Text(text = number, style = style, maxLines = 1)
  }
}

@Composable
private fun LoadingRow() {
  val label = stringResource(R.string.qol_groups_loading)

  Box(
    modifier =
      Modifier
        .fillMaxWidth()
        .padding(vertical = 24.dp)
        .semantics { contentDescription = label },
    contentAlignment = Alignment.Center,
  ) {
    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp, color = colorScheme.primary)
  }
}

/** Says how the series download went: a toast is spoken by every screen reader, wherever the focus is. */
@Composable
private fun DownloadToasts(viewModel: GroupViewModel) {
  val context = LocalContext.current
  val shown = remember { arrayOfNulls<Toast>(1) }

  LaunchedEffect(viewModel) {
    viewModel.downloads.collect { outcome ->
      val text =
        when (outcome) {
          is DownloadOutcome.Queued -> {
            context.resources.getQuantityString(
              R.plurals.qol_groups_download_queued,
              outcome.books,
              outcome.books,
            )
          }

          DownloadOutcome.NothingToDo -> {
            context.getString(R.string.qol_groups_download_nothing)
          }

          DownloadOutcome.Failed -> {
            context.getString(R.string.qol_groups_download_failed)
          }
        }

      // let the screen reader finish with the button first
      delay(ANNOUNCE_DELAY_MS)
      shown[0]?.cancel()
      shown[0] = Toast.makeText(context, text, Toast.LENGTH_LONG).also { it.show() }
    }
  }
}

/** Whole minutes: seconds of a sum over hours of audio are noise. */
@Composable
private fun roundedDuration(seconds: Double): String {
  val total = seconds.roundToInt()
  val minutes = ((seconds / 60.0).roundToInt() * 60)
  return spokenDuration(if (minutes > 0) minutes else total)
}

private fun GroupKind.grouping(): LibraryGrouping =
  when (this) {
    GroupKind.SERIES -> LibraryGrouping.SERIES
    GroupKind.AUTHOR -> LibraryGrouping.AUTHOR
    GroupKind.GENRE -> LibraryGrouping.GENRE
    GroupKind.NARRATOR -> LibraryGrouping.NARRATOR
    GroupKind.PLAYLIST -> LibraryGrouping.PLAYLIST
  }

private const val ANNOUNCE_DELAY_MS = 500L
