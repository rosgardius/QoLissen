package org.grakovne.lissen.ui.components.slider

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import org.grakovne.lissen.domain.ChaptersTimerOption
import org.grakovne.lissen.domain.DurationTimerOption
import org.grakovne.lissen.domain.LibraryType
import org.grakovne.lissen.domain.TimerOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SleepTimerSliderTest {
  @get:Rule
  val composeRule = createComposeRule()

  @Test
  fun openingTheSliderEmitsNothing() {
    val selected = mutableListOf<TimerOption?>()
    composeRule.setContent {
      SleepTimerSlider(
        context = LocalContext.current,
        libraryType = LibraryType.LIBRARY,
        option = null,
        maxChapters = 18,
        onUpdate = { selected += it },
      )
    }
    composeRule.waitForIdle()

    assertTrue("opening the slider must not re-emit its current value", selected.isEmpty())
  }

  // QoLissen: upstream drags its drum here, the fork has a standard slider with buttons
  @Test
  fun goingOutAndBackToZeroEmitsTheDisabledOptionAgain() {
    var option by mutableStateOf<TimerOption?>(null)
    val selected = mutableListOf<TimerOption?>()
    composeRule.setContent {
      SleepTimerSlider(
        context = LocalContext.current,
        libraryType = LibraryType.LIBRARY,
        option = option,
        maxChapters = 18,
        onUpdate = {
          selected += it
          option = it
        },
      )
    }
    composeRule.onNodeWithTag("sleepTimerSlider").assertIsDisplayed()

    listOf("Less", "Less", "More", "More", "More").forEach { composeRule.onNodeWithContentDescription(it).performClick() }
    composeRule.waitForIdle()

    assertEquals(listOf(ChaptersTimerOption(1), ChaptersTimerOption(2), ChaptersTimerOption(1), null), selected.dropLast(1))
    assertEquals(1, (selected.last() as DurationTimerOption).duration)
  }
}
