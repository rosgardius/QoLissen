package io.github.rosgardius.qolissen.a11y

import android.view.View
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat

/**
 * Moves the screen reader's focus to the node with [testTag] in this Compose view, as the reader itself would: the
 * node gets the action, and the event that follows tells the reader where its focus is now. False when there is no
 * such node or no screen reader runs.
 *
 * The provider is the delegate's own: `ViewCompat.getAccessibilityNodeProvider` wraps the platform one in a compat
 * object that forwards nothing.
 */
fun View.moveAccessibilityFocus(testTag: String): Boolean {
  val owner = (this as? RootForTest)?.semanticsOwner ?: return false
  val node =
    owner
      .getAllSemanticsNodes(mergingEnabled = false)
      .find { it.config.getOrNull(SemanticsProperties.TestTag) == testTag }
      ?: return false
  val provider = ViewCompat.getAccessibilityDelegate(this)?.getAccessibilityNodeProvider(this) ?: return false

  return provider.performAction(node.id, AccessibilityNodeInfoCompat.ACTION_ACCESSIBILITY_FOCUS, null)
}
