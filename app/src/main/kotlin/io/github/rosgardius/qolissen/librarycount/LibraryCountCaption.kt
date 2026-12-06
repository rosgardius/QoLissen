package io.github.rosgardius.qolissen.librarycount

import android.content.Context
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import kotlinx.coroutines.flow.StateFlow
import org.grakovne.lissen.R
import org.grakovne.lissen.common.LibraryGrouping
import org.grakovne.lissen.common.effectiveIn
import org.grakovne.lissen.common.supportsHideCompleted
import org.grakovne.lissen.domain.LibraryType

/**
 * How many entries the library list holds, under the library title: books, series, authors and so
 * on, following the grouping. The number is the total the list's first page already brings; only the
 * series grouping asks once more, for the books outside a series (the list mixes both).
 */
@Composable
fun LibraryCountCaption(
  count: StateFlow<Int>,
  grouping: LibraryGrouping,
  visible: Boolean,
  viewModel: LibraryCountViewModel = hiltViewModel(),
) {
  val total by count.collectAsState()
  val settings by viewModel.settings.collectAsState()
  val standalone by viewModel.standalone.collectAsState()
  val effective = grouping.effectiveIn(settings.libraryType)

  LaunchedEffect(total, effective, settings) {
    if (effective == LibraryGrouping.SERIES && total > 0) viewModel.loadStandalone(total)
  }

  if (!visible || total <= 0) return

  val text = caption(LocalContext.current, total, effective, settings, standalone) ?: return

  Text(
    text = text,
    style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier =
      Modifier
        .fillMaxWidth()
        .padding(top = 2.dp),
  )
}

private fun caption(
  context: Context,
  total: Int,
  grouping: LibraryGrouping,
  settings: CountSettings,
  standalone: StandaloneCount?,
): String? {
  val resources = context.resources

  fun plural(
    id: Int,
    n: Int,
  ) = resources.getQuantityString(id, n, n)

  val main =
    when (grouping) {
      LibraryGrouping.NONE -> {
        when (settings.libraryType) {
          LibraryType.PODCAST -> plural(R.plurals.qol_count_podcasts, total)
          else -> plural(R.plurals.qol_count_books, total)
        }
      }

      LibraryGrouping.SERIES -> {
        val outside = standalone?.takeIf { it.total == total }?.books ?: return null
        listOfNotNull(
          plural(R.plurals.qol_count_series, total - outside).takeIf { total > outside },
          plural(R.plurals.qol_count_outside_series, outside).takeIf { outside > 0 },
        ).joinToString(", ")
      }

      LibraryGrouping.AUTHOR -> {
        plural(R.plurals.qol_count_authors, total)
      }

      LibraryGrouping.GENRE -> {
        plural(R.plurals.qol_count_genres, total)
      }

      LibraryGrouping.NARRATOR -> {
        plural(R.plurals.qol_count_narrators, total)
      }

      LibraryGrouping.PLAYLIST -> {
        plural(R.plurals.qol_count_playlists, total)
      }
    }

  val hideCompleted =
    settings.hideCompleted &&
      settings.libraryType == LibraryType.LIBRARY &&
      (settings.downloadedOnly || grouping.supportsHideCompleted())

  return listOfNotNull(
    main,
    context.getString(R.string.qol_count_downloaded_only).takeIf { settings.downloadedOnly },
    context.getString(R.string.qol_count_finished_hidden).takeIf { hideCompleted },
  ).joinToString(", ")
}
