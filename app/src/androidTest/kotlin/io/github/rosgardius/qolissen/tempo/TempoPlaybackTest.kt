package io.github.rosgardius.qolissen.tempo

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/**
 * Plays a generated WAV through ExoPlayer with [TempoAudioChain]: the processor takes the speed, the position the
 * player reports runs at that speed, and the playback ends when the timeline says.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class TempoPlaybackTest {
  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val file = File(context.cacheDir, "tempo-playback-test.wav")
  private var player: ExoPlayer? = null
  private lateinit var chain: TempoAudioChain

  @After
  fun release() {
    instrumentation.runOnMainSync { player?.release() }
    file.delete()
  }

  @Test
  fun playsAtTwiceTheSpeedOnTime() {
    writeWave(seconds = 8)
    start(speed = 2f)

    val samples = follow(timeoutMs = 15_000)

    assertTrue("the tempo processor is not active", samples.any { it.tempoActive })
    assertEquals(4_000.0, (samples.last().wallMs - samples.first { it.positionMs > 0 }.wallMs).toDouble(), 700.0)
    assertEquals(2.0, slope(samples, 1_000, 3_000), 0.15)
  }

  @Test
  fun followsAChangeOfSpeedAndASeek() {
    writeWave(seconds = 12)
    start(speed = 2f)
    SystemClock.sleep(1_500)
    instrumentation.runOnMainSync { player!!.setPlaybackSpeed(1.5f) }
    SystemClock.sleep(1_000)
    instrumentation.runOnMainSync { player!!.seekTo(4_000) }
    val seekedAt = SystemClock.elapsedRealtime()

    val samples = follow(timeoutMs = 15_000)

    assertTrue(samples.all { it.tempoActive || it.state == Player.STATE_ENDED })
    val after = samples.filter { it.wallMs - seekedAt > 1_000 && it.state == Player.STATE_READY }
    assertEquals(1.5, slope(after, after.first().wallMs - seekedAt, after.last().wallMs - seekedAt, seekedAt), 0.15)
    // From 4 s, the 8 s left take 5.3 s at 1.5x.
    assertEquals(5_333.0, (samples.last().wallMs - seekedAt).toDouble(), 800.0)
  }

  private class Sample(
    val wallMs: Long,
    val positionMs: Long,
    val state: Int,
    val tempoActive: Boolean,
  )

  private fun start(speed: Float) {
    instrumentation.runOnMainSync {
      val factory =
        object : DefaultRenderersFactory(context) {
          override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioOutputPlaybackParams: Boolean,
          ): AudioSink {
            chain = TempoAudioChain { true }
            return DefaultAudioSink.Builder(context).setAudioProcessorChain(chain).build()
          }
        }
      player =
        ExoPlayer.Builder(context, factory).build().apply {
          setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
          setPlaybackSpeed(speed)
          prepare()
          play()
        }
    }
  }

  // Samples the player every 50 ms until it ends.
  private fun follow(timeoutMs: Long): List<Sample> {
    val samples = mutableListOf<Sample>()
    val deadline = SystemClock.elapsedRealtime() + timeoutMs
    while (SystemClock.elapsedRealtime() < deadline) {
      var sample: Sample? = null
      instrumentation.runOnMainSync {
        val player = player!!
        sample = Sample(SystemClock.elapsedRealtime(), player.currentPosition, player.playbackState, chain.tempoActive)
      }
      samples += sample!!
      if (sample!!.state == Player.STATE_ENDED) return samples
      SystemClock.sleep(50)
    }
    throw AssertionError("the playback did not end in $timeoutMs ms")
  }

  // Media time per wall time between two moments, counted from the first sample (or from [origin]).
  private fun slope(
    samples: List<Sample>,
    fromMs: Long,
    toMs: Long,
    origin: Long = samples.first().wallMs,
  ): Double {
    val first = samples.first { it.wallMs - origin >= fromMs }
    val last = samples.last { it.wallMs - origin <= toMs }
    return (last.positionMs - first.positionMs).toDouble() / (last.wallMs - first.wallMs)
  }

  // A 440 Hz tone with a click every half second, 16-bit stereo at 44.1 kHz.
  private fun writeWave(seconds: Int) {
    val rate = 44100
    val frames = rate * seconds
    val data = ByteBuffer.allocate(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
    for (index in 0 until frames) {
      var value = 0.3 * sin(2.0 * PI * 440.0 * index / rate)
      if (index % (rate / 2) < 20) value += if (index % 2 == 0) 0.5 else -0.5
      val sample = (value * 32767).toInt().toShort()
      data.putShort(sample)
      data.putShort(sample)
    }
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    header.put("RIFF".toByteArray()).putInt(36 + frames * 4).put("WAVE".toByteArray())
    header
      .put("fmt ".toByteArray())
      .putInt(16)
      .putShort(1)
      .putShort(2)
      .putInt(rate)
      .putInt(rate * 4)
    header.putShort(4).putShort(16)
    header.put("data".toByteArray()).putInt(frames * 4)
    file.outputStream().use {
      it.write(header.array())
      it.write(data.array())
    }
  }
}
