package io.github.rosgardius.qolissen.tempo

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Interleaved output frames the engine writes into: [written] of [capacity] frames are taken. */
internal class FrameWriter(
  val channels: Int,
  val capacity: Int,
) {
  val samples = FloatArray(capacity * channels)
  var written = 0

  val free: Int get() = capacity - written
}

/**
 * Changes the tempo of audio without changing its pitch: plain WSOLA, ported from the Effects policy of Exiron's tempo
 * processor (D:\c# projects\Sooslandia\Exiron, src/Audio.Processors/Tempo, facaf81) without its protection of attacks.
 *
 * Everything the engine does is a sequence of units that start and end in the same clean state: the output is final
 * up to the frame counted by [produced], and the next output frame continues the input at [position]. A unit is a copy
 * (at a tempo of one), or a crossfade of one segment hop from the input at the position to the input where it
 * continues best, after which the position continues from there.
 *
 * Time is kept by the timeline, not by the units: produced - target(position) is how far the output runs ahead of
 * where the consumed input says it should be. Every unit is sized from it, so rounding in one unit is corrected by the
 * next and nothing drifts; the flush then cuts the output at target(end of input) exactly.
 *
 * A unit runs as soon as the input it reads is there, and not before. Its decision depends only on the state and the
 * input, so the output is the same whatever the blocks were.
 *
 * The similarity measure of the search is the normalised cross-correlation, whose peak is smooth enough for a
 * parabola to find a lag between two frames. It looks at a decimated sum first and refines at the full rate around the
 * best coarse lag; it also scores every lag of the range and takes the best of those only when it correlates clearly
 * better (beeps, bells and other tones the decimated sum is blind to).
 *
 * Attacks are left to the search. Exiron copies the region of an attack one to one and lets the segments after it pay
 * the time back; on speech, where nearly every consonant is an attack, that played the start of every syllable at the
 * original speed and skipped the rest to catch up, and a gentler variant still made the voice stumble. The cost is
 * that at 2x and above part of short clicks and hits is lost, and slower than real time some are doubled.
 */
internal class TempoEngine {
  private var analysis = FloatArray(0)
  private var candidateImaginary = FloatArray(0)
  private var candidateReal = FloatArray(0)
  private var correlationFrame = FloatArray(0)
  private var decimated = FloatArray(0)
  private var fadeIn = FloatArray(0)
  private var fadeOut = FloatArray(0)
  private var history = FloatArray(0)
  private var pending = FloatArray(0)
  private var products = FloatArray(0)
  private var referenceImaginary = FloatArray(0)
  private var referenceReal = FloatArray(0)
  private val timeline = TempoTimeline()
  private var weights = FloatArray(0)
  private var arrived = 0L
  private var backReach = 0
  private var capacity = 0
  private var channels = 0
  private var correlation: RealFft? = null
  private var decimation = 0
  private var emitted = 0L
  private var ending = false
  private var energies = DoubleArray(0)
  private var historyStart = 0L
  private var hop = 0
  private var pendingCapacity = 0
  private var pendingEnd = 0
  private var pendingStart = 0
  private var position = 0.0
  private var produced = 0L
  private var scores = DoubleArray(0)
  private var target = 0L
  private var tolerance = 0
  private var weightsLength = 0
  private var wideScores = DoubleArray(0)

  /** The most frames a process or flush call writes. */
  var emitLimit = 0
    private set

  /** Whether the flush has written everything the stream has. */
  var finished = false
    private set

  private val pendingCount: Int get() = pendingEnd - pendingStart

  private val pendingRoom: Int get() = pendingCapacity - pendingCount

  /**
   * Writes what is left once the input has ended. Call it until [finished]: one call writes at most [emitLimit]
   * frames.
   */
  fun flush(output: FrameWriter) {
    if (finished) return
    if (!ending) {
      ending = true
      target = Math.rint(timeline.target(arrived.toDouble())).toLong()
    }
    while (true) {
      truncate()
      val room = min(output.free, emitLimit - output.written)
      if (room <= 0) return
      if (pendingCount > 0) {
        emit(output, room)
        continue
      }
      if (produced >= target) {
        finished = true
        return
      }
      // Past the end of the input the engine keeps going over silence, so the last real frames are spliced like any
      // other, and the cut at the target throws away whatever the silence produced.
      if (!run()) appendSilence()
    }
  }

