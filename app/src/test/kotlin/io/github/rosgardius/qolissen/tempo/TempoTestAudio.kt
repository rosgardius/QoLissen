package io.github.rosgardius.qolissen.tempo

/** Runs the engine over a whole signal: fixed blocks, then the flush. */
internal fun stretch(
  input: FloatArray,
  sampleRate: Int,
  channels: Int,
  tempo: Float,
  block: Int = 1024,
): FloatArray {
  val engine = TempoEngine()
  engine.prepare(sampleRate, channels, 1024)
  engine.reset(tempo.toDouble())
  val writer = FrameWriter(channels, engine.emitLimit)
  val output = FloatList(input.size * 4 + 1024)
  val frames = input.size / channels
  var start = 0
  while (start < frames) {
    val count = minOf(block, frames - start)
    writer.written = 0
    engine.process(input, start * channels, count, tempo.toDouble(), writer)
    output.add(writer.samples, writer.written * channels)
    start += count
  }
  while (!engine.finished) {
    writer.written = 0
    engine.flush(writer)
    output.add(writer.samples, writer.written * channels)
  }
  return output.toArray()
}

internal class FloatList(
  capacity: Int,
) {
  private var data = FloatArray(capacity)
  var size = 0
    private set

  fun add(
    source: FloatArray,
    count: Int,
  ) {
    if (size + count > data.size) data = data.copyOf(maxOf(data.size * 2, size + count))
    System.arraycopy(source, 0, data, size, count)
    size += count
  }

  fun toArray(): FloatArray = data.copyOf(size)
}

internal fun sine(
  frequency: Double,
  sampleRate: Int,
  frames: Int,
  amplitude: Double = 0.5,
): FloatArray = FloatArray(frames) { (amplitude * kotlin.math.sin(2.0 * Math.PI * frequency * it / sampleRate)).toFloat() }
