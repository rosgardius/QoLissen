package io.github.rosgardius.qolissen.update.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.MaterialTheme.typography
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.rosgardius.qolissen.update.NotesBlock
import io.github.rosgardius.qolissen.update.ReleaseNotes
import io.github.rosgardius.qolissen.update.UpdateRelease
import io.github.rosgardius.qolissen.update.UpdateStage
import io.github.rosgardius.qolissen.update.UpdateState
import io.github.rosgardius.qolissen.update.UpdateStatus
import io.github.rosgardius.qolissen.update.failureText
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import org.grakovne.lissen.BuildConfig
import org.grakovne.lissen.R
import org.grakovne.lissen.ui.components.LissenToggle
import org.grakovne.lissen.ui.screens.settings.composable.SettingsSectionHeaderComposable
import org.grakovne.lissen.ui.screens.settings.composable.SettingsTopAppBar
import java.util.Locale

@Composable
fun UpdatesScreen(
  onBack: () -> Unit,
  viewModel: UpdatesViewModel = hiltViewModel(),
) {
  val context = LocalContext.current
  val state by viewModel.state.collectAsState()
  val playing by viewModel.playing.collectAsState()

  // The permission to install apps is asked only by turning the automatic install on: a dialog,
  // then the system settings. It is read again on return, and the switch turns on once granted.
  var canInstallPackages by remember { mutableStateOf(viewModel.canInstallPackages()) }
  var askPermission by remember { mutableStateOf(false) }
  var awaitingPermission by remember { mutableStateOf(false) }
  LifecycleResumeEffect(Unit) {
    canInstallPackages = viewModel.canInstallPackages()
    if (awaitingPermission) {
      awaitingPermission = false
      if (canInstallPackages) viewModel.setAutoInstall(true)
    }
    onPauseOrDispose { }
  }

  if (askPermission) {
    AlertDialog(
      onDismissRequest = { askPermission = false },
      title = { Text(stringResource(R.string.qol_updates_auto_install_title)) },
      text = { Text(stringResource(R.string.qol_updates_install_permission_text)) },
      // both buttons in one row, composed as they stand: Material composes the confirm button first
      // and places it last, so a screen reader that ignores traversal hints read "Allow" first
      confirmButton = {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          TextButton(onClick = { askPermission = false }) { Text(stringResource(android.R.string.cancel)) }
          TextButton(
            onClick = {
              askPermission = false
              awaitingPermission = true
              openInstallPermission(context)
            },
          ) { Text(stringResource(R.string.qol_updates_install_permission_action)) }
        }
      },
    )
  }

  ScreenLayout(
    topBar = {
      SettingsTopAppBar(
        title = stringResource(R.string.qol_updates_settings_title),
        onBack = onBack,
      )
    },
    bottomBar = {
      UpdateActionBar(
        state = state,
        playing = playing,
        checked = viewModel.checked,
        onCheck = viewModel::check,
        onDownload = viewModel::download,
        onPause = viewModel::pause,
        onCancel = viewModel::cancel,
        onInstall = viewModel::install,
      )
    },
  ) {
    Column(
      modifier =
        Modifier
          .fillMaxSize()
          .verticalScroll(rememberScrollState()),
    ) {
      Header(state)

      ToggleRow(
        title = stringResource(R.string.qol_updates_auto_check_title),
        description = stringResource(R.string.qol_updates_auto_check_description),
        checked = state.autoCheck,
        onCheckedChange = viewModel::setAutoCheck,
      )

      val silentSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
      ToggleRow(
        title = stringResource(R.string.qol_updates_auto_install_title),
        description =
          when (silentSupported) {
            true -> stringResource(R.string.qol_updates_auto_install_description)
            false -> stringResource(R.string.qol_updates_auto_install_unavailable)
          },
        // without the permission the automatic install cannot work, so it shows as off
        checked = silentSupported && state.autoCheck && state.autoInstall && canInstallPackages,
        enabled = silentSupported && state.autoCheck,
        onCheckedChange = { enable ->
          when {
            !enable -> viewModel.setAutoInstall(false)
            canInstallPackages -> viewModel.setAutoInstall(true)
            else -> askPermission = true
          }
        },
      )

      ReleaseNotesSection(releases = state.newer.ifEmpty { listOfNotNull(state.current) })

      if (state.all.isNotEmpty()) {
        LinkRow(
          text = stringResource(R.string.qol_updates_all_releases_title),
          onClick = { context.startActivity(ReleasesActivity.intent(context)) },
        )
      }

      Spacer(modifier = Modifier.height(16.dp))
    }
  }
}