  fun prepare(
    sampleRate: Int,
    channels: Int,
    maxBlockFrames: Int,
  ) {
    this.channels = channels
    decimation = max(1, sampleRate / DECIMATED_RATE)
    hop = max(16, Math.rint(sampleRate * HOP_SECONDS).toInt())
    tolerance = hop / 2
    emitLimit = min(Int.MAX_VALUE.toLong(), ceil(maxBlockFrames * MAXIMUM_TEMPO).toLong()).toInt()
    // The furthest a segment unit reads ahead of the position: a nominal jump of hop * (tempo - 1) plus the two hops
    // of schedule it may repay, the search tolerance, and the two hops of the segment it compares. Backwards, at a
    // quarter of the speed a unit reaches 0.75 hop behind the position for the jump, one more hop of schedule and the
    // tolerance; the interpolator wants its own taps before that.
    val reach =
      (ceil(hop * (MAXIMUM_TEMPO + 1.0)).toLong() + 1) +
        tolerance +
        (2L * hop) +
        FractionalDelay.REACH_AFTER +
        2
    backReach = ceil(hop * 2.25).toInt() + FractionalDelay.REACH_BEFORE + 3
    val unitOutput = hop
    val crossfade = hop
    // The queue also holds what runs ahead of the schedule, which may not leave before its input has arrived.
    val queueSlack = ceil(sampleRate * SCHEDULE_SLACK_SECONDS).toLong() + hop
    pendingCapacity = checkedSize(emitLimit + (2L * unitOutput) + queueSlack)
    // Input is consumed as soon as a unit can run, so what waits in the history is the reach, one block that arrived
    // before the units could take it and, while the output queue is full, what arrives until it drains.
    capacity = checkedSize(backReach.toLong() + reach + (2L * maxBlockFrames) + unitOutput + LEAD + 64)
    history = FloatArray(checkedSize(capacity.toLong() * channels))
    analysis = FloatArray(if (channels == 1) 0 else capacity)
    pending = FloatArray(checkedSize(pendingCapacity.toLong() * channels))
    fadeIn = FloatArray(crossfade)
    fadeOut = FloatArray(crossfade)
    weights = FloatArray(crossfade)
    prepareSearch()
    weightsLength = 0
  }

  /** Takes a block of interleaved input and writes what is ready, at most [emitLimit] frames. */
  fun process(
    interleaved: FloatArray,
    offset: Int,
    frames: Int,
    tempo: Double,
    output: FrameWriter,
  ) {
    check(!ending) { "The tempo engine has flushed its tail; reset it to start another stream." }
    append(interleaved, offset, frames, tempo)
    val limit = emitLimit
    while (true) {
      val progressed = run()
      val emitted = emit(output, limit - output.written)
      if (!progressed && emitted == 0) break
    }
  }

  /**
   * Starts a new stream. The history starts [LEAD] frames of silence before the first input frame, so the
   * interpolator can read the stream's first frames at a fraction like any other.
   */
  fun reset(tempo: Double) {
    historyStart = -LEAD.toLong()
    for (channel in 0 until channels) {
      history.fill(0f, channel * capacity, (channel * capacity) + LEAD)
    }
    analysis.fill(0f, 0, min(LEAD, analysis.size))
    arrived = 0
    position = 0.0
    produced = 0
    emitted = 0
    pendingStart = 0
    pendingEnd = 0
    ending = false
    finished = false
    target = 0
    timeline.reset(tempo)
  }

  private fun append(
    interleaved: FloatArray,
    offset: Int,
    frames: Int,
    tempo: Double,
  ) {
    timeline.setTempo(arrived, tempo)
    if (frames == 0) return
    val start = makeRoom(frames)
    for (channel in 0 until channels) {
      val plane = (channel * capacity) + start
      var sample = offset + channel
      for (index in 0 until frames) {
        history[plane + index] = interleaved[sample]
        sample += channels
      }
    }
    if (channels > 1) {
      System.arraycopy(history, start, analysis, start, frames)
      for (channel in 1 until channels) {
        val plane = (channel * capacity) + start
        for (index in 0 until frames) {
          analysis[start + index] += history[plane + index]
        }
      }
    }
    arrived += frames
  }

