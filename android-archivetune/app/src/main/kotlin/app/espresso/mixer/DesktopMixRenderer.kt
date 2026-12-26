package app.espresso.mixer

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sqrt
import kotlin.math.tanh

internal const val MIX_SAMPLE_RATE = 44_100
internal const val MIX_GAIN = .78f
internal const val MIX_HANDOFF_MS = 100L

private fun Double.roundFrame(): Int = round(this).toInt()

internal data class MixPcm(val firstFrame: Int, val stereo: FloatArray) {
    val endFrame get() = firstFrame + stereo.size / 2

    fun read(frame: Double, channel: Int): Double {
        if (frame < firstFrame || frame >= endFrame) return 0.0
        val index = frame.toInt()
        val a = sample(index, channel)
        val b = if (index + 1 < endFrame) sample(index + 1, channel) else a
        return a + (b - a) * (frame - index)
    }

    fun sample(frame: Int, channel: Int): Float = stereo[(frame - firstFrame) * 2 + channel]
}

internal data class DesktopMixWindow(
    val startA: Long,
    val startB: Long,
    val overlap: Long,
    val lead: Long,
    val tail: Long,
    val speedA: Double,
    val speedB: Double,
) {
    val endB: Long get() = startB + kotlin.math.round(overlap.toDouble() * speedB).toLong() + tail
}

internal fun MixSettings.tailSeconds(beat: Double): Double =
    if (effect.isReverb) reverbSeconds else tapCount * effect.echoBeats * beat

