package io.github.rosgardius.qolissen.stream

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.MaterialTheme.typography
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.grakovne.lissen.R
import org.grakovne.lissen.common.withHaptic
import org.grakovne.lissen.ui.components.LissenModalBottomSheet
import kotlin.math.roundToInt

/** The setting in the download settings: the value in a row, changed in a sheet. */
@Composable
fun StreamReserveSettingsItem() {
  val context = LocalContext.current
  val minutes by StreamReserveSetting.minutes(context).collectAsState()
  var expanded by remember { mutableStateOf(false) }

  Row(
    modifier =
      Modifier
        .fillMaxWidth()
        .clickable { expanded = true }
        .padding(horizontal = 24.dp, vertical = 12.dp),
  ) {
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = stringResource(R.string.qol_stream_reserve_title),
        style = typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
        modifier = Modifier.padding(bottom = 4.dp),
      )
      Text(
        text = pluralStringResource(R.plurals.qol_stream_reserve_minutes, minutes, minutes),
        style = typography.bodyMedium,
        color = colorScheme.onSurfaceVariant,
      )
    }
  }

  if (expanded) {
    StreamReserveSheet(
      minutes = minutes,
      onChange = { StreamReserveSetting.set(context, it) },
      onDismissRequest = { expanded = false },
    )
  }
}

@Composable
private fun StreamReserveSheet(
  minutes: Int,
  onChange: (Int) -> Unit,
  onDismissRequest: () -> Unit,
) {
  val view = LocalView.current
  val title = stringResource(R.string.qol_stream_reserve_title)
  val sliderLabel = stringResource(R.string.qol_stream_reserve_slider)
  val valueText = pluralStringResource(R.plurals.qol_stream_reserve_minutes, minutes, minutes)

  LissenModalBottomSheet(onDismissRequest = onDismissRequest) {
    Column(
      modifier =
        Modifier
          .fillMaxWidth()
          .padding(bottom = 16.dp)
          .padding(horizontal = 16.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Text(
        text = title,
        style = typography.bodyLarge,
      )

      Row(
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        FilledTonalIconButton(
          onClick = { withHaptic(view) { onChange(minutes - 1) } },
          enabled = minutes > StreamReserveSetting.MIN,
        ) {
          Icon(Icons.Outlined.Remove, contentDescription = stringResource(R.string.qol_stream_reserve_less))
        }

        Text(
          text = valueText,
          style = typography.headlineSmall,
          textAlign = TextAlign.Center,
          modifier = Modifier.weight(1f),
        )

        FilledTonalIconButton(
          onClick = { withHaptic(view) { onChange(minutes + 1) } },
          enabled = minutes < StreamReserveSetting.MAX,
        ) {
          Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.qol_stream_reserve_more))
        }
      }

      // Every minute by dragging; a screen reader steps by five (1, 5, 10, …): the range info of 0–60 in 12 steps makes
      // its increment 5, and the direction of the request picks the next multiple of five.
      Slider(
        value = minutes.toFloat(),
        onValueChange = { onChange(it.roundToInt()) },
        valueRange = StreamReserveSetting.MIN.toFloat()..StreamReserveSetting.MAX.toFloat(),
        steps = StreamReserveSetting.MAX - StreamReserveSetting.MIN - 1,
        modifier =
          Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .clearAndSetSemantics {
              contentDescription = sliderLabel
              stateDescription = valueText
              progressBarRangeInfo = ProgressBarRangeInfo(minutes.toFloat(), 0f..StreamReserveSetting.MAX.toFloat(), READER_STEPS)
              setProgress { target ->
                onChange(StreamReserveSetting.readerStep(minutes, up = target > minutes))
                true
              }
            },
      )

      Text(
        text = stringResource(R.string.qol_stream_reserve_description),
        style = typography.bodyMedium,
        color = colorScheme.onSurfaceVariant,
      )
    }
  }
}

private const val READER_STEPS = StreamReserveSetting.MAX / 5 - 1
