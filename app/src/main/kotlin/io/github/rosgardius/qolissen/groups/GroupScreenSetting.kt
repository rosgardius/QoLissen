package io.github.rosgardius.qolissen.groups

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.grakovne.lissen.R
import org.grakovne.lissen.domain.LibraryEntry
import org.grakovne.lissen.ui.navigation.AppNavigationService
import org.grakovne.lissen.ui.screens.settings.composable.SettingsToggleItem

/**
 * Whether a group of the library (series, author, genre, narrator, playlist) opens on a screen of its
 * own instead of expanding in place. Off by default, as upstream. Kept apart from Hilt so that the
 * library's composables can read it in tests without a component.
 */
object GroupScreenSetting {
  private const val PREFS = "qolissen_library"
  private const val KEY = "group_screens"

  @Volatile
  private var state: MutableStateFlow<Boolean>? = null

  fun enabled(context: Context): StateFlow<Boolean> = state(context).asStateFlow()

  fun set(
    context: Context,
    value: Boolean,
  ) {
    prefs(context).edit { putBoolean(KEY, value) }
    state(context).value = value
  }

  private fun state(context: Context): MutableStateFlow<Boolean> =
    state ?: synchronized(this) {
      state ?: MutableStateFlow(prefs(context).getBoolean(KEY, false)).also { state = it }
    }

  private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

@Composable
private fun groupScreensEnabled(): State<Boolean> {
  val context = LocalContext.current
  return GroupScreenSetting.enabled(context).collectAsState()
}

/** Opens a library group on its screen when the setting is on, otherwise expands it in place. */
class GroupOpener(
  private val enabled: State<Boolean>,
  private val navigation: AppNavigationService,
) {
  fun toggle(
    entry: LibraryEntry,
    expand: () -> Unit,
  ) {
    val ref = entry.toGroupRef()
    when {
      enabled.value && ref != null -> navigation.show(groupRoute(ref))
      else -> expand()
    }
  }
}

/**
 * The opener for the library screen. [onSettingChanged] runs when the library is shown again after
 * the setting was switched (it lives in the appearance settings), to collapse the expanded groups.
 */
@Composable
fun rememberGroupOpener(
  navigation: AppNavigationService,
  onSettingChanged: () -> Unit,
): GroupOpener {
  val enabled = groupScreensEnabled()
  var seen by rememberSaveable { mutableStateOf(enabled.value) }

  LaunchedEffect(enabled.value) {
    if (enabled.value != seen) {
      seen = enabled.value
      onSettingChanged()
    }
  }

  return remember(navigation) { GroupOpener(enabled, navigation) }
}

/** The trailing icon of a group row while groups open on a screen, or null to keep upstream's. */
@Composable
fun groupChevron(expanded: Boolean): ImageVector? {
  val enabled by groupScreensEnabled()
  return when {
    enabled && !expanded -> Icons.AutoMirrored.Outlined.KeyboardArrowRight
    else -> null
  }
}

/** The switch in the appearance settings. */
@Composable
fun GroupScreensSettingsItem() {
  val context = LocalContext.current
  val checked by groupScreensEnabled()

  SettingsToggleItem(
    title = stringResource(R.string.qol_groups_setting_title),
    description = stringResource(R.string.qol_groups_setting_description),
    initialState = checked,
  ) { GroupScreenSetting.set(context, it) }
}
