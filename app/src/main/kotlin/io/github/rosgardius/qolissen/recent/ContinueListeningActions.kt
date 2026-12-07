package io.github.rosgardius.qolissen.recent

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import io.github.rosgardius.qolissen.a11y.rememberFocusAfterRemoval
import io.github.rosgardius.qolissen.downloads.ui.ActionSubject
import io.github.rosgardius.qolissen.downloads.ui.BookActions
import io.github.rosgardius.qolissen.downloads.ui.RowActions
import io.github.rosgardius.qolissen.downloads.ui.continueListeningTag
import io.github.rosgardius.qolissen.downloads.ui.rememberBookActions

/**
 * The actions of the cards of "Continue listening", [bookIds] in their order. A book whose progress was reset goes to
 * [onRemoved], as its card leaves the list, and the screen reader's focus goes to the card that takes its place.
 */
@Composable
fun rememberContinueListeningActions(
  bookIds: List<String>,
  onRemoved: (String) -> Unit,
): BookActions? {
  val focusAfter = rememberFocusAfterRemoval(bookIds.toSet())
  val shown by rememberUpdatedState(bookIds)

  return rememberBookActions { removed ->
    neighbour(shown, removed)?.let { focusAfter(removed, continueListeningTag(it)) }
    onRemoved(removed)
  }
}

fun BookActions.continueListening(
  itemId: String,
  title: String,
): RowActions? = row(ActionSubject.Book(itemId, title, inSeries = null, continueListening = true))

/** The card after [removed], or before it when it is the last. */
internal fun neighbour(
  ids: List<String>,
  removed: String,
): String? {
  val index = ids.indexOf(removed)
  if (index < 0) return null

  return ids.getOrNull(index + 1) ?: ids.getOrNull(index - 1)
}
