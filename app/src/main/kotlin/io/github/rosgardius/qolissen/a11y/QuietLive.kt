package io.github.rosgardius.qolissen.a11y

import android.content.res.Resources
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.core.os.bundleOf
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.RangeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeProviderCompat
import org.grakovne.lissen.R
import org.grakovne.lissen.ui.extensions.spokenDurationParts
import timber.log.Timber

/** What a screen reader gets for a quiet live node when it reads it; null keeps what Compose made. */
class QuietLiveValue(
  val text: String? = null,
  val stateDescription: String? = null,
  val range: ClosedFloatingPointRange<Float>? = null,
  val current: Float = 0f,
)

/**
 * For a node whose value changes on its own while it is shown: playback position, a countdown. Every change
 * of semantics goes out as an accessibility event, and Jieshuo with tracking of dynamic changes reads each
 * one, wherever the focus is. So the caller keeps the node's semantics frozen, and this gives a screen
 * reader [live] values whenever it reads the node: on focus, on a repeat. A change the user makes (moving
 * the slider) still goes through the frozen semantics and is announced. Compose counts a reader's step from
 * the frozen position, so for a node with a [QuietLiveValue.range] the step is taken here, from the live one.
 *
 * Works by wrapping the accessibility node provider of the Compose view; the node is found by its test tag,
 * exposed as its resource id.
 */
@Composable
fun Modifier.quietLive(
  key: String,
  live: () -> QuietLiveValue,
): Modifier {
  val view = LocalView.current
  val current by rememberUpdatedState(live)

  DisposableEffect(view, key) {
    val delegate = QuietLiveDelegate.install(view)
    delegate?.values?.put(key) { current() }
    onDispose { delegate?.values?.remove(key) }
  }

  return semantics {
    testTag = TAG_PREFIX + key
    testTagsAsResourceId = true
  }
}

private const val TAG_PREFIX = "qol_live_"

/** The step Compose makes in a range without steps of its own. */
private const val STEPS_IN_RANGE = 20

/** Forwards everything to the Compose delegate; only the node provider is wrapped. */
private class QuietLiveDelegate(
  private val inner: AccessibilityDelegateCompat,
) : AccessibilityDelegateCompat() {
  val values = mutableMapOf<String, () -> QuietLiveValue>()

  private var wrapped: Pair<AccessibilityNodeProviderCompat, AccessibilityNodeProviderCompat>? = null

  override fun getAccessibilityNodeProvider(host: View): AccessibilityNodeProviderCompat? {
    val provider = inner.getAccessibilityNodeProvider(host) ?: return null
    wrapped?.let { (original, wrapper) -> if (original === provider) return wrapper }
    return QuietLiveProvider(provider, ::apply, ::liveValue).also { wrapped = provider to it }
  }

  private fun liveValue(info: AccessibilityNodeInfoCompat): QuietLiveValue? {
    val key = info.viewIdResourceName?.takeIf { it.startsWith(TAG_PREFIX) }?.removePrefix(TAG_PREFIX) ?: return null
    return values[key]?.invoke()
  }

  private fun apply(info: AccessibilityNodeInfoCompat) {
    val value = liveValue(info) ?: return

    value.text?.let { info.text = it }
    value.stateDescription?.let { info.stateDescription = it }
    value.range?.let {
      info.rangeInfo = RangeInfoCompat.obtain(RangeInfoCompat.RANGE_TYPE_FLOAT, it.start, it.endInclusive, value.current)
      info.offer(AccessibilityActionCompat.ACTION_SCROLL_FORWARD, value.current < it.endInclusive)
      info.offer(AccessibilityActionCompat.ACTION_SCROLL_BACKWARD, value.current > it.start)
    }
  }

  private fun AccessibilityNodeInfoCompat.offer(
    action: AccessibilityActionCompat,
    offered: Boolean,
  ) {
    removeAction(action)
    if (offered) addAction(action)
  }

  override fun sendAccessibilityEvent(
    host: View,
    eventType: Int,
  ) = inner.sendAccessibilityEvent(host, eventType)

  override fun sendAccessibilityEventUnchecked(
    host: View,
    event: AccessibilityEvent,
  ) = inner.sendAccessibilityEventUnchecked(host, event)

  override fun dispatchPopulateAccessibilityEvent(
    host: View,
    event: AccessibilityEvent,
  ): Boolean = inner.dispatchPopulateAccessibilityEvent(host, event)

  override fun onPopulateAccessibilityEvent(
    host: View,
    event: AccessibilityEvent,
  ) = inner.onPopulateAccessibilityEvent(host, event)

  override fun onInitializeAccessibilityEvent(
    host: View,
    event: AccessibilityEvent,
  ) = inner.onInitializeAccessibilityEvent(host, event)

  override fun onInitializeAccessibilityNodeInfo(
    host: View,
    info: AccessibilityNodeInfoCompat,
  ) = inner.onInitializeAccessibilityNodeInfo(host, info)

  override fun onRequestSendAccessibilityEvent(
    host: ViewGroup,
    child: View,
    event: AccessibilityEvent,
  ): Boolean = inner.onRequestSendAccessibilityEvent(host, child, event)

  override fun performAccessibilityAction(
    host: View,
    action: Int,
    args: Bundle?,
  ): Boolean = inner.performAccessibilityAction(host, action, args)

  companion object {
    /** The delegate of [view], wrapped once; null when the view has no delegate to wrap. */
    fun install(view: View): QuietLiveDelegate? {
      val current = ViewCompat.getAccessibilityDelegate(view)
      if (current is QuietLiveDelegate) return current
      if (current == null) {
        Timber.w("No accessibility delegate to wrap on ${view.javaClass.name}")
        return null
      }
      return QuietLiveDelegate(current).also { ViewCompat.setAccessibilityDelegate(view, it) }
    }
  }
}

