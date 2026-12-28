package org.grakovne.lissen.ui.components.slider

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import org.grakovne.lissen.R
import org.grakovne.lissen.domain.LibraryType
import org.grakovne.lissen.domain.TimerOption
import org.grakovne.lissen.ui.components.timerOptionText

@Composable
fun SleepTimerSlider(
  context: Context,
  libraryType: LibraryType,
  option: TimerOption?,
  maxChapters: Int,
  modifier: Modifier = Modifier,
  onUpdate: (TimerOption?) -> Unit,
) {
  CommonSlider(
    internalValue = SleepTimerSliderMapping.toInternalValue(option, maxChapters),
    range = SleepTimerSliderMapping.range(maxChapters),
    label = stringResource(R.string.timer_title),
    formatHeader = { SleepTimerSliderMapping.toTimerOption(it, maxChapters).timerOptionText(context, libraryType) },
    modifier = modifier.testTag("sleepTimerSlider"),
    readerStep = 5,
    onUpdate = { onUpdate(SleepTimerSliderMapping.toTimerOption(it, maxChapters)) },
  )
}
