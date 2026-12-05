package io.github.rosgardius.qolissen.update.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import org.grakovne.lissen.BuildConfig
import org.grakovne.lissen.R
import org.grakovne.lissen.ui.screens.settings.advanced.AdvancedSettingsNavigationItemComposable

/** The "Updates" entry of the main settings screen. */
@Composable
fun UpdatesSettingsItem(viewModel: UpdatesItemViewModel = hiltViewModel()) {
  val context = LocalContext.current
  val state by viewModel.state.collectAsState()

  AdvancedSettingsNavigationItemComposable(
    title = stringResource(R.string.qol_updates_settings_title),
    description =
      state.latest
        ?.let { stringResource(R.string.qol_updates_settings_description_available, it.version) }
        ?: stringResource(R.string.qol_updates_settings_description, BuildConfig.VERSION_NAME),
    onclick = { context.startActivity(UpdatesActivity.intent(context)) },
  )
}