private class QuietLiveProvider(
  private val inner: AccessibilityNodeProviderCompat,
  private val apply: (AccessibilityNodeInfoCompat) -> Unit,
  private val liveValue: (AccessibilityNodeInfoCompat) -> QuietLiveValue?,
) : AccessibilityNodeProviderCompat() {
  override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfoCompat? =
    inner.createAccessibilityNodeInfo(virtualViewId)?.also(apply)

  override fun findAccessibilityNodeInfosByText(
    text: String,
    virtualViewId: Int,
  ): MutableList<AccessibilityNodeInfoCompat>? = inner.findAccessibilityNodeInfosByText(text, virtualViewId)?.onEach(apply)

  override fun findFocus(focus: Int): AccessibilityNodeInfoCompat? = inner.findFocus(focus)?.also(apply)

  override fun performAction(
    virtualViewId: Int,
    action: Int,
    arguments: Bundle?,
  ): Boolean {
    val steps =
      when (action) {
        AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD -> 1
        AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD -> -1
        else -> return inner.performAction(virtualViewId, action, arguments)
      }
    val value = inner.createAccessibilityNodeInfo(virtualViewId)?.let(liveValue)
    val range = value?.range ?: return inner.performAction(virtualViewId, action, arguments)

    val target = (value.current + steps * (range.endInclusive - range.start) / STEPS_IN_RANGE).coerceIn(range)
    if (target == value.current) return false
    return inner.performAction(
      virtualViewId,
      AccessibilityActionCompat.ACTION_SET_PROGRESS.id,
      bundleOf(AccessibilityNodeInfoCompat.ACTION_ARGUMENT_PROGRESS_VALUE to target),
    )
  }

  override fun addExtraDataToAccessibilityNodeInfo(
    virtualViewId: Int,
    info: AccessibilityNodeInfoCompat,
    extraDataKey: String,
    arguments: Bundle?,
  ) = inner.addExtraDataToAccessibilityNodeInfo(virtualViewId, info, extraDataKey, arguments)
}

/** [org.grakovne.lissen.ui.extensions.spokenDuration] outside composition, for [QuietLiveValue]s. */
fun spokenDuration(
  resources: Resources,
  seconds: Int,
): String {
  val parts = spokenDurationParts(seconds)
  return buildList {
    if (parts.hours > 0) add(resources.getQuantityString(R.plurals.a11y_hours, parts.hours, parts.hours))
    if (parts.minutes > 0) add(resources.getQuantityString(R.plurals.timer_option_after_time, parts.minutes, parts.minutes))
    if (parts.includeSeconds) add(resources.getQuantityString(R.plurals.seek_interval_seconds, parts.seconds, parts.seconds))
  }.joinToString(" ")
}
