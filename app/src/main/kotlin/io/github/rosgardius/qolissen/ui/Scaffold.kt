package io.github.rosgardius.qolissen.ui

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.MutableWindowInsets
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.onConsumedWindowInsetsChanged
import androidx.compose.material3.FabPosition
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset

/**
 * Material's Scaffold with the same parameters, its nodes composed and placed in the order they
 * stand on screen: top bar, content, bottom bar, floating button, snackbar. Material places the
 * content first and leaves the reading order to traversal hints: TalkBack follows them, Jieshuo
 * reads the nodes as listed, so it met the content before the top bar. Unlike Material's, the
 * content cannot draw under the bars, so a collapsing top bar would not work with it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Scaffold(
  modifier: Modifier = Modifier,
  topBar: @Composable () -> Unit = {},
  bottomBar: @Composable () -> Unit = {},
  snackbarHost: @Composable () -> Unit = {},
  floatingActionButton: @Composable () -> Unit = {},
  floatingActionButtonPosition: FabPosition = FabPosition.End,
  containerColor: Color = MaterialTheme.colorScheme.background,
  contentColor: Color = contentColorFor(containerColor),
  contentWindowInsets: WindowInsets = ScaffoldDefaults.contentWindowInsets,
  content: @Composable (PaddingValues) -> Unit,
) {
  val safeInsets = remember(contentWindowInsets) { MutableWindowInsets(contentWindowInsets) }
  Surface(
    modifier = modifier.onConsumedWindowInsetsChanged { consumed -> safeInsets.insets = contentWindowInsets.exclude(consumed) },
    color = containerColor,
    contentColor = contentColor,
  ) {
    ScaffoldLayout(
      fabPosition = floatingActionButtonPosition,
      topBar = topBar,
      content = content,
      bottomBar = bottomBar,
      fab = floatingActionButton,
      snackbar = snackbarHost,
      insets = safeInsets,
    )
  }
}

private enum class Slot { TopBar, Content, BottomBar, Fab, Snackbar }

/** The content's padding, known only once the bars are measured: read it in layout, or recompose on change. */
@Stable
private class ContentPadding : PaddingValues {
  var top by mutableStateOf(0.dp)
  var bottom by mutableStateOf(0.dp)
  var start by mutableStateOf(0.dp)
  var end by mutableStateOf(0.dp)

  override fun calculateTopPadding(): Dp = top

  override fun calculateBottomPadding(): Dp = bottom

  override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp = if (layoutDirection == LayoutDirection.Ltr) start else end

  override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp = if (layoutDirection == LayoutDirection.Ltr) end else start
}

private val FabSpacing = 16.dp

@Composable
private fun ScaffoldLayout(
  fabPosition: FabPosition,
  topBar: @Composable () -> Unit,
  content: @Composable (PaddingValues) -> Unit,
  bottomBar: @Composable () -> Unit,
  fab: @Composable () -> Unit,
  snackbar: @Composable () -> Unit,
  insets: WindowInsets,
) {
  val padding = remember { ContentPadding() }

  SubcomposeLayout { constraints ->
    val width = constraints.maxWidth
    val height = constraints.maxHeight
    val loose = constraints.copy(minWidth = 0, minHeight = 0)

    // subcomposed in screen order, which is the order the nodes are read in
    val topBarMeasurables = subcompose(Slot.TopBar, topBar)
    val contentMeasurables = subcompose(Slot.Content) { content(padding) }
    val bottomBarMeasurables = subcompose(Slot.BottomBar, bottomBar)
    val fabMeasurables = subcompose(Slot.Fab, fab)
    val snackbarMeasurables = subcompose(Slot.Snackbar, snackbar)

    val left = insets.getLeft(this, layoutDirection)
    val right = insets.getRight(this, layoutDirection)
    val bottom = insets.getBottom(this)

    val topBars = topBarMeasurables.map { it.measure(loose) }
    val topBarHeight = topBars.maxOfOrNull { it.height } ?: 0

    val snackbars = snackbarMeasurables.map { it.measure(loose.offset(-left - right, -bottom)) }
    val snackbarHeight = snackbars.maxOfOrNull { it.height } ?: 0
    val snackbarWidth = snackbars.maxOfOrNull { it.width } ?: 0

    val fabs =
      fabMeasurables
        .map { it.measure(loose.offset(-left - right, -bottom)) }
        .filter { it.width != 0 && it.height != 0 }
    val fabWidth = fabs.maxOfOrNull { it.width } ?: 0
    val fabHeight = fabs.maxOfOrNull { it.height } ?: 0
    val spacing = FabSpacing.roundToPx()
    val ltr = layoutDirection == LayoutDirection.Ltr
    val fabLeft =
      when (fabPosition) {
        FabPosition.Start -> if (ltr) spacing + left else width - spacing - fabWidth - right
        FabPosition.Center -> (width - fabWidth + left - right) / 2
        else -> if (ltr) width - spacing - fabWidth - right else spacing + left
      }

    val bottomBars = bottomBarMeasurables.map { it.measure(loose) }
    val bottomBarHeight = bottomBars.maxOfOrNull { it.height }?.takeIf { bottomBars.isNotEmpty() }

    val fabOffsetFromBottom =
      if (fabs.isEmpty()) {
        null
      } else if (bottomBarHeight == null || fabPosition == FabPosition.EndOverlay) {
        fabHeight + spacing + bottom
      } else {
        bottomBarHeight + fabHeight + spacing
      }
    val snackbarOffsetFromBottom =
      if (snackbarHeight != 0) snackbarHeight + (fabOffsetFromBottom ?: bottomBarHeight ?: bottom) else 0

    // the content stands between the bars, not under them: accessibility lists the children in
    // placement order and leaves out a node covered by one placed after it, so the content, placed
    // after the top bar, must not cover it; the padding is left for the window insets alone
    val contentTop = if (topBars.isEmpty()) 0 else topBarHeight
    val contentBottom = bottomBarHeight ?: 0
    padding.top = if (topBars.isEmpty()) insets.getTop(this).toDp() else 0.dp
    padding.bottom = if (bottomBarHeight == null) bottom.toDp() else 0.dp
    padding.start = (if (ltr) left else right).toDp()
    padding.end = (if (ltr) right else left).toDp()

    val contentConstraints =
      if (loose.hasBoundedHeight) loose.copy(maxHeight = (height - contentTop - contentBottom).coerceAtLeast(0)) else loose
    val contents = contentMeasurables.map { it.measure(contentConstraints) }

    layout(width, height) {
      topBars.forEach { it.place(0, 0) }
      contents.forEach { it.place(0, contentTop) }
      bottomBars.forEach { it.place(0, height - (bottomBarHeight ?: 0)) }
      fabOffsetFromBottom?.let { offset -> fabs.forEach { it.place(fabLeft, height - offset) } }
      snackbars.forEach { it.place((width - snackbarWidth) / 2 + left, height - snackbarOffsetFromBottom) }
    }
  }
}