@Composable
private fun Header(state: UpdateState) {
  val context = LocalContext.current
  Column(modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp)) {
    Text(
      text = stringResource(R.string.qol_updates_current_version, BuildConfig.VERSION_NAME),
      style = typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
      color = colorScheme.onBackground,
    )
    Text(
      text =
        state.lastCheckAt
          ?.let { stringResource(R.string.qol_updates_last_check, formatTime(context, it)) }
          ?: stringResource(R.string.qol_updates_never_checked),
      style = typography.bodyMedium,
      color = colorScheme.onSurfaceVariant,
      modifier = Modifier.padding(top = 4.dp),
    )
  }
}

@Composable
private fun ToggleRow(
  title: String,
  description: String,
  checked: Boolean,
  onCheckedChange: (Boolean) -> Unit,
  enabled: Boolean = true,
) {
  val alpha = if (enabled) 1f else 0.4f
  Row(
    modifier =
      Modifier
        .fillMaxWidth()
        .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
        .padding(horizontal = 24.dp, vertical = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = title,
        style = typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
        color = colorScheme.onBackground.copy(alpha = alpha),
        modifier = Modifier.padding(bottom = 2.dp),
      )
      Text(
        text = description,
        style = typography.bodyMedium,
        color = colorScheme.onSurfaceVariant.copy(alpha = alpha),
      )
    }
    LissenToggle(checked = checked, enabled = enabled)
  }
}

@Composable
private fun ReleaseNotesSection(releases: List<UpdateRelease>) {
  if (releases.isEmpty()) return

  SettingsSectionHeaderComposable(title = stringResource(R.string.qol_updates_release_notes_title))

  releases.forEach { release ->
    Text(
      text = stringResource(R.string.qol_updates_release_heading, release.version),
      style = typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
      color = colorScheme.onBackground,
      modifier =
        Modifier
          .padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 4.dp)
          .semantics { heading() },
    )

    ReleaseNotesBody(release)
  }
}

private data class MainAction(
  val text: String,
  val onClick: (() -> Unit)?,
  val clickLabel: String? = null,
)

