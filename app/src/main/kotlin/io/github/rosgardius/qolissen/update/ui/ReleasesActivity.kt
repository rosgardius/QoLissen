package io.github.rosgardius.qolissen.update.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.MaterialTheme.typography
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import dagger.hilt.android.AndroidEntryPoint
import io.github.rosgardius.qolissen.update.UpdateRelease
import org.grakovne.lissen.R
import org.grakovne.lissen.persistence.preferences.AppearancePreferences
import org.grakovne.lissen.ui.screens.settings.composable.SettingsTopAppBar
import org.grakovne.lissen.ui.theme.LissenTheme
import javax.inject.Inject

/** Every release with its description, each folded under a button. */
@AndroidEntryPoint
class ReleasesActivity : ComponentActivity() {
  @Inject
  lateinit var appearancePreferences: AppearancePreferences

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()

    setContent {
      val colorScheme by appearancePreferences.colorSchemeFlow.collectAsState(initial = appearancePreferences.getColorScheme())
      val materialYou by appearancePreferences.materialYouFlow.collectAsState(initial = appearancePreferences.getMaterialYouColors())

      LissenTheme(colorScheme, materialYou) {
        ReleasesScreen(onBack = ::finish)
      }
    }
  }

  companion object {
    fun intent(context: Context) = Intent(context, ReleasesActivity::class.java)
  }
}

@Composable
private fun ReleasesScreen(
  onBack: () -> Unit,
  viewModel: UpdatesItemViewModel = hiltViewModel(),
) {
  val state by viewModel.state.collectAsState()
  var expanded by remember { mutableStateOf(emptySet<Int>()) }

  ScreenLayout(
    topBar = {
      SettingsTopAppBar(
        title = stringResource(R.string.qol_updates_release_notes_title),
        onBack = onBack,
      )
    },
  ) {
    if (state.all.isEmpty()) {
      Text(
        text = stringResource(R.string.qol_updates_never_checked),
        style = typography.bodyMedium,
        color = colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(24.dp),
      )
      return@ScreenLayout
    }

    LazyColumn(
      modifier = Modifier.fillMaxSize(),
    ) {
      items(state.all, key = { it.number }) { release ->
        val open = release.number in expanded
        ReleaseItem(
          release = release,
          open = open,
          onToggle = { expanded = if (open) expanded - release.number else expanded + release.number },
        )
      }
    }
  }
}

/** A heading button with its collapsed or expanded state; a screen reader can jump between releases by headings. */
@Composable
private fun ReleaseItem(
  release: UpdateRelease,
  open: Boolean,
  onToggle: () -> Unit,
) {
  val context = LocalContext.current
  // as Material 3 marks an expandable control (ExposedDropdownMenuBox): the state is described, so
  // every screen reader says it, not only those that infer it from expand and collapse actions
  val state =
    stringResource(
      when (open) {
        true -> R.string.qol_updates_release_expanded
        false -> R.string.qol_updates_release_collapsed
      },
    )
  val title = stringResource(R.string.qol_updates_release_heading, release.version)
  val label =
    release.publishedAt
      ?.let { "$title, ${DateUtils.formatDateTime(context, it, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR)}" }
      ?: title

  Column {
    Row(
      modifier =
        Modifier
          .fillMaxWidth()
          .clickable(role = Role.Button, onClick = onToggle)
          .semantics {
            heading()
            stateDescription = state
          }.padding(horizontal = 24.dp, vertical = 14.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = label,
        style = typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        color = colorScheme.onBackground,
        modifier = Modifier.weight(1f),
      )
      Icon(
        imageVector = if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
        contentDescription = null,
        tint = colorScheme.onSurfaceVariant,
      )
    }

    if (open) {
      ReleaseNotesBody(release)
    }
  }
}
