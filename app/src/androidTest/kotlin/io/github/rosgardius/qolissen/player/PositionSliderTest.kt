package io.github.rosgardius.qolissen.player

import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.grakovne.lissen.domain.DetailedItem
import org.grakovne.lissen.domain.PlayingChapter
import org.grakovne.lissen.domain.SeekTime
import org.grakovne.lissen.playback.PlaybackGeometry
import org.grakovne.lissen.ui.screens.player.composable.TrackControlComposable
import org.grakovne.lissen.viewmodel.PlayerViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The position slider over three chapters of 1000, 200 and 2000 seconds. */
class PositionSliderTest {
  @get:Rule
  val composeRule = createComposeRule()

  private val chapters = listOf(chapter(0, 0.0, 1000.0), chapter(1, 1000.0, 1200.0), chapter(2, 1200.0, 3200.0))
  private val book =
    mockk<DetailedItem> {
      every { id } returns "book"
      every { chapters } returns this@PositionSliderTest.chapters
    }
  private val index = MutableStateFlow(0)
  private val position = MutableStateFlow(0.0)
  private val duration = MutableStateFlow(0.0)

  @Test
  fun aReaderGoesOnInTheNextChapterAfterCrossingItsStart() {
    show(at = 960.0)

    move(forward = true)
    assertPlace(chapter = 1, position = 0.0)

    move(forward = true)
    assertPlace(chapter = 1, position = 10.0)
    move(forward = true)
    assertPlace(chapter = 1, position = 20.0)
    move(forward = false)
    assertPlace(chapter = 1, position = 10.0)
  }

  @Test
  fun aReaderMovesFromWherePlaybackIsNow() {
    show(at = 100.0)
    move(forward = true)
    assertPlace(chapter = 0, position = 150.0)

    playTo(600.0)
    move(forward = true)
    assertPlace(chapter = 0, position = 650.0)

    playTo(1300.0)
    move(forward = false)
    assertPlace(chapter = 2, position = 0.0)
  }

  @Test
  fun theNodeOffersTheMovesPossibleNow() {
    show(at = 0.0)
    assertTrue(offers(AccessibilityAction.ACTION_SCROLL_FORWARD))
    assertFalse(offers(AccessibilityAction.ACTION_SCROLL_BACKWARD))

    playTo(500.0)
    move(forward = true)
    assertTrue(offers(AccessibilityAction.ACTION_SCROLL_FORWARD))
    assertTrue(offers(AccessibilityAction.ACTION_SCROLL_BACKWARD))
  }

  @Test
  fun aDragEndsInTheChapterItBeganIn() {
    show(at = 900.0)
    val slider = composeRule.onNodeWithTag(TAG)

    slider.performTouchInput {
      down(center)
      moveBy(center.copy(x = width * 0.1f, y = 0f))
    }
    composeRule.waitForIdle()
    playTo(1010.0)
    slider.performTouchInput {
      moveBy(center.copy(x = width * 0.1f, y = 0f))
      up()
    }
    composeRule.waitForIdle()

    assertEquals(0, index.value)
    assertEquals(700.0, position.value, 60.0)

    // the slider follows playback again
    playTo(1100.0)
    assertEquals(100f, node().rangeInfo.current, 1f)
    assertEquals(200f, node().rangeInfo.max, 1f)
  }

  private fun show(at: Double) {
    goTo(at)
    val viewModel = mockk<PlayerViewModel>(relaxed = true)
    every { viewModel.isPlaying } returns MutableStateFlow(true)
    every { viewModel.book } returns MutableStateFlow(book)
    every { viewModel.currentChapterIndex } returns index
    every { viewModel.currentChapterPosition } returns position
    every { viewModel.currentChapterDuration } returns duration
    every { viewModel.seekTo(any()) } answers { goTo(chapters[index.value].start + firstArg<Double>()) }
    every { viewModel.setTotalPosition(any()) } answers { goTo(firstArg()) }
    composeRule.setContent { TrackControlComposable(viewModel = viewModel, seekTime = SeekTime.Default) }
  }

  private fun goTo(total: Double) {
    val progress = PlaybackGeometry.chapterProgress(book, total)
    index.value = progress.index
    position.value = progress.position
    duration.value = progress.duration
  }

  private fun playTo(total: Double) {
    composeRule.runOnIdle { goTo(total) }
    composeRule.waitForIdle()
  }

  private fun move(forward: Boolean) {
    val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
    assertTrue(node().performAction(action))
    composeRule.waitForIdle()
  }

  private fun offers(action: AccessibilityAction) = action in node().actionList

  private fun assertPlace(
    chapter: Int,
    position: Double,
  ) {
    assertEquals("chapter", chapter, index.value)
    assertEquals("position", position, this.position.value, 0.5)
    assertEquals("slider", position.toFloat(), node().rangeInfo.current, 0.5f)
  }

  private fun node(): AccessibilityNodeInfo {
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    composeRule.waitForIdle()
    composeRule.waitUntil(5_000) { automation.rootInActiveWindow?.let(::find) != null }
    return requireNotNull(automation.rootInActiveWindow?.let(::find)).also { it.refresh() }
  }

  private fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? =
    if (node.viewIdResourceName == TAG) {
      node
    } else {
      (0 until node.childCount).firstNotNullOfOrNull { index -> node.getChild(index)?.let(::find) }
    }

  private fun chapter(
    number: Int,
    start: Double,
    end: Double,
  ) = PlayingChapter(
    id = "$number",
    title = "Chapter $number",
    start = start,
    end = end,
    duration = end - start,
    available = true,
    podcastEpisodeState = null,
  )

  private companion object {
    const val TAG = "qol_live_position"
  }
}
