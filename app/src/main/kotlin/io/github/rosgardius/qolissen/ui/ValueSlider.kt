package io.github.rosgardius.qolissen.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme.typography
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.grakovne.lissen.R
import org.grakovne.lissen.common.withHaptic
import kotlin.math.roundToInt

/**
 * Picks a whole number: −, the value and + above a standard slider. The buttons and dragging go by one, a screen
 * reader moves the slider between the multiples of [readerStep]. [sliderState] is what it says after [label], for a
 * value text that repeats the label.
 */
@Composable
fun ValueSlider(
  value: Int,
  range: IntRange,
  label: String,
  valueText: String,
  onChange: (Int) -> Unit,
  modifier: Modifier = Modifier,
  readerStep: Int = 1,
  spokenValue: String = valueText,
  sliderState: String = spokenValue,
  lessLabel: String = stringResource(R.string.qol_slider_less),
  moreLabel: String = stringResource(R.string.qol_slider_more),
  onChangeFinished: () -> Unit = {},
) {
  val view = LocalView.current

  fun change(next: Int) {
    if (next != value) onChange(next)
  }

  fun changeAtOnce(next: Int) {
    change(next)
    onChangeFinished()
  }

  Column(modifier = modifier) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      FilledTonalIconButton(
        onClick = { withHaptic(view) { changeAtOnce(value - 1) } },
        enabled = value > range.first,
      ) {
        Icon(Icons.Outlined.Remove, contentDescription = lessLabel)
      }

      Text(
        text = valueText,
        style = typography.headlineSmall,
        textAlign = TextAlign.Center,
        modifier =
          Modifier
            .weight(1f)
            .semantics { if (spokenValue != valueText) contentDescription = spokenValue },
      )

      FilledTonalIconButton(
        onClick = { withHaptic(view) { changeAtOnce(value + 1) } },
        enabled = value < range.last,
      ) {
        Icon(Icons.Outlined.Add, contentDescription = moreLabel)
      }
    }

    Slider(
      value = value.toFloat(),
      onValueChange = { change(it.roundToInt()) },
      onValueChangeFinished = onChangeFinished,
      valueRange = range.first.toFloat()..range.last.toFloat(),
      steps = range.last - range.first - 1,
      // a tick for every value would fill the track
      colors =
        SliderDefaults.colors(
          activeTickColor = Color.Transparent,
          inactiveTickColor = Color.Transparent,
        ),
      modifier =
        Modifier
          .fillMaxWidth()
          .padding(top = 8.dp)
          .clearAndSetSemantics {
            contentDescription = label
            stateDescription = sliderState
            progressBarRangeInfo = readerRange(value, range, readerStep)
            setProgress { target ->
              val next = readerTarget(value, target, range, readerStep)
              if (next != value) changeAtOnce(next)
              next != value
            }
          },
    )
  }
}

/** The range widened to multiples of [step]: Compose divides it by the steps to get what one move of a reader adds. */
internal fun readerRange(
  value: Int,
  range: IntRange,
  step: Int,
): ProgressBarRangeInfo {
  val move = stepAt(value, step)
  val first = Math.floorDiv(range.first, move)
  val last = -Math.floorDiv(-range.last, move)
  return ProgressBarRangeInfo(
    current = value.toFloat(),
    range = (first * move).toFloat()..(last * move).toFloat(),
    steps = last - first - 1,
  )
}

/**
 * One move of a reader goes to the next multiple of [step], any other [target] is a value set directly. The values below
 * zero, the chapters of the sleep timer, go one by one.
 */
internal fun readerTarget(
  value: Int,
  target: Float,
  range: IntRange,
  step: Int,
): Int {
  val move = stepAt(value, step)
  val next =
    when (target) {
      (value + move).toFloat() -> (Math.floorDiv(value, move) + 1) * move
      (value - move).toFloat() -> if (value == 0) -1 else Math.floorDiv(value - 1, move) * move
      else -> target.roundToInt()
    }
  return next.coerceIn(range)
}

private fun stepAt(
  value: Int,
  step: Int,
): Int = if (value < 0) 1 else step