internal object DesktopMixRenderer {
    private val bassSmooth = 1 - exp(-1 / (.002 * MIX_SAMPLE_RATE))
    private val volumeSmooth = 1 - exp(-1 / (.012 * MIX_SAMPLE_RATE))
    fun render(
        a: MixPcm,
        b: MixPcm,
        settings: MixSettings,
        bpm: Int?,
        window: DesktopMixWindow,
        audition: Boolean,
        checkActive: () -> Unit,
    ): FloatArray {
        val (startAMs, startBMs, overlapMs, leadMs, tailMs, speedA, speedB) = window
        val startA = startAMs * MIX_SAMPLE_RATE / 1000.0
        val startB = startBMs * MIX_SAMPLE_RATE / 1000.0
        val lead = (leadMs * MIX_SAMPLE_RATE / 1000.0).roundFrame()
        val overlap = (overlapMs * MIX_SAMPLE_RATE / 1000.0).roundFrame()
        val frames = lead + overlap + (tailMs * MIX_SAMPLE_RATE / 1000.0).roundFrame()
        val duration = overlap.toDouble() / MIX_SAMPLE_RATE
        val beat = 60.0 / settings.mixTempo(bpm)
        val period = minOf(duration, settings.advanced.loopBeats * beat) * MIX_SAMPLE_RATE
        val loop = period.roundFrame()
        val repeatsA = loop in 1 until overlap
        val seam = minOf((.006 * MIX_SAMPLE_RATE).toInt(), loop / 8)
        // A short pickup stays outside the loop so that the repeated attack is not faded.
        val pickup = if (repeatsA) pickupFrames(a, startA, speedA, loop) else 0
        val warpedA = stretch(a, startA, speedA, if (repeatsA) loop + pickup + 1 else overlap, checkActive)
        var loopStart = 0
        var cycle = 1
        var nextLoop = loop + pickup
        val swap = if (settings.syncTempo && duration >= 2 * beat)
            (round(duration / (2 * beat)) * beat).coerceIn(beat, duration - beat) else duration / 2
        val central = settings.eq == MixEq.BassSwap || settings.eq == MixEq.ThreeBands
        val balance = if (settings.matchLevels && (settings.curve == MixCurve.Overlap || settings.curve == MixCurve.Smooth)) {
            val left = level(a, startA, (if (repeatsA) period else overlap.toDouble()) * speedA)
            val right = level(b, startB, overlap * speedB)
            if (minOf(left, right) < .005) 0.0 else (.5 * kotlin.math.ln(right / left)).coerceIn(-.345, .345)
        } else 0.0
        val sendLow = DoubleArray(2)
        val loopLow = DoubleArray(2)
        val loopPole = 1 - exp(-2 * Math.PI * 320 / MIX_SAMPLE_RATE)
        val sendPole = 1 - exp(-2 * Math.PI * 175 / MIX_SAMPLE_RATE)
        val warpedB = stretch(b, startB, speedB, overlap, checkActive)
        val returnFrames = minOf(MIX_SAMPLE_RATE / 100, overlap / 4)
        val release = if (settings.curve == MixCurve.Overlap) minOf(.12, beat / 5) else .005
        val outgoingFadeFrames = minOf((release * MIX_SAMPLE_RATE).roundFrame(), overlap / 4).coerceAtLeast(1)
        val endB = startB + overlap * speedB
        val output = FloatArray(frames * 2)
        val effect = settings.effect
        val send = if (effect != MixEffect.None && overlap > 0) FloatArray(output.size) else null
        val shape = DeckShape(settings.eq)
        val handoffFrames = (MIX_HANDOFF_MS * MIX_SAMPLE_RATE / 1000).toInt()
        val returnLength = minOf(handoffFrames, frames - lead - overlap)
        var bassA = 1.0
        var bassB = if (overlap > 0) settings.bassGain(true, 0.0) else 1.0
        var volumeA = if (lead > 0 || overlap == 0) 1.0 else settings.volumeGain(false, 0.0, bpm, overlapMs)
        var volumeB = when {
            overlap == 0 -> 1.0
            lead > 0 -> 0.0
            else -> settings.volumeGain(true, 0.0, bpm, overlapMs)
        }
        val random = DesktopRandom(42)

        for (frame in 0 until frames) {
            if (frame and 2047 == 0) checkActive()
            val elapsed = frame - lead
            val relative = elapsed.toDouble() / MIX_SAMPLE_RATE
            val inMix = elapsed in 0 until overlap
            val x = (elapsed.toDouble() / overlap.coerceAtLeast(1)).coerceIn(0.0, 1.0)
            if (repeatsA && inMix && elapsed == nextLoop) {
                loopStart = nextLoop - pickup
                cycle++
                nextLoop = pickup + (cycle * period).roundFrame()
            }
            val loopFrame = elapsed - loopStart
            val remaining = overlap - elapsed
            val posB = if (remaining <= 0) endB - remaining else startB + elapsed * speedB
            val dryEffectGain = if (inMix) effect.outgoingDryGain(relative, duration) else 1.0
            val targetA = if (inMix) settings.volumeGain(false, x, bpm, overlapMs) *
                dryEffectGain else if (elapsed < 0) 1.0 else 0.0
            val targetB = if (inMix) settings.volumeGain(true, x, bpm, overlapMs) else if (elapsed < 0) 0.0 else 1.0
            if (overlap > 0) {
                volumeA += volumeSmooth * (targetA - volumeA)
                volumeB += volumeSmooth * (targetB - volumeB)
            } else {
                volumeA = targetA
                volumeB = targetB
            }
            val filterA = if (inMix) settings.filterAmount(false, x) else 0.0
            val filterB = if (elapsed < overlap) settings.filterAmount(true, x) else 0.0
            val poleA = filterPole(filterA)
            val poleB = filterPole(filterB)
            val bassPhase = when {
                central -> if (relative >= swap - .006) 1.0 else 0.0
                settings.eq == MixEq.BassEnd -> if (remaining <= .006 * MIX_SAMPLE_RATE) 1.0 else 0.0
                else -> x
            }
            var gainA = if (inMix) settings.bassGain(false, bassPhase) else 1.0
            var gainB = if (elapsed < overlap) settings.bassGain(true, bassPhase) else 1.0
            if (central && inMix && settings.curve == MixCurve.Smooth) {
                gainA /= maxOf(.5, settings.volumeGain(false, x, bpm, overlapMs))
                gainB /= maxOf(.5, targetB)
            }
            bassA += bassSmooth * (gainA - bassA)
            bassB += bassSmooth * (gainB - bassB)
            val trim = if (inMix && balance != 0.0) exp(balance * kotlin.math.sin(Math.PI * x)) else 1.0
            // At most 1.2 dB of makeup, tapering back to unity at both edges.
            val makeup = if (trim == 1.0) 1.0 else maxOf(trim, 1 / trim).pow(.4)
            val midA = if (inMix) settings.midGain(false, x) else 1.0
            val midB = if (inMix) settings.midGain(true, x) else 1.0
            val trebleA = if (inMix) settings.trebleGain(false, x) else 1.0
            val trebleB = if (inMix) settings.trebleGain(true, x) else 1.0
            // Progressively thin the loop body while preserving the repeated attacks.
            val loopDepth = if (repeatsA && inMix) .7 * ((elapsed - pickup - period) /
                maxOf(1.0, overlap - pickup - period)).coerceIn(0.0, 1.0) else 0.0
            val effectSend = if (inMix) effect.send(relative, duration, beat) else 0.0
            // End the dry deck inside the selected window. The wet send can ring out.
            val outgoingEdge = if (remaining > outgoingFadeFrames) 1.0 else
                .5 - .5 * kotlin.math.cos(Math.PI * (remaining - 1).coerceAtLeast(0) / outgoingFadeFrames)
            val blend = handoffBlend(elapsed, lead, overlap, returnLength, audition)
            val mixLevel = 1.0 - (1.0 - MIX_GAIN) * blend

            for (channel in 0..1) {
                var sampleA = if (inMix) readMix(a, startA, speedA, warpedA, loopFrame, channel)
                    else if (elapsed < 0) a.read(startA + elapsed, channel) else 0.0
                if (repeatsA && inMix && nextLoop < overlap && nextLoop - elapsed <= seam) {
                    val distance = nextLoop - elapsed
                    val before = a.read(startA + (pickup - distance) * speedA, channel)
                    sampleA += (before - sampleA) * (.5 + .5 * kotlin.math.cos(Math.PI * distance / seam))
                }
                var sampleB = if (inMix && warpedB != null) warpedB[elapsed * 2 + channel].toDouble()
                    else b.read(posB, channel)
                if (warpedB != null && inMix && remaining <= returnFrames) {
                    val straight = b.read(endB - remaining, channel)
                    sampleB = straight + (sampleB - straight) * remaining / returnFrames
                }
                if (repeatsA) {
                    loopLow[channel] += loopPole * (sampleA - loopLow[channel])
                    sampleA -= loopDepth * loopLow[channel]
                }
                var dryA = shape.process(sampleA, channel, bassA, midA, trebleA, filterA, poleA)
                val dryB = shape.process(sampleB, channel + 2, bassB, midB, trebleB, filterB, poleB)
                if (inMix && settings.filter == MixFilter.NoiseOut)
                    dryA += (random.nextDouble() * 2 - 1) * .075 * x * x

                val index = frame * 2 + channel
                if (send != null) {
                    val signal = sampleA - sendLow[channel]
                    sendLow[channel] += sendPole * signal
                    send[index] = (signal * effectSend).toFloat()
                }
                output[index] = ((dryA * volumeA * outgoingEdge * trim + dryB * volumeB / trim) * mixLevel * makeup).toFloat()
            }
        }

        if (send != null) {
            if (effect.isReverb) {
                for (channel in 0..1) {
                    val room = MixRoom(MIX_SAMPLE_RATE, channel, settings.reverbSeconds)
                    for (index in channel until output.size step 2) {
                        if (index and 8190 == 0) checkActive()
                        val wet = room.process(.85f * send[index] + .15f * send[index xor 1])
                        output[index] += wet * settings.effectLevel * .01f * minOf(1f, (output.size - index) / 440f)
                    }
                }
            } else {
                for (tap in 1..settings.tapCount) {
                    addTap(output, send, effect.echoBeats * beat * tap,
                        settings.effectLevel * .01 * (settings.echoFeedback * .01).pow(tap - 1), tap, checkActive)
                }
            }
        }
        for (index in output.indices) {
            if (index and 4095 == 0) checkActive()
            val frame = index / 2
            val edge = if (audition) minOf(1.0, frame / 882.0, (frames - frame - 1) / 4410.0) else 1.0
            val sample = output[index].toDouble()
            val blend = handoffBlend(frame - lead, lead, overlap, returnLength, audition)
            val native = sample.coerceIn(-1.0, 1.0)
            val limited = native + (softLimit(sample) - native) * blend
            output[index] = (limited * edge).toFloat()
        }
        return output
    }

