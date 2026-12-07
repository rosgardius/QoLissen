package io.github.rosgardius.qolissen.a11y

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import kotlinx.coroutines.delay

/**
 * The screen reader's focus would fall to the top of the screen when the focused item goes away; instead it goes to
 * a node next to it. [keys] are the items shown now. Returns what to call on the removal: the key of the item and the
 * test tag of that node; the focus moves once [keys] no longer have the item.
 */
@Composable
fun rememberFocusAfterRemoval(keys: Set<String>): (removed: String, target: String) -> Unit {
  val view = LocalView.current
  var pending by remember { mutableStateOf<Pair<String, String>?>(null) }

  LaunchedEffect(keys, pending) {
    val (removed, target) = pending ?: return@LaunchedEffect
    if (removed in keys) return@LaunchedEffect

    // the list and an empty page settle a little after the item goes; clearing [pending] restarts this effect, so last
    var attempt = 0
    while (attempt++ < FOCUS_ATTEMPTS) {
      delay(FOCUS_STEP_MS)
      if (view.moveAccessibilityFocus(target)) break
    }
    pending = null
  }

  return { removed, target -> pending = removed to target }
}

private const val FOCUS_ATTEMPTS = 20
private const val FOCUS_STEP_MS = 100L