  private fun appendSilence() {
    val frames = min(compact(), max(1, emitLimit))
    val start = makeRoom(frames)
    for (channel in 0 until channels) {
      history.fill(0f, (channel * capacity) + start, (channel * capacity) + start + frames)
    }
    if (channels > 1) analysis.fill(0f, start, start + frames)
    arrived += frames
  }

  // Moves the history down, keeping what a unit can still reach behind the position; returns the free room.
  private fun compact(): Int {
    val used = arrived - historyStart
    val keep = max(historyStart, floor(position).toLong() - backReach)
    val shift = (keep - historyStart).toInt()
    if (shift > 0) {
      val remaining = (used - shift).toInt()
      for (channel in 0 until channels) {
        val offset = channel * capacity
        System.arraycopy(history, offset + shift, history, offset, remaining)
      }
      if (channels > 1) System.arraycopy(analysis, shift, analysis, 0, remaining)
      historyStart = keep
    }
    return (capacity - (arrived - historyStart)).toInt()
  }

  private fun compactPending(frames: Int) {
    if (pendingEnd + frames <= pendingCapacity) return
    val count = pendingCount
    for (channel in 0 until channels) {
      val offset = channel * pendingCapacity
      System.arraycopy(pending, offset + pendingStart, pending, offset, count)
    }
    pendingStart = 0
    pendingEnd = count
  }

  private fun emit(
    output: FrameWriter,
    limit: Int,
  ): Int {
    var count = min(pendingCount, min(output.free, limit))
    // Nothing leaves before its input has arrived: the stream could end at any block, its length is then
    // target(end of input), and the flush can only cut what it still holds.
    if (!ending) {
      count = min(count.toLong(), max(0L, floor(timeline.target(arrived.toDouble())).toLong() - emitted)).toInt()
    }
    if (count <= 0) return 0
    val samples = output.samples
    val base = output.written * channels
    for (channel in 0 until channels) {
      val plane = (channel * pendingCapacity) + pendingStart
      var sample = base + channel
      for (index in 0 until count) {
        samples[sample] = pending[plane + index]
        sample += channels
      }
    }
    output.written += count
    pendingStart += count
    emitted += count
    if (pendingStart == pendingEnd) {
      pendingStart = 0
      pendingEnd = 0
    }
    return count
  }

  private fun index(frame: Long): Int = (frame - historyStart).toInt()

  // Returns where a block of the given length goes, compacting the history first when it would not fit.
  private fun makeRoom(frames: Int): Int {
    if ((arrived - historyStart) + frames > capacity && compact() < frames) {
      throw IllegalStateException(
        "The tempo engine holds ${arrived - historyStart} frame(s) of input and cannot take $frames more: its " +
          "history was sized for $capacity. Its output was not read fast enough.",
      )
    }
    return (arrived - historyStart).toInt()
  }

  // The scratch of the segment search: the decimated reference and candidates, the energies, the scores of the
  // refined and of the whole range, and the correlation through the transform.
  private fun prepareSearch() {
    val span = (2 * tolerance) + (2 * hop) + 2
    decimated = FloatArray(span + (2 * hop) + 16)
    energies = DoubleArray(span + 1)
    scores = DoubleArray((2 * tolerance) + 3)
    wideScores = DoubleArray((2 * tolerance) + 2)
    products = FloatArray(scores.size)
    val fft = RealFft(max(RealFft.MIN_LENGTH, roundUpToPowerOf2((2 * hop) + (2 * tolerance) + 1)))
    correlation = fft
    correlationFrame = FloatArray(fft.length)
    referenceReal = FloatArray(fft.binCount)
    referenceImaginary = FloatArray(fft.binCount)
    candidateReal = FloatArray(fft.binCount)
    candidateImaginary = FloatArray(fft.binCount)
  }

  private fun run(): Boolean {
    var progressed = false
    while (step()) progressed = true
    timeline.trim(position)
    return progressed
  }