    // The Windows render has constant headroom. Android splices this clip into
    // native playback, so restore unity gradually at both splice points.
    private fun handoffBlend(elapsed: Int, lead: Int, overlap: Int, tail: Int, audition: Boolean): Double =
        when {
            audition || elapsed in 0 until overlap -> 1.0
            elapsed < 0 -> (elapsed + lead).toDouble() / lead.coerceAtLeast(1)
            tail <= 1 -> 0.0
            else -> (1.0 - (elapsed - overlap).toDouble() / (tail - 1)).coerceIn(0.0, 1.0)
        }

    private fun pickupFrames(track: MixPcm, start: Double, speed: Double, period: Int): Int {
        for (i in 0 until minOf(period / 4, (MIX_SAMPLE_RATE * .08).toInt())) {
            if (maxOf(abs(track.read(start + i, 0)), abs(track.read(start + i, 1))) > .035)
                return ((i - .003 * MIX_SAMPLE_RATE) / speed).roundFrame().coerceAtLeast(0)
        }
        return 0
    }

    private fun level(track: MixPcm, start: Double, length: Double): Double {
        val size = MIX_SAMPLE_RATE / 100
        val end = minOf(track.endFrame, (start + length).toInt())
        val levels = mutableListOf<Double>()
        for (frame in maxOf(start.toInt(), track.firstFrame)..(end - size) step size) {
            var power = 0.0
            for (i in frame until frame + size) for (channel in 0..1) {
                val value = track.sample(i, channel).toDouble()
                power += value * value
            }
            if (power > .001) levels += sqrt(power / (2 * size))
        }
        levels.sort()
        return if (levels.size < 5) 0.0 else levels[levels.size * 3 / 4]
    }

