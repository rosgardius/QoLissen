package io.github.rosgardius.qolissen.update.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForwardIos
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.MaterialTheme.typography
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.rosgardius.qolissen.update.NotesBlock
import io.github.rosgardius.qolissen.update.ReleaseNotes
import io.github.rosgardius.qolissen.update.UpdateRelease
import org.grakovne.lissen.R
import java.util.Locale

/** The description of [release] in the phone's language: headings, list items and lines. */
@Composable
internal fun ReleaseNotesBody(release: UpdateRelease) {
  val language = Locale.getDefault().language
  val blocks = remember(release, language) { ReleaseNotes.parse(ReleaseNotes.localized(release.notes, language)) }
  if (blocks.isEmpty()) {
    NotesText(stringResource(R.string.qol_updates_release_notes_unavailable))
  }

  blocks.forEach { block ->
    when (block) {
      is NotesBlock.Heading -> {
        Text(
          text = block.text,
          style = typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
          color = colorScheme.onBackground,
          modifier =
            Modifier
              .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 2.dp)
              .semantics { heading() },
        )
      }

      is NotesBlock.Item -> {
        Row(modifier = Modifier.padding(horizontal = 24.dp, vertical = 2.dp)) {
          // the bullet is drawn, not read
          Text(
            text = "•",
            style = typography.bodyMedium,
            color = colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 8.dp).clearAndSetSemantics { },
          )
          Text(text = block.text, style = typography.bodyMedium, color = colorScheme.onBackground)
        }
      }

      is NotesBlock.Paragraph -> {
        NotesText(block.text)
      }
    }
  }
}

@Composable
internal fun NotesText(text: String) {
  Text(
    text = text,
    style = typography.bodyMedium,
    color = colorScheme.onBackground,
    modifier = Modifier.padding(horizontal = 24.dp, vertical = 2.dp),
  )
}

/** A row that opens another window. */
@Composable
internal fun LinkRow(
  text: String,
  onClick: () -> Unit,
) {
  Row(
    modifier =
      Modifier
        .fillMaxWidth()
        .clickable(role = Role.Button, onClick = onClick)
        .padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 16.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      text = text,
      style = typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
      color = colorScheme.onBackground,
      modifier = Modifier.weight(1f),
    )
    Icon(
      imageVector = Icons.AutoMirrored.Outlined.ArrowForwardIos,
      contentDescription = null,
      tint = colorScheme.onSurfaceVariant,
    )
  }
}
