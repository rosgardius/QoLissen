package io.github.rosgardius.qolissen.tempo

import android.content.Context
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor

/**
 * Media3's default chain (silence skipping, then Sonic) with [TempoAudioProcessor] after it. A speed goes to the
 * tempo processor while [enabled] says so and the pitch is untouched, otherwise to Sonic as upstream; the one that
 * does not get it stays inactive. The sink applies playback parameters only between two streams (after a drain or a
 * flush), so a switch takes effect from the next change of speed or seek.
 */
@UnstableApi
class TempoAudioChain(
  private val enabled: () -> Boolean,
) : AudioProcessorChain {
  private val silenceSkipping = SilenceSkippingAudioProcessor()
  private val sonic = SonicAudioProcessor()
  private val tempo = TempoAudioProcessor()
  private val processors = arrayOf<AudioProcessor>(silenceSkipping, sonic, tempo)

  /** Whether the speed in force goes through [TempoAudioProcessor]. */
  internal val tempoActive: Boolean get() = tempo.isActive

  override fun getAudioProcessors(): Array<AudioProcessor> = processors

  override fun applyPlaybackParameters(playbackParameters: PlaybackParameters): PlaybackParameters {
    val speed = playbackParameters.speed
    val ours =
      enabled() &&
        playbackParameters.pitch == 1f &&
        speed >= TempoEngine.MINIMUM_TEMPO &&
        speed <= TempoEngine.MAXIMUM_TEMPO
    if (ours) {
      sonic.setSpeed(1f)
      sonic.setPitch(1f)
      tempo.setTempo(speed)
    } else {
      tempo.setTempo(1f)
      sonic.setSpeed(speed)
      sonic.setPitch(playbackParameters.pitch)
    }
    return playbackParameters
  }

  override fun applySkipSilenceEnabled(skipSilenceEnabled: Boolean): Boolean {
    silenceSkipping.setEnabled(skipSilenceEnabled)
    return skipSilenceEnabled
  }

  override fun getMediaDuration(playoutDuration: Long): Long =
    when {
      tempo.isActive -> tempo.getMediaDuration(playoutDuration)
      sonic.isActive -> sonic.getMediaDuration(playoutDuration)
      else -> playoutDuration
    }

  override fun getSkippedOutputFrameCount(): Long = silenceSkipping.skippedFrames
}

/** The upstream renderers with an audio sink that changes speed through [TempoAudioChain]. */
@UnstableApi
open class TempoRenderersFactory(
  context: Context,
) : DefaultRenderersFactory(context) {
  override fun buildAudioSink(
    context: Context,
    enableFloatOutput: Boolean,
    enableAudioOutputPlaybackParams: Boolean,
  ): AudioSink? {
    val appContext = context.applicationContext
    return DefaultAudioSink
      .Builder(context)
      .setEnableFloatOutput(enableFloatOutput)
      .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
      .setAudioProcessorChain(TempoAudioChain { SmoothSpeedSetting.isEnabled(appContext) })
      .build()
  }
}