    private fun readMix(track: MixPcm, start: Double, speed: Double, warped: FloatArray?, frame: Int, channel: Int) =
        warped?.get(frame * 2 + channel)?.toDouble() ?: track.read(start + frame * speed, channel)

    private fun filterPole(amount: Double): Double {
        if (amount == 0.0) return 1.0
        val frequency = if (amount > 0) 18_000 * (150.0 / 18_000).pow(amount) else 25 * 100.0.pow(-amount)
        return 1 - exp(-2 * Math.PI * frequency / MIX_SAMPLE_RATE)
    }

    private fun softLimit(sample: Double): Double {
        val threshold = .88
        val magnitude = abs(sample)
        if (magnitude <= threshold) return sample
        val headroom = 1 - threshold
        return Math.copySign(threshold + headroom * tanh((magnitude - threshold) / headroom), sample)
    }

    private class BassHighPass {
        // A 230 Hz crossover also suppresses upper bass during a deck swap.
        private val omega = 2 * Math.PI * 230 / MIX_SAMPLE_RATE
        private val cosine = kotlin.math.cos(omega)
        private val scale = 1 / (1 + kotlin.math.sin(omega) / kotlin.math.sqrt(2.0))
        private val b0 = (1 + cosine) * .5 * scale
        private val a1 = -2 * cosine * scale
        private val a2 = 2 * scale - 1
        private val firstState = DoubleArray(2)
        private val secondState = DoubleArray(2)

        // Two Butterworth sections give a fourth-order high-pass at the crossover.
        fun process(sample: Double): Double = section(section(sample, firstState), secondState)

        private fun section(sample: Double, state: DoubleArray): Double {
            val output = b0 * sample + state[0]
            state[0] = -2 * b0 * sample - a1 * output + state[1]
            state[1] = b0 * sample - a2 * output
            return output
        }
    }

    private class DeckShape(eq: MixEq) {
        private val bassCut = when (eq) {
            MixEq.BassStart, MixEq.BassSwap, MixEq.BassEnd -> Array(4) { BassHighPass() }
            else -> null
        }
        private val bassPole = 1 - exp(-2 * Math.PI * 175 / MIX_SAMPLE_RATE)
        private val midPole = 1 - exp(-2 * Math.PI * 1_800 / MIX_SAMPLE_RATE)
        private val low1 = DoubleArray(4)
        private val low2 = DoubleArray(4)
        private val mid = DoubleArray(4)
        private val lp1 = DoubleArray(4)
        private val lp2 = DoubleArray(4)
        private val hp1 = DoubleArray(4)
        private val hp2 = DoubleArray(4)

        fun process(sample: Double, index: Int, bass: Double, mids: Double, treble: Double, filter: Double, pole: Double): Double {
            val eq = if (bassCut != null) {
                val high = bassCut[index].process(sample)
                mid[index] += midPole * (high - mid[index])
                (sample - high) * bass + mid[index] * mids + (high - mid[index]) * treble
            } else {
                low1[index] += bassPole * (sample - low1[index])
                val upper = sample - low1[index]
                low2[index] += bassPole * (upper - low2[index])
                val body = upper - low2[index]
                mid[index] += midPole * (body - mid[index])
                (sample - body) * bass + mid[index] * mids + (body - mid[index]) * treble
            }
            if (filter >= 0.0) {
                hp1[index] = eq
                hp2[index] = 0.0
                if (filter == 0.0) {
                    lp1[index] = eq
                    lp2[index] = eq
                    return eq
                }
                lp1[index] += pole * (eq - lp1[index])
                lp2[index] += pole * (lp1[index] - lp2[index])
                return eq + (lp2[index] - eq) * minOf(1.0, filter * 12)
            }
            lp1[index] = eq
            lp2[index] = eq
            hp1[index] += pole * (eq - hp1[index])
            val first = eq - hp1[index]
            hp2[index] += pole * (first - hp2[index])
            return eq + (first - hp2[index] - eq) * minOf(1.0, -filter * 12)
        }
    }

