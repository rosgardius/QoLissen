package io.github.rosgardius.qolissen.update.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rosgardius.qolissen.update.ApkInstaller
import io.github.rosgardius.qolissen.update.ListeningTracker
import io.github.rosgardius.qolissen.update.UpdateManager
import io.github.rosgardius.qolissen.update.UpdateNotifications
import io.github.rosgardius.qolissen.update.UpdateState
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.grakovne.lissen.persistence.preferences.AppearancePreferences
import org.grakovne.lissen.ui.theme.LissenTheme
import javax.inject.Inject

/**
 * The updates screen, an activity of its own: notifications open it directly, and the upstream
 * navigation stays untouched.
 */
@AndroidEntryPoint
class UpdatesActivity : ComponentActivity() {
  @Inject
  lateinit var appearancePreferences: AppearancePreferences

  @Inject
  lateinit var notifications: UpdateNotifications

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()

    setContent {
      val colorScheme by appearancePreferences.colorSchemeFlow.collectAsState(initial = appearancePreferences.getColorScheme())
      val materialYou by appearancePreferences.materialYouFlow.collectAsState(initial = appearancePreferences.getMaterialYouColors())

      LissenTheme(colorScheme, materialYou) {
        UpdatesScreen(onBack = ::finish)
      }
    }
  }

  override fun onStart() {
    super.onStart()
    visible = true
    notifications.cancelMessages()
  }

  override fun onStop() {
    visible = false
    super.onStop()
  }

  companion object {
    @Volatile
    var visible: Boolean = false
      private set

    fun intent(context: Context) = Intent(context, UpdatesActivity::class.java)
  }
}

@HiltViewModel
class UpdatesViewModel
  @Inject
  constructor(
    private val manager: UpdateManager,
    private val installer: ApkInstaller,
    tracker: ListeningTracker,
  ) : ViewModel() {
    val state: StateFlow<UpdateState> = manager.state

    val playing: StateFlow<Boolean> = tracker.playing.stateIn(viewModelScope, SharingStarted.Eagerly, tracker.playing.value)

    fun canInstallPackages() = installer.canInstallPackages()

    private val _checked = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** A check the user asked for has ended, with any outcome, also one answered from the cache. */
    val checked: SharedFlow<Unit> = _checked.asSharedFlow()

    fun check() {
      viewModelScope.launch {
        manager.checkFromUi().join()
        _checked.emit(Unit)
      }
    }

    fun download() = manager.startDownload()

    fun pause() = manager.pause()

    fun cancel() = manager.cancel()

    fun install() = manager.installFromUi()

    fun setAutoCheck(enabled: Boolean) = manager.setAutoCheck(enabled)

    fun setAutoInstall(enabled: Boolean) = manager.setAutoInstall(enabled)
  }

@HiltViewModel
class UpdatesItemViewModel
  @Inject
  constructor(
    manager: UpdateManager,
  ) : ViewModel() {
    val state: StateFlow<UpdateState> = manager.state
  }
