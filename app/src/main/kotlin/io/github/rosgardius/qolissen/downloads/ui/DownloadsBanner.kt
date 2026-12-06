package io.github.rosgardius.qolissen.downloads.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.MaterialTheme.typography
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import org.grakovne.lissen.R

/** Above the mini player of the library and the group screens while the queue holds books of the user; a tap opens the queue. */
@Composable
fun DownloadsBanner(
  onOpen: () -> Unit,
  viewModel: DownloadsViewModel = hiltViewModel(),
) {
  val state by viewModel.queueState.collectAsState()
  val summary = state.summary?.takeIf { state.rows.isNotEmpty() } ?: return

  val text =
    when (val percent = summary.percent) {
      null -> summary.title
      else -> stringResource(R.string.qol_downloads_banner_percent, summary.title, percent)
    }

  Surface(color = colorScheme.surfaceContainer, shadowElevation = 4.dp) {
    Column(
      modifier =
        Modifier
          .fillMaxWidth()
          .clickable(role = Role.Button) {
            DownloadsTab.request(DownloadsTab.QUEUE)
            onOpen()
          }.semantics(mergeDescendants = true) {}
          .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
      Text(text, style = typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
      summary.percent?.let { percent ->
        LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
      }
    }
  }
}