    private fun addTap(
        output: FloatArray, send: FloatArray, seconds: Double, gain: Double, tap: Int, checkActive: () -> Unit,
    ) {
        val delay = (seconds * MIX_SAMPLE_RATE).roundFrame() * 2
        val channel = if (tap % 2 == 0) 1 else 0
        val damping = minOf(.65, .14 * (tap - 1))
        val previous = DoubleArray(2)
        for (i in delay until output.size) {
            if (i and 4095 == 0) checkActive()
            val edge = ((output.size - i - 1) / 440.0).coerceAtMost(1.0)
            val sample = send[(i - delay) xor channel]
            previous[i and 1] += (1 - damping) * (sample - previous[i and 1])
            output[i] += (previous[i and 1] * gain * edge).toFloat()
        }
    }

    private const val HOP = MIX_SAMPLE_RATE / 50
    private const val RADIUS = HOP / 2

    private fun stretch(
        track: MixPcm, start: Double, rate: Double, frames: Int, checkActive: () -> Unit,
    ): FloatArray? {
        if (frames <= 0 || abs(rate - 1) <= .0001) return null
        val output = FloatArray(frames * 2)
        val source = start.roundFrame()
        val first = minOf(frames, HOP * 2, (track.endFrame - source).coerceAtLeast(0))
        val offset = (source - track.firstFrame) * 2
        if (first > 0) track.stereo.copyInto(output, 0, offset, offset + first * 2)

        for (target in HOP until frames step HOP) {
            checkActive()
            val expected = source + (target * rate).roundFrame()
            if (expected >= track.endFrame) break
            val overlap = minOf(HOP, frames - target)
            val minimum = maxOf(source, expected - RADIUS)
            val maximum = minOf(track.endFrame - 1, expected + RADIUS)
            var selected = expected
            var best = score(track, output, target, expected, expected, overlap)
            for (candidate in minimum..maximum step 8) {
                val score = score(track, output, target, candidate, expected, overlap)
                if (score > best) {
                    best = score
                    selected = candidate
                }
            }
            for (candidate in maxOf(minimum, selected - 7)..minOf(maximum, selected + 7)) {
                val score = score(track, output, target, candidate, expected, overlap)
                if (score > best) {
                    best = score
                    selected = candidate
                }
            }
            val available = minOf(HOP * 2, frames - target, track.endFrame - selected)
            for (i in 0 until available) {
                val to = (target + i) * 2
                val blend = minOf(1f, i.toFloat() / HOP)
                output[to] += blend * (track.sample(selected + i, 0) - output[to])
                output[to + 1] += blend * (track.sample(selected + i, 1) - output[to + 1])
            }
        }
        return output
    }

    private fun score(track: MixPcm, output: FloatArray, target: Int, candidate: Int, expected: Int, overlap: Int): Double {
        var dot = 0.0
        var a = 0.0
        var b = 0.0
        for (i in 0 until minOf(overlap, track.endFrame - candidate) step 4) {
            val leftA = output[(target + i) * 2]
            val rightA = output[(target + i) * 2 + 1]
            val leftB = track.sample(candidate + i, 0)
            val rightB = track.sample(candidate + i, 1)
            dot += leftA * leftB + rightA * rightB
            a += leftA * leftA + rightA * rightA
            b += leftB * leftB + rightB * rightB
        }
        return dot / sqrt(maxOf(1e-12, a * b)) - .045 * abs(candidate - expected) / RADIUS
    }
}

// The seeded System.Random sequence used by the desktop renderer for noise and reverb.
private class DesktopRandom(seed: Int) {
    private val values = IntArray(56)
    private var next = 0
    private var peer = 21

    init {
        var previous = 161803398 - seed
        values[55] = previous
        var current = 1
        for (i in 1..54) {
            val index = 21 * i % 55
            values[index] = current
            current = previous - current
            if (current < 0) current += Int.MAX_VALUE
            previous = values[index]
        }
        repeat(4) {
            for (i in 1..55) {
                values[i] -= values[1 + (i + 30) % 55]
                if (values[i] < 0) values[i] += Int.MAX_VALUE
            }
        }
    }

    fun nextDouble(): Double {
        next = next % 55 + 1
        peer = peer % 55 + 1
        var result = values[next] - values[peer]
        if (result == Int.MAX_VALUE) result--
        if (result < 0) result += Int.MAX_VALUE
        values[next] = result
        return result.toDouble() / Int.MAX_VALUE
    }
}
