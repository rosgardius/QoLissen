package io.github.rosgardius.qolissen.update

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.grakovne.lissen.common.RunningComponent
import org.grakovne.lissen.playback.PlaybackEvent
import org.grakovne.lissen.playback.PlaybackEventBus
import javax.inject.Inject
import javax.inject.Singleton

/** Follows the player for [InstallGate]. Lives on the main thread, as the player does. */
@Singleton
class ListeningTracker
  @Inject
  constructor(
    @param:ApplicationContext private val context: Context,
    private val player: ExoPlayer,
    private val playbackEventBus: PlaybackEventBus,
  ) : RunningComponent {
    private val scope = MainScope()

    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Anything [snapshot] reads has changed. */
    val changes: SharedFlow<Unit> = _changes.asSharedFlow()

    private val _playing = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = _playing.asStateFlow()

    // a fresh process has played nothing yet: it counts as stopped since its start
    private var stoppedAt: Long? = SystemClock.elapsedRealtime()
    private var stoppedByNoisy = false
    private var timerExpiredAt: Long? = null

    private val listener =
      object : Player.Listener {
        override fun onPlayWhenReadyChanged(
          playWhenReady: Boolean,
          reason: Int,
        ) {
          when (playWhenReady) {
            true -> {
              stoppedAt = null
              stoppedByNoisy = false
              timerExpiredAt = null
            }

            false -> {
              stoppedAt = SystemClock.elapsedRealtime()
              stoppedByNoisy = reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY
            }
          }
          changed()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
          if (playbackState == Player.STATE_ENDED && stoppedAt == null) stoppedAt = SystemClock.elapsedRealtime()
          changed()
        }

        override fun onTimelineChanged(
          timeline: Timeline,
          reason: Int,
        ) = changed()
      }

    override fun onCreate() {
      player.addListener(listener)

      scope.launch {
        playbackEventBus.events.collect { event ->
          if (event is PlaybackEvent.TimerExpired) {
            timerExpiredAt = SystemClock.elapsedRealtime()
            changed()
          }
        }
      }

      ProcessLifecycleOwner.get().lifecycle.addObserver(
        object : DefaultLifecycleObserver {
          override fun onStart(owner: LifecycleOwner) = changed()

          override fun onStop(owner: LifecycleOwner) = changed()
        },
      )
    }

    fun snapshot(chargingIdle: Boolean = false): ListeningSnapshot {
      val now = SystemClock.elapsedRealtime()
      val playing = isPlaying()
      return ListeningSnapshot(
        now = now,
        playing = playing,
        playerClosed = player.mediaItemCount == 0 || player.playbackState == Player.STATE_IDLE,
        inCall = inCall(),
        appVisible = isAppVisible(),
        chargingIdle = chargingIdle,
        stoppedAt = if (playing) null else stoppedAt ?: now,
        stoppedByNoisy = stoppedByNoisy,
        timerExpiredAt = timerExpiredAt,
      )
    }

    private fun isPlaying(): Boolean {
      val state = player.playbackState
      return player.playWhenReady && (state == Player.STATE_READY || state == Player.STATE_BUFFERING)
    }

    private fun inCall(): Boolean {
      val mode = context.getSystemService(AudioManager::class.java)?.mode ?: return false
      return mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION || mode == AudioManager.MODE_RINGTONE
    }

    private fun changed() {
      _playing.value = isPlaying()
      _changes.tryEmit(Unit)
    }

    companion object {
      fun isAppVisible(): Boolean =
        ProcessLifecycleOwner
          .get()
          .lifecycle.currentState
          .isAtLeast(Lifecycle.State.STARTED)
    }
  }
