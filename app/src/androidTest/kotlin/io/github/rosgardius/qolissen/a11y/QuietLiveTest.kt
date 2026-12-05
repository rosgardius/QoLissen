package io.github.rosgardius.qolissen.a11y

import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.AnnotatedString
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QuietLiveTest {
  @get:Rule
  val rule = createAndroidComposeRule<ComponentActivity>()

  private var tick by mutableIntStateOf(0)
  private lateinit var composeView: View
  private val contentChanges = mutableListOf<AccessibilityEvent>()

  @Test
  fun aChangingTextSendsChangeEvents() {
    show { Text("%03d".format(tick)) }

    tickAFewTimes()

    assertTrue("the probe should see the plain text change", contentChanges.isNotEmpty())
  }

  @Test
  fun aQuietLiveTextSendsNoChangeEventsAndIsReadAsItIsNow() {
    show {
      Text(
        "%03d".format(tick),
        Modifier
          .quietLive("probe") { QuietLiveValue(text = "live $tick") }
          .clearAndSetSemantics { text = AnnotatedString("frozen") },
      )
    }

    tickAFewTimes()

    assertEquals(emptyList<AccessibilityEvent>(), contentChanges)

    val id = rule.onNodeWithTag("qol_live_probe").fetchSemanticsNode().id
    val info = rule.runOnIdle { composeView.accessibilityNodeProvider.createAccessibilityNodeInfo(id) }
    assertEquals("live 3", info?.text?.toString())
  }

  private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
    rule.setContent {
      composeView = LocalView.current
      content()
    }
    rule.runOnIdle {
      (composeView as RootForTest).apply {
        forceAccessibilityForTesting(true)
        setAccessibilityEventBatchIntervalMillis(0)
      }
      // events from the Compose view pass its parent on their way up
      ViewCompat.setAccessibilityDelegate(
        composeView.parent as View,
        object : AccessibilityDelegateCompat() {
          override fun onRequestSendAccessibilityEvent(
            host: ViewGroup,
            child: View,
            event: AccessibilityEvent,
          ): Boolean {
            // Compose reports a changed text as a content change of an undefined kind; subtree changes come
            // from the structure of the screen, also without any change of a value
            val valueChange =
              event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
                event.contentChangeTypes != AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE
            if (valueChange) contentChanges += AccessibilityEvent(event)
            return false
          }
        },
      )
    }
    settle()
    rule.runOnIdle { contentChanges.clear() }
  }

  private fun tickAFewTimes() {
    repeat(3) {
      rule.runOnIdle { tick++ }
      settle()
    }
  }

  private fun settle() {
    rule.waitForIdle()
    Thread.sleep(300)
    rule.waitForIdle()
  }
}