/** The pinned bottom: a status line over the main button, which changes with the state. */
@Composable
private fun UpdateActionBar(
  state: UpdateState,
  playing: Boolean,
  checked: Flow<Unit>,
  onCheck: () -> Unit,
  onDownload: () -> Unit,
  onPause: () -> Unit,
  onCancel: () -> Unit,
  onInstall: () -> Unit,
) {
  val context = LocalContext.current
  val status = state.status

  val statusText: String? =
    when (status) {
      UpdateStatus.Idle -> {
        state.lastCheckAt?.let { stringResource(R.string.qol_updates_status_up_to_date) }
      }

      UpdateStatus.Checking -> {
        null
      }

      is UpdateStatus.Available -> {
        stringResource(R.string.qol_updates_status_available, status.release.version)
      }

      is UpdateStatus.Downloading -> {
        null
      }

      is UpdateStatus.Downloaded -> {
        when (status.deferred) {
          true -> stringResource(R.string.qol_updates_status_install_deferred)
          false -> stringResource(R.string.qol_updates_status_downloaded)
        }
      }

      is UpdateStatus.Installing -> {
        null
      }

      is UpdateStatus.Failed -> {
        failureText(context, status.stage, status.error)
      }
    }

  // The outcome of a check the user asked for and a failed download or install also go out as a
  // toast: every screen reader speaks a toast, while a status line that changes away from the focus
  // is not spoken. The pause lets the reader finish what the button says first.
  val currentStatusText by rememberUpdatedState(statusText)

  // toasts of one app wait in a queue, about 3.5 s each: a new one replaces the one on screen
  val shown = remember { arrayOfNulls<Toast>(1) }

  fun announce() {
    val text = currentStatusText ?: return
    shown[0]?.cancel()
    shown[0] = Toast.makeText(context, text, Toast.LENGTH_LONG).also { it.show() }
  }

  LaunchedEffect(checked) {
    checked.collect {
      delay(ANNOUNCE_DELAY_MS)
      announce()
    }
  }

  var previous by remember { mutableStateOf(status) }
  LaunchedEffect(status) {
    val before = previous
    previous = status
    // a failed check is told by the check above
    if (status is UpdateStatus.Failed && status.stage != UpdateStage.CHECK && before !is UpdateStatus.Failed) {
      delay(ANNOUNCE_DELAY_MS)
      announce()
    }
  }

  val warnPlayback =
    playing &&
      (status is UpdateStatus.Available || status is UpdateStatus.Downloading || (status is UpdateStatus.Downloaded && !status.deferred))

  val main: MainAction =
    when (status) {
      UpdateStatus.Idle -> {
        MainAction(stringResource(R.string.qol_updates_button_check), onCheck)
      }

      UpdateStatus.Checking -> {
        MainAction(stringResource(R.string.qol_updates_button_checking), null)
      }

      is UpdateStatus.Available -> {
        MainAction(
          stringResource(R.string.qol_updates_button_download, megabytes(status.release.apkSize)),
          onDownload,
        )
      }

      is UpdateStatus.Downloading -> {
        when (status.paused) {
          true -> {
            MainAction(
              stringResource(R.string.qol_updates_button_paused, status.percent),
              onDownload,
              stringResource(R.string.qol_updates_button_paused_action),
            )
          }

          false -> {
            MainAction(
              stringResource(R.string.qol_updates_button_downloading, status.percent),
              onPause,
              stringResource(R.string.qol_updates_button_downloading_action),
            )
          }
        }
      }

      is UpdateStatus.Downloaded -> {
        MainAction(stringResource(R.string.qol_updates_button_install), onInstall)
      }

      is UpdateStatus.Installing -> {
        MainAction(stringResource(R.string.qol_updates_button_installing), null)
      }

      is UpdateStatus.Failed -> {
        val retry =
          when (status.stage) {
            UpdateStage.CHECK -> onCheck
            UpdateStage.DOWNLOAD -> onDownload
            UpdateStage.INSTALL -> onInstall
          }
        MainAction(stringResource(R.string.qol_updates_button_retry), retry)
      }
    }

  Surface(color = colorScheme.surfaceContainer) {
    Column(
      modifier =
        Modifier
          .fillMaxWidth()
          .padding(horizontal = 24.dp, vertical = 12.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      statusText?.let {
        Text(
          text = it,
          style = typography.bodyMedium,
          color = colorScheme.onSurface,
        )
      }

      if (warnPlayback) {
        Text(
          text = stringResource(R.string.qol_updates_status_playback_warning),
          style = typography.bodyMedium,
          color = colorScheme.onSurfaceVariant,
        )
      }

      Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        ActionButton(
          text = main.text,
          onClick = main.onClick,
          clickLabel = main.clickLabel,
          primary = true,
          modifier = Modifier.weight(1f),
        )

        if (status is UpdateStatus.Downloading) {
          ActionButton(
            text = stringResource(R.string.qol_updates_button_cancel),
            onClick = onCancel,
            primary = false,
          )
        }
      }
    }
  }
}

/** A button with its own TalkBack action label ("double tap to pause"). */
@Composable
private fun ActionButton(
  text: String,
  onClick: (() -> Unit)?,
  primary: Boolean,
  modifier: Modifier = Modifier,
  clickLabel: String? = null,
) {
  val enabled = onClick != null
  val container =
    when {
      !primary -> Color.Transparent
      enabled -> colorScheme.primary
      else -> colorScheme.onSurface.copy(alpha = 0.12f)
    }
  val content =
    when {
      !primary -> colorScheme.primary
      enabled -> colorScheme.onPrimary
      else -> colorScheme.onSurface.copy(alpha = 0.6f)
    }

  Box(
    modifier =
      modifier
        .heightIn(min = 48.dp)
        .clip(RoundedCornerShape(24.dp))
        .background(container)
        .clickable(enabled = enabled, onClickLabel = clickLabel, role = Role.Button) { onClick?.invoke() },
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = text,
      style = typography.bodyLarge,
      color = content,
      textAlign = TextAlign.Center,
      modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
    )
  }
}

/** The size in megabytes with one decimal, 10,6 MB, counted in 1024s as file managers do. */
@Composable
private fun megabytes(bytes: Long): String =
  stringResource(R.string.qol_updates_size_mb, String.format(Locale.getDefault(), "%.1f", bytes / (1024.0 * 1024.0)))

private fun formatTime(
  context: Context,
  time: Long,
): String =
  DateUtils.formatDateTime(
    context,
    time,
    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME,
  )

private fun openInstallPermission(context: Context) {
  context.startActivity(
    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")),
  )
}

private const val ANNOUNCE_DELAY_MS = 500L
