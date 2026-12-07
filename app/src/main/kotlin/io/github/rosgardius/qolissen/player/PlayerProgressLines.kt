package io.github.rosgardius.qolissen.player

import android.content.res.Resources
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.MaterialTheme.typography
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import io.github.rosgardius.qolissen.groups.groupRoute
import org.grakovne.lissen.R
import org.grakovne.lissen.domain.DetailedItem
import org.grakovne.lissen.domain.LibraryType
import org.grakovne.lissen.ui.navigation.AppNavigationService
import org.grakovne.lissen.viewmodel.PlayerViewModel
import java.util.Locale

/**
 * The book and series lines under the chapter number; all times at the playback speed. The series line is
 * always there for a book of a series (its name and number), its times by the setting; the book line is by its
 * setting. A tap on the series line opens the series screen, whatever the group screen setting says. The screen shows
 * times as 01:12:05, the screen reader gets them as "1 h 12 min 5 s".
 */
@Composable
fun PlayerProgressLines(
  playerViewModel: PlayerViewModel,
  libraryType: LibraryType,
  navigation: AppNavigationService,
  modifier: Modifier = Modifier,
) {
  if (libraryType != LibraryType.LIBRARY) return

  val showBook by playerProgressEnabled(PlayerProgressLine.BOOK)
  val showSeriesTimes by playerProgressEnabled(PlayerProgressLine.SERIES)

  val seriesViewModel: SeriesProgressViewModel = hiltViewModel()
  val book by playerViewModel.book.collectAsState()
  val position by playerViewModel.totalPosition.collectAsState()
  val speed by playerViewModel.playbackSpeed.collectAsState()
  val series by seriesViewModel.state.collectAsState()

  // the player is composed anew when it is shown again (back from the series screen): fetch the progress again
  LaunchedEffect(book?.id, showSeriesTimes) {
    seriesViewModel.refresh(book, withFacts = showSeriesTimes)
  }

  val current = book ?: return
  val resources = LocalResources.current

  Column(
    horizontalAlignment = Alignment.CenterHorizontally,
    modifier = modifier.fillMaxWidth(),
  ) {
    val span = liveSpan(current, position)

    if (showBook && span != null) {
      val spoken = bookLine(resources, span.atSpeed(speed), spoken = true)

      Text(
        text = bookLine(resources, span.atSpeed(speed), spoken = false),
        style = typography.bodyMedium,
        color = colorScheme.onBackground.copy(alpha = 0.6f),
        textAlign = TextAlign.Center,
        modifier =
          Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 1.dp)
            .clearAndSetSemantics { text = AnnotatedString(spoken) },
      )
    }

    val progress = series
    if (progress != null) {
      val times = span?.takeIf { showSeriesTimes }
      val spoken = seriesLine(resources, progress, current.id, times, speed, spoken = true)
      val openLabel = stringResource(R.string.qol_player_series_open)
      val open = { navigation.show(groupRoute(progress.ref.copy(coverItemIds = progress.bookIds?.take(3).orEmpty()))) }
      val name = progress.ref.title
      val visible = seriesLine(resources, progress, current.id, times, speed, spoken = false)

      Text(
        text =
          buildAnnotatedString {
            append(visible)
            val start = visible.indexOf(name)
            if (start >= 0) {
              addStyle(SpanStyle(color = colorScheme.primary, textDecoration = TextDecoration.Underline), start, start + name.length)
            }
          },
        style = typography.bodyMedium,
        color = colorScheme.onBackground.copy(alpha = 0.6f),
        textAlign = TextAlign.Center,
        modifier =
          Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = openLabel, role = Role.Button, onClick = open)
            .padding(horizontal = 16.dp, vertical = 1.dp)
            .clearAndSetSemantics {
              text = AnnotatedString(spoken)
              role = Role.Button
              onClick(label = openLabel) {
                open()
                true
              }
            },
      )
    }
  }
}

private fun liveSpan(
  book: DetailedItem,
  position: Double,
): ProgressSpan? = bookSpan(position, book.chapters.sumOf { it.duration })

internal fun bookLine(
  resources: Resources,
  span: ProgressSpan,
  spoken: Boolean,
): String =
  resources.getString(
    R.string.qol_player_book_line,
    duration(resources, span.elapsed, spoken),
    duration(resources, span.duration, spoken),
    span.percent,
    duration(resources, span.remaining, spoken),
  )

internal fun seriesLine(
  resources: Resources,
  series: SeriesProgress,
  bookId: String,
  book: ProgressSpan?,
  speed: Float,
  spoken: Boolean,
): String {
  val name = resources.getString(R.string.qol_player_series_name, series.ref.title)
  val numbered =
    series.position(bookId)?.let { (number, total) ->
      resources.getString(R.string.qol_player_series_number, name, number, total)
    } ?: return name

  val span = book?.let { series.span(bookId, it) }?.atSpeed(speed) ?: return numbered

  return resources.getString(
    R.string.qol_player_series_line,
    numbered,
    duration(resources, span.elapsed, spoken),
    duration(resources, span.duration, spoken),
    span.percent,
    duration(resources, span.remaining, spoken),
  )
}

/** "01:12:05" on screen, as the slider's times; "1 h 12 min 5 s" for the screen reader, without the parts that are zero. */
internal fun duration(
  resources: Resources,
  seconds: Double,
  spoken: Boolean,
): String {
  val (hours, minutes, secs) = timeParts(seconds)

  if (!spoken) return String.format(Locale.ROOT, "%02d:%02d:%02d", hours, minutes, secs)

  return buildList {
    if (hours > 0) add(resources.getString(R.string.qol_player_unit_hours, hours))
    if (minutes > 0) add(resources.getString(R.string.qol_player_unit_minutes, minutes))
    if (secs > 0 || isEmpty()) add(resources.getString(R.string.qol_player_unit_seconds, secs))
  }.joinToString(" ")
}
