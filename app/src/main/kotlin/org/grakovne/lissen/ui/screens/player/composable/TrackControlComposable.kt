package org.grakovne.lissen.ui.screens.player.composable

import android.view.View
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.Slider
import androidx.compose.material.SliderDefaults
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PauseCircleFilled
import androidx.compose.material.icons.rounded.PlayCircleFilled
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.MaterialTheme.typography
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.rosgardius.qolissen.a11y.QuietLiveValue
import io.github.rosgardius.qolissen.a11y.quietLive
import io.github.rosgardius.qolissen.a11y.spokenDuration
import org.grakovne.lissen.R
import org.grakovne.lissen.common.withHaptic
import org.grakovne.lissen.domain.SeekTime
import org.grakovne.lissen.ui.extensions.formatTime
import org.grakovne.lissen.ui.extensions.spokenDuration
import org.grakovne.lissen.ui.screens.player.composable.common.provideForwardIcon
import org.grakovne.lissen.ui.screens.player.composable.common.provideReplayIcon
import org.grakovne.lissen.viewmodel.PlayerViewModel

@Composable
fun TrackControlComposable(
  viewModel: PlayerViewModel,
  seekTime: SeekTime,
  modifier: Modifier = Modifier,
) {
  val isPlaying by viewModel.isPlaying.collectAsState()
  val currentTrackIndex by viewModel.currentChapterIndex.collectAsState()
  val currentTrackPosition by viewModel.currentChapterPosition.collectAsState()
  val currentTrackDuration by viewModel.currentChapterDuration.collectAsState()

  val book by viewModel.book.collectAsState()
  val chapters = book?.chapters ?: emptyList()

  val view: View = LocalView.current

  var sliderPosition by remember { mutableDoubleStateOf(0.0) }
  var isDragging by remember { mutableStateOf(false) }

  LaunchedEffect(currentTrackPosition, currentTrackIndex, currentTrackDuration) {
    if (!isDragging) {
      sliderPosition = safeSliderPosition(currentTrackPosition, currentTrackDuration)
    }
  }

  Column(
    modifier =
      modifier
        .testTag("trackControls")
        .fillMaxWidth()
        .padding(horizontal = 12.dp),
  ) {
    val positionLabel = stringResource(R.string.a11y_playback_position)

    // QoLissen: the screen reader gets the position as of the last move of the slider, so playback sends no
    // change on every tick; quietLive gives it the current position whenever it reads the slider
    var announcedPosition by remember { mutableDoubleStateOf(0.0) }
    var announcedDuration by remember { mutableDoubleStateOf(0.0) }
    val spokenPosition =
      stringResource(
        R.string.a11y_position_of,
        spokenDuration(announcedPosition.toInt()),
        spokenDuration(announcedDuration.toInt()),
      )
    val resources = LocalResources.current

    Column(
      modifier =
        Modifier
          .fillMaxWidth()
          .quietLive("position") {
            val duration = viewModel.currentChapterDuration.value
            val position = if (isDragging) sliderPosition else safeSliderPosition(viewModel.currentChapterPosition.value, duration)
            QuietLiveValue(
              stateDescription =
                resources.getString(
                  R.string.a11y_position_of,
                  spokenDuration(resources, position.toInt()),
                  spokenDuration(resources, duration.toInt()),
                ),
              range = 0f..safeSliderDuration(duration),
              current = position.toFloat(),
            )
          }.clearAndSetSemantics {
            contentDescription = positionLabel
            stateDescription = spokenPosition
            progressBarRangeInfo =
              ProgressBarRangeInfo(
                current = announcedPosition.toFloat(),
                range = 0f..safeSliderDuration(announcedDuration),
              )
            setProgress { target ->
              val position = target.coerceIn(0f, safeSliderDuration(currentTrackDuration)).toDouble()
              sliderPosition = position
              announcedPosition = position
              announcedDuration = currentTrackDuration
              viewModel.seekTo(position)
              true
            }
          },
    ) {
      Slider(
        value = sliderPosition.toFloat(),
        onValueChange = { newPosition ->
          isDragging = true
          sliderPosition = newPosition.toDouble()
        },
        onValueChangeFinished = {
          isDragging = false
          viewModel.seekTo(sliderPosition)
        },
        valueRange = 0f..safeSliderDuration(currentTrackDuration),
        colors =
          SliderDefaults.colors(
            thumbColor = colorScheme.primary,
            activeTrackColor = colorScheme.primary,
          ),
        modifier = Modifier.fillMaxWidth(),
      )
    }

    Box(
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column {
        Row(
          modifier =
            Modifier
              .fillMaxWidth()
              .offset(y = (-4).dp)
              .padding(horizontal = 8.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = sliderPosition.toInt().formatTime(true),
            style = typography.bodySmall,
            color = colorScheme.onBackground.copy(alpha = 0.6f),
            modifier = Modifier.clearAndSetSemantics {},
          )
          Text(
            text =
              maxOf(0.0, currentTrackDuration - sliderPosition)
                .toInt()
                .formatTime(true),
            style = typography.bodySmall,
            color = colorScheme.onBackground.copy(alpha = 0.6f),
            modifier = Modifier.clearAndSetSemantics {},
          )
        }
      }

      Row(
        modifier =
          Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .align(Alignment.BottomCenter),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = {
            withHaptic(view) { viewModel.previousTrack() }
          },
          enabled = true,
        ) {
          Icon(
            imageVector = Icons.Rounded.SkipPrevious,
            contentDescription = stringResource(R.string.a11y_previous_track),
            tint = colorScheme.onBackground,
            modifier = Modifier.size(36.dp),
          )
        }

        IconButton(
          onClick = { withHaptic(view) { viewModel.rewind() } },
        ) {
          Icon(
            imageVector = provideReplayIcon(seekTime),
            contentDescription = stringResource(R.string.a11y_rewind_seconds, seekTime.rewind),
            tint = colorScheme.onBackground,
            modifier = Modifier.size(48.dp),
          )
        }

        IconButton(
          onClick = { withHaptic(view) { viewModel.togglePlayPause() } },
          modifier = Modifier.size(72.dp),
        ) {
          Icon(
            imageVector = if (isPlaying) Icons.Rounded.PauseCircleFilled else Icons.Rounded.PlayCircleFilled,
            contentDescription = if (isPlaying) stringResource(R.string.a11y_pause) else stringResource(R.string.a11y_play),
            tint = colorScheme.primary,
            modifier = Modifier.fillMaxSize(),
          )
        }

        IconButton(
          onClick = { withHaptic(view) { viewModel.forward() } },
        ) {
          Icon(
            imageVector = provideForwardIcon(seekTime),
            contentDescription = stringResource(R.string.a11y_fast_forward_seconds, seekTime.forward),
            tint = colorScheme.onBackground,
            modifier = Modifier.size(48.dp),
          )
        }

        IconButton(
          onClick = {
            if (currentTrackIndex < chapters.size - 1) {
              withHaptic(view) { viewModel.nextTrack() }
            }
          },
          enabled = currentTrackIndex < chapters.size - 1,
        ) {
          Icon(
            imageVector = Icons.Rounded.SkipNext,
            contentDescription = stringResource(R.string.a11y_next_track),
            tint =
              if (currentTrackIndex < chapters.size - 1) {
                colorScheme.onBackground
              } else {
                colorScheme.onBackground.copy(
                  alpha = 0.3f,
                )
              },
            modifier = Modifier.size(36.dp),
          )
        }
      }
    }
  }
}

/** Corrupted metadata can report a negative or non-finite duration. An empty slider range crashes when coerced. */
internal fun safeSliderDuration(duration: Double): Float = if (duration.isFinite() && duration > 0) duration.toFloat() else 0f

internal fun safeSliderPosition(
  position: Double,
  duration: Double,
): Double {
  if (!position.isFinite()) return 0.0

  return position.coerceIn(0.0, safeSliderDuration(duration).toDouble())
}
