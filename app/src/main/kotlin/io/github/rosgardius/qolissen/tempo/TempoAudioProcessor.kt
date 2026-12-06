package io.github.rosgardius.qolissen.tempo

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.EMPTY_BUFFER
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.util.UnstableApi
import timber.log.Timber
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Changes the speed of 16-bit or float PCM with [TempoEngine], in place of Media3's Sonic. Active while the tempo
 * differs from one, like Sonic. The sink drains the processors and flushes them before every change of speed, so a
 * stream between two flushes has one tempo, and the output frame k plays the input around k * tempo.
 */
@UnstableApi
class TempoAudioProcessor : AudioProcessor {
  private var tempo = 1f
  private var activeTempo = 1f
  private var pendingInputFormat = AudioFormat.NOT_SET
  private var inputFormat = AudioFormat.NOT_SET
  private var engine: TempoEngine? = null
  private var engineFormat = AudioFormat.NOT_SET
  private var writer: FrameWriter? = null
  private var block = FloatArray(0)
  private var buffer: ByteBuffer = EMPTY_BUFFER
  private var outputBuffer: ByteBuffer = EMPTY_BUFFER
  private var inputEnded = false

  /** The tempo the next flush applies; the engine takes 0.25 to 4. */
  fun setTempo(value: Float) {
    require(value >= TempoEngine.MINIMUM_TEMPO && value <= TempoEngine.MAXIMUM_TEMPO) { "Tempo $value is out of range." }
    tempo = value
  }

  /** The input duration played in [playoutDuration] of output since the last flush. */
  fun getMediaDuration(playoutDuration: Long): Long = (activeTempo.toDouble() * playoutDuration).toLong()

  override fun getDurationAfterProcessorApplied(durationUs: Long): Long = (durationUs / tempo.toDouble()).toLong()

  override fun configure(inputAudioFormat: AudioFormat): AudioFormat {
    if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) {
      throw UnhandledAudioFormatException(inputAudioFormat)
    }
    pendingInputFormat = inputAudioFormat
    return inputAudioFormat
  }

  override fun isActive(): Boolean = pendingInputFormat.sampleRate != Format.NO_VALUE && abs(tempo - 1f) >= CLOSE_THRESHOLD

  override fun queueInput(inputBuffer: ByteBuffer) {
    val engine = engine ?: return
    val writer = writer ?: return
    if (!inputBuffer.hasRemaining() || outputBuffer.hasRemaining()) return
    val channels = inputFormat.channelCount
    val float = inputFormat.encoding == C.ENCODING_PCM_FLOAT
    val sampleBytes = if (float) 4 else 2
    val frames = min(inputBuffer.remaining() / (channels * sampleBytes), BLOCK_FRAMES)
    if (frames == 0) return
    var position = inputBuffer.position()
    for (index in 0 until frames * channels) {
      block[index] =
        if (float) {
          inputBuffer.getFloat(position)
        } else {
          inputBuffer.getShort(position) / PCM_16_SCALE
        }
      position += sampleBytes
    }
    inputBuffer.position(position)
    writer.written = 0
    engine.process(block, 0, frames, activeTempo.toDouble(), writer)
    write(writer, float)
  }

  override fun queueEndOfStream() {
    inputEnded = true
  }

  override fun getOutput(): ByteBuffer {
    val engine = engine
    val writer = writer
    if (inputEnded && engine != null && writer != null && !engine.finished && !outputBuffer.hasRemaining()) {
      writer.written = 0
      engine.flush(writer)
      write(writer, inputFormat.encoding == C.ENCODING_PCM_FLOAT)
    }
    val output = outputBuffer
    outputBuffer = EMPTY_BUFFER
    return output
  }

  override fun isEnded(): Boolean = inputEnded && (engine?.finished ?: true) && !outputBuffer.hasRemaining()

  @Deprecated("Use flush(StreamMetadata)", ReplaceWith("flush(StreamMetadata.DEFAULT)"))
  override fun flush() = flush(StreamMetadata.DEFAULT)

  override fun flush(streamMetadata: StreamMetadata) {
    if (isActive()) {
      inputFormat = pendingInputFormat
      activeTempo = tempo
      val engine =
        engine?.takeIf { engineFormat == inputFormat }
          ?: TempoEngine().also { created ->
            created.prepare(inputFormat.sampleRate, inputFormat.channelCount, BLOCK_FRAMES)
            engine = created
            engineFormat = inputFormat
            writer = FrameWriter(inputFormat.channelCount, created.emitLimit)
            block = FloatArray(BLOCK_FRAMES * inputFormat.channelCount)
          }
      engine.reset(activeTempo.toDouble())
      Timber.d("Tempo engine: x$activeTempo, ${inputFormat.sampleRate} Hz, ${inputFormat.channelCount} channel(s)")
    }
    outputBuffer = EMPTY_BUFFER
    inputEnded = false
  }

  override fun reset() {
    tempo = 1f
    activeTempo = 1f
    pendingInputFormat = AudioFormat.NOT_SET
    inputFormat = AudioFormat.NOT_SET
    engine = null
    engineFormat = AudioFormat.NOT_SET
    writer = null
    block = FloatArray(0)
    buffer = EMPTY_BUFFER
    outputBuffer = EMPTY_BUFFER
    inputEnded = false
  }

  private fun write(
    writer: FrameWriter,
    float: Boolean,
  ) {
    val count = writer.written * writer.channels
    if (count == 0) return
    val size = count * (if (float) 4 else 2)
    if (buffer.capacity() < size) {
      buffer = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
    } else {
      buffer.clear()
    }
    val samples = writer.samples
    if (float) {
      for (index in 0 until count) buffer.putFloat(samples[index])
    } else {
      for (index in 0 until count) buffer.putShort(toPcm16(samples[index]))
    }
    buffer.flip()
    outputBuffer = buffer
  }

  private companion object {
    // The engine takes the input in blocks of this many frames and writes up to four times as many.
    const val BLOCK_FRAMES = 1024

    // As Sonic: a speed this close to one is one.
    const val CLOSE_THRESHOLD = 0.0001f

    const val PCM_16_SCALE = 32768f

    fun toPcm16(sample: Float): Short {
      val scaled = sample * PCM_16_SCALE
      return when {
        scaled >= Short.MAX_VALUE -> Short.MAX_VALUE
        scaled <= Short.MIN_VALUE -> Short.MIN_VALUE
        else -> scaled.roundToInt().toShort()
      }
    }
  }
}