  // A position may lie up to half a frame before the stream and is then read from the silence the history holds
  // there: the frame is the floor, so the phase is never negative.
  private fun splitIndex(position: Double): Int {
    val scaled = (position * FractionalDelay.PHASES).toLong()
    var frame = scaled / FractionalDelay.PHASES
    if (scaled % FractionalDelay.PHASES < 0) frame--
    return index(frame)
  }

  private fun splitPhase(position: Double): Int {
    val scaled = (position * FractionalDelay.PHASES).toLong()
    var phase = scaled % FractionalDelay.PHASES
    if (phase < 0) phase += FractionalDelay.PHASES
    return phase.toInt()
  }

  private fun step(): Boolean {
    val tempo = timeline.tempoAt(position)
    val error = produced - timeline.target(position)
    if (tempo == 1.0) return neutralCopy(error)
    return segmentUnit(tempo)
  }

  private fun truncate() {
    if (!ending || produced <= target) return
    val excess = produced - target
    val dropped = min(excess, pendingCount.toLong()).toInt()
    pendingEnd -= dropped
    produced -= dropped
  }

  // Units.

  private fun advance(
    to: Double,
    frames: Int,
  ) {
    position = to
    produced += frames
  }

  private fun copy(frames: Int): Boolean {
    val count = min(min(frames, readable(position, arrived)), pendingRoom)
    if (count <= 0) return false
    writeCopy(position, count)
    advance(position + count, count)
    return true
  }

  // How many frames from the position up to the next change of tempo; Int.MAX_VALUE when there is none ahead.
  private fun framesToBreak(): Int {
    val next = timeline.nextFrame(position)
    return if (next == Double.POSITIVE_INFINITY) {
      Int.MAX_VALUE
    } else {
      min(Int.MAX_VALUE.toDouble(), max(1.0, ceil(next - position))).toInt()
    }
  }

  private fun neutralCopy(error: Double): Boolean {
    // At a tempo of exactly one the engine copies. When the schedule is off by a frame or more, it keeps that many
    // frames of input back, so the flush still has something to cut or to stretch the length right with.
    val hold = if (abs(error) < 0.5) 0 else ceil(abs(error)).toInt()
    val count = min(readable(position, arrived) - hold, framesToBreak())
    return count > 0 && copy(count)
  }

  private fun segmentUnit(tempo: Double): Boolean {
    val hop = hop
    // Where the unit should land so that the output after it is on schedule, kept near the nominal jump: a debt is
    // repaid over several units instead of by one long jump. Forwards the margin grows with the tempo, since a jump of
    // x frames repays only x / tempo of output.
    val jump = hop * (tempo - 1.0)
    var wanted = timeline.frame((produced + hop).toDouble()) - hop
    wanted = wanted.coerceIn(position + jump - hop, position + jump + (hop * tempo.coerceIn(1.0, 2.0)))
    val preferred = Math.rint(wanted).toLong()
    val low = max(preferred - tolerance, max(0L, historyStart + FractionalDelay.REACH_BEFORE + 1))
    val high = preferred + tolerance
    val reference = Math.rint(position).toLong()
    val reach = max(reference, max(high, low)) + (2L * hop) + FractionalDelay.REACH_AFTER + 2
    if (reach > arrived || pendingRoom < hop) return false
    // At the very start of a slowed-down stream the whole range can lie before the input: the unit copies instead.
    if (high < low) return copy(hop)
    val candidate = searchSegment(position, preferred, low, high)
    writeCrossfade(position, candidate, hop)
    advance(candidate + hop, hop)
    return true
  }

  private fun writeCopy(
    position: Double,
    frames: Int,
  ) {
    compactPending(frames)
    val index = splitIndex(position)
    val phase = splitPhase(position)
    for (channel in 0 until channels) {
      FractionalDelay.read(
        history,
        channel * capacity,
        index,
        phase,
        pending,
        (channel * pendingCapacity) + pendingEnd,
        frames,
      )
    }
    pendingEnd += frames
  }

