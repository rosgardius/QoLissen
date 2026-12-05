package io.github.rosgardius.qolissen.update.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * A screen of a top bar, content and a bottom bar, composed in that order. Material's Scaffold
 * composes its content before the bars and leaves the reading order to traversal hints: TalkBack
 * follows them, Jieshuo reads the nodes as composed, content first and the top bar after it.
 */
@Composable
internal fun ScreenLayout(
  topBar: @Composable () -> Unit,
  bottomBar: @Composable () -> Unit = {},
  content: @Composable ColumnScope.() -> Unit,
) {
  Surface(color = colorScheme.background, modifier = Modifier.fillMaxSize()) {
    Column(
      modifier =
        Modifier
          .systemBarsPadding()
          .fillMaxSize(),
    ) {
      topBar()
      Column(
        modifier =
          Modifier
            .weight(1f)
            .fillMaxWidth(),
        content = content,
      )
      bottomBar()
    }
  }
}
