package io.github.rosgardius.qolissen.tempo

/**
 * Where the output of every input frame is due: target(x) is the sum of 1 / tempo over the input frames before x,
 * each frame counted at the tempo in force when it arrived. The engine steers its output towards target(position)
 * and the flush cuts it at target(end), so the output is sum(N_i / tempo_i) frames long whatever the blocks were.
 *
 * A list of breakpoints, one per change of tempo; when it is full, the newest change is folded into the last segment
 * with the average tempo that keeps both of its ends exact.
 */
internal class TempoTimeline {
  private val frames = LongArray(CAPACITY)
  private val targets = DoubleArray(CAPACITY)
  private val tempos = DoubleArray(CAPACITY)
  private var count = 0
  private var first = 0

  val currentTempo: Double get() = tempos[last]

  private val last: Int get() = (first + count - 1) % CAPACITY

  /** The inverse of [target]: the input position whose output is due at the given output position. */
  fun frame(target: Double): Double {
    var slot = first
    for (step in 1 until count) {
      val next = (slot + 1) % CAPACITY
      if (target < targets[next]) break
      slot = next
    }
    return frames[slot] + ((target - targets[slot]) * tempos[slot])
  }

  /** The first change of tempo after the frame, or positive infinity when none is known yet. */
  fun nextFrame(frame: Double): Double {
    var slot = first
    for (step in 0 until count) {
      if (frames[slot] > frame) return frames[slot].toDouble()
      slot = (slot + 1) % CAPACITY
    }
    return Double.POSITIVE_INFINITY
  }

  fun reset(tempo: Double) {
    first = 0
    count = 1
    frames[0] = 0
    targets[0] = 0.0
    tempos[0] = tempo
  }

  /** From the given input frame on, frames count at the given tempo. Frames are handed in increasing order. */
  fun setTempo(
    frame: Long,
    tempo: Double,
  ) {
    val last = last
    if (tempo == tempos[last]) return
    if (frame == frames[last]) {
      tempos[last] = tempo
      return
    }
    val target = targets[last] + ((frame - frames[last]) / tempos[last])
    if (count == CAPACITY) {
      val previous = (last + CAPACITY - 1) % CAPACITY
      tempos[previous] = (frame - frames[previous]) / (target - targets[previous])
      frames[last] = frame
      targets[last] = target
      tempos[last] = tempo
      return
    }
    val slot = (last + 1) % CAPACITY
    frames[slot] = frame
    targets[slot] = target
    tempos[slot] = tempo
    count++
  }

  fun target(frame: Double): Double {
    val slot = findSlot(frame)
    return targets[slot] + ((frame - frames[slot]) / tempos[slot])
  }

  fun tempoAt(frame: Double): Double = tempos[findSlot(frame)]

  /** Drops the segments that end at or before the frame: nothing before it is asked for again. */
  fun trim(frame: Double) {
    while (count > 1) {
      val next = (first + 1) % CAPACITY
      if (frames[next] > frame) break
      first = next
      count--
    }
  }

  private fun findSlot(frame: Double): Int {
    var slot = first
    for (step in 1 until count) {
      val next = (slot + 1) % CAPACITY
      if (frame < frames[next]) break
      slot = next
    }
    return slot
  }

  private companion object {
    const val CAPACITY = 64
  }
}