  private fun writeCrossfade(
    from: Double,
    to: Double,
    frames: Int,
  ) {
    compactPending(frames)
    if (weightsLength != frames) {
      Crossfade.weights(weights, frames)
      weightsLength = frames
    }
    val fromIndex = splitIndex(from)
    val fromPhase = splitPhase(from)
    val toIndex = splitIndex(to)
    val toPhase = splitPhase(to)
    for (channel in 0 until channels) {
      val plane = channel * capacity
      var outgoing = history
      var outgoingOffset = plane + fromIndex
      if (fromPhase != 0) {
        FractionalDelay.read(history, plane, fromIndex, fromPhase, fadeOut, 0, frames)
        outgoing = fadeOut
        outgoingOffset = 0
      }
      var incoming = history
      var incomingOffset = plane + toIndex
      if (toPhase != 0) {
        FractionalDelay.read(history, plane, toIndex, toPhase, fadeIn, 0, frames)
        incoming = fadeIn
        incomingOffset = 0
      }
      Crossfade.mix(
        outgoing,
        outgoingOffset,
        incoming,
        incomingOffset,
        weights,
        pending,
        (channel * pendingCapacity) + pendingEnd,
        frames,
      )
    }
    pendingEnd += frames
  }

  // Search. Both windows are read from the sum of the channels, so every channel is cut at the same points and the
  // stereo image of a stationary source survives. A mono stream is its own analysis.

  private fun analysisPlane(): FloatArray = if (channels == 1) history else analysis

  // The products of every lag of the whole range at once: the correlation of the reference with the candidates through
  // the transform, conj(R) * C, in a length that holds both without wrapping. Where the windows do not overlap at all,
  // the direct sums are exact zeros and the transform leaves noise instead; products within NOISE_SHARE of the
  // energies of both sides are taken as the zeros they are.
  private fun correlationProducts(
    analysis: FloatArray,
    reference: Int,
    candidates: Int,
    length: Int,
    count: Int,
  ) {
    val fft = correlation!!
    val frame = correlationFrame
    System.arraycopy(analysis, reference, frame, 0, length)
    frame.fill(0f, length, frame.size)
    fft.forward(frame, referenceReal, referenceImaginary)
    val span = count - 1 + length
    System.arraycopy(analysis, candidates, frame, 0, span)
    frame.fill(0f, span, frame.size)
    fft.forward(frame, candidateReal, candidateImaginary)
    SimilarityKernels.correlate(referenceReal, referenceImaginary, candidateReal, candidateImaginary, fft.binCount)
    fft.inverse(candidateReal, candidateImaginary, frame)
    var referenceEnergy = 0.0
    for (index in 0 until length) {
      val sample = analysis[reference + index].toDouble()
      referenceEnergy += sample * sample
    }
    var spanEnergy = 0.0
    for (index in 0 until span) {
      val sample = analysis[candidates + index].toDouble()
      spanEnergy += sample * sample
    }
    val noise = (NOISE_SHARE * sqrt(referenceEnergy * spanEnergy)).toFloat()
    for (lag in 0 until count) {
      products[lag] = if (abs(frame[lag]) <= noise) 0f else frame[lag]
    }
  }

  // The products of the reference with every candidate lag, normalised by the energies of both windows.
  private fun scoreProducts(
    analysis: FloatArray,
    reference: Int,
    candidates: Int,
    length: Int,
    productsOffset: Int,
    scores: DoubleArray,
    count: Int,
  ) {
    val referenceEnergy = SearchKernels.sumSquares(analysis, reference, length)
    val span = count - 1 + length
    val energies = energies
    energies[0] = 0.0
    for (index in 0 until span) {
      val sample = analysis[candidates + index]
      energies[index + 1] = energies[index] + (sample * sample)
    }
    for (lag in 0 until count) {
      scores[lag] =
        SearchKernels.normalize(
          products[productsOffset + lag],
          referenceEnergy,
          energies[lag + length] - energies[lag],
        )
    }
  }

  private fun scoreSegments(
    analysis: FloatArray,
    reference: Int,
    candidates: Int,
    length: Int,
    scores: DoubleArray,
    count: Int,
  ) {
    SimilarityKernels.dots(analysis, reference, candidates, length, products, count)
    scoreProducts(analysis, reference, candidates, length, 0, scores, count)
  }

  // The start of the segment that best continues the natural progression of the one being faded out, among
  // [low, high], refined between lags and carried over the fraction the position has.
  private fun searchSegment(
    position: Double,
    preferred: Long,
    low: Long,
    high: Long,
  ): Double {
    val analysis = analysisPlane()
    val length = 2 * hop
    val reference = Math.rint(position).toLong()
    var searchLow = low
    var searchHigh = high
    val factor = decimation
    val margin = REFINE_STEPS.toLong() * factor
    // The coarse lags stay a refinement window away from both ends of the range: a tone offers a match every period,
    // and a coarse best at the edge whose exact lag lies just outside would settle the search on the edge itself.
    if (factor > 1 && high - low >= (2 * margin) + factor) {
      val coarseLow = low + margin
      val referenceLength = length / factor
      val coarseCount = ((high - margin - coarseLow) / factor).toInt() + 1
      val candidateLength = coarseCount - 1 + referenceLength
      SearchKernels.decimate(analysis, index(reference), decimated, 0, referenceLength, factor)
      SearchKernels.decimate(analysis, index(coarseLow), decimated, referenceLength, candidateLength, factor)
      scoreSegments(decimated, 0, referenceLength, referenceLength, scores, coarseCount)
      val found = coarseLow + (SearchKernels.pick(scores, coarseCount, (preferred - coarseLow) / factor).toLong() * factor)
      searchLow = found - margin
      searchHigh = found + margin
    }
    val count = (searchHigh - searchLow + 1).toInt()
    if (searchLow == low && searchHigh == high) {
      scoreSegments(analysis, index(reference), index(low), length, scores, count)
      val only = SearchKernels.pick(scores, count, preferred - low)
      return SearchKernels.quantize(
        (low + only).toDouble() + SearchKernels.parabola(scores, count, only) + (position - reference),
      )
    }
    // The refined range lies inside the whole one, where the same lags have the same products: they are taken once,
    // over the whole range, and each search normalises them by energies summed from its own start.
    val total = (high - low + 1).toInt()
    correlationProducts(analysis, index(reference), index(low), length, total)
    scoreProducts(analysis, index(reference), index(searchLow), length, (searchLow - low).toInt(), scores, count)
    var best = SearchKernels.pick(scores, count, preferred - searchLow)
    scoreProducts(analysis, index(reference), index(low), length, 0, wideScores, total)
    val wideBest = SearchKernels.pick(wideScores, total, preferred - low)
    var chosen = scores
    var chosenCount = count
    if (wideScores[wideBest] > scores[best] + WIDE_MARGIN) {
      chosen = wideScores
      chosenCount = total
      searchLow = low
      best = wideBest
    }
    return SearchKernels.quantize(
      (searchLow + best).toDouble() + SearchKernels.parabola(chosen, chosenCount, best) + (position - reference),
    )
  }

  companion object {
    const val MAXIMUM_TEMPO = 4.0
    const val MINIMUM_TEMPO = 0.25

    // A coarse search sums this many samples per step, then refines at the full rate.
    private const val DECIMATED_RATE = 4000

    // Half of the segment: the segment is 40 ms and the hop between two segments half of it.
    private const val HOP_SECONDS = 0.020

    // Products of the correlation through the transform below this share of the geometric mean of the energies of
    // the reference and of the candidates are its noise, not a correlation.
    private const val NOISE_SHARE = 1e-6

    // A coarse search looks this many decimation steps either side of its best lag at the full rate.
    private const val REFINE_STEPS = 4

    // Room in the output queue for what runs ahead of the schedule, which a unit overshoots by far less.
    private const val SCHEDULE_SLACK_SECONDS = 0.15

    // The best lag of the whole range is taken over the refined one only when its correlation is higher by this much.
    private const val WIDE_MARGIN = 0.25

    private const val LEAD = FractionalDelay.REACH_BEFORE + 1

    private fun checkedSize(size: Long): Int {
      require(size <= Int.MAX_VALUE - 8) { "The tempo engine would need a buffer of $size elements." }
      return size.toInt()
    }

    private fun roundUpToPowerOf2(value: Int): Int {
      val highest = Integer.highestOneBit(value)
      return if (highest == value) value else highest shl 1
    }

    private fun readable(
      position: Double,
      limit: Long,
    ): Int {
      val start = floor(position)
      val end = if (position == start) limit.toDouble() else (limit - FractionalDelay.REACH_AFTER).toDouble()
      return (end - start).coerceIn(0.0, Int.MAX_VALUE.toDouble()).toInt()
    }
  }
}
