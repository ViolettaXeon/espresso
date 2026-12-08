package app.espresso.mixer

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sqrt

internal const val MIX_SAMPLE_RATE = 44_100
internal const val MIX_GAIN = .47f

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

internal fun MixEffect.tailSeconds(beat: Double): Double =
    if (isReverb) 1.22 else tapCount * echoBeats * beat

internal object DesktopMixRenderer {
    // Port of src/Empalme.Audio/MixRenderer.cs and TimeStretch.cs, at the desktop sample rate.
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
        val loop = (minOf(duration, settings.advanced.loopBeats * beat) * MIX_SAMPLE_RATE).roundFrame()
        val repeatsA = loop in 1 until overlap
        val seam = minOf((.006 * MIX_SAMPLE_RATE).toInt(), loop / 8)
        val warpedA = stretch(a, startA, speedA, if (repeatsA) loop + seam else overlap, checkActive)
        val warpedB = stretch(b, startB, speedB, overlap, checkActive)
        val returnFrames = minOf(MIX_SAMPLE_RATE / 100, overlap / 4)
        val endB = startB + overlap * speedB
        val output = FloatArray(frames * 2)
        val effect = settings.effect
        val send = if (effect != MixEffect.None && overlap > 0) FloatArray(output.size) else null
        val exchangeBass = settings.eq != MixEq.None && settings.eq != MixEq.Custom
        val shape = DeckShape(exchangeBass)
        var bassA = 1.0
        var bassB = if (overlap > 0) settings.bassGain(true, 0.0) else 1.0
        val random = DesktopRandom(42)

        for (frame in 0 until frames) {
            if (frame and 2047 == 0) checkActive()
            val elapsed = frame - lead
            val relative = elapsed.toDouble() / MIX_SAMPLE_RATE
            val inMix = elapsed in 0 until overlap
            val x = (elapsed.toDouble() / overlap.coerceAtLeast(1)).coerceIn(0.0, 1.0)
            val loopFrame = if (repeatsA && inMix) elapsed % loop else elapsed
            val remaining = overlap - elapsed
            val posB = if (remaining <= 0) endB - remaining else startB + elapsed * speedB
            val dryEffectGain = if (inMix) effect.outgoingDryGain(relative, duration) else 1.0
            val volumeA = if (inMix) settings.volumeGain(false, x, bpm, overlapMs) *
                dryEffectGain else if (elapsed < 0) 1.0 else 0.0
            val volumeB = if (inMix) settings.volumeGain(true, x, bpm, overlapMs) else if (elapsed < 0) 0.0 else 1.0
            val filterA = if (inMix) settings.filterAmount(false, x) else 0.0
            val filterB = if (elapsed < overlap) settings.filterAmount(true, x) else 0.0
            val poleA = filterPole(filterA)
            val poleB = filterPole(filterB)
            bassA += .016 * ((if (inMix) settings.bassGain(false, x) else 1.0) - bassA)
            bassB += .016 * ((if (elapsed < overlap) settings.bassGain(true, x) else 1.0) - bassB)
            val midA = if (inMix) settings.midGain(false, x) else 1.0
            val midB = if (inMix) settings.midGain(true, x) else 1.0
            val trebleA = if (inMix) settings.trebleGain(false, x) else 1.0
            val trebleB = if (inMix) settings.trebleGain(true, x) else 1.0
            val effectSend = if (inMix) effect.send(x) else 0.0

            for (channel in 0..1) {
                var sampleA = if (inMix) readMix(a, startA, speedA, warpedA, loopFrame, channel)
                    else a.read(startA + elapsed, channel)
                if (repeatsA && inMix && elapsed >= loop && loopFrame < seam) {
                    val previous = readMix(a, startA, speedA, warpedA, loopFrame + loop, channel)
                    sampleA = previous + (sampleA - previous) * loopFrame / seam
                }
                var sampleB = if (inMix && warpedB != null) warpedB[elapsed * 2 + channel].toDouble()
                    else b.read(posB, channel)
                if (warpedB != null && inMix && remaining <= returnFrames) {
                    val straight = b.read(endB - remaining, channel)
                    sampleB = straight + (sampleB - straight) * remaining / returnFrames
                }
                var dryA = shape.process(sampleA, channel, bassA, midA, trebleA, filterA, poleA)
                val dryB = shape.process(sampleB, channel + 2, bassB, midB, trebleB, filterB, poleB)
                if (inMix && settings.filter == MixFilter.NoiseOut)
                    dryA += (random.nextDouble() * 2 - 1) * .075 * x * x

                val index = frame * 2 + channel
                // Feed the delay/reverb from the fader so a fading deck cannot
                // reappear at full level through its wet signal. Cut effects
                // still capture the last audible samples and let their tail ring.
                send?.set(index, (dryA * volumeA * effectSend).toFloat())
                output[index] = (dryA * volumeA + dryB * volumeB).toFloat()
            }
        }

        if (send != null) {
            if (effect.isReverb) {
                val reflections = DesktopRandom(81)
                repeat(48) { tap ->
                    val delay = .018 + (1.22 - .018) * (tap + reflections.nextDouble()) / 48
                    val gain = .095 * exp(-5 * delay) * if (reflections.nextDouble() < .5) -1 else 1
                    addTap(output, send, delay, gain, tap % 2 != 0, checkActive)
                }
            } else {
                for (tap in 1..effect.tapCount) {
                    addTap(output, send, effect.echoBeats * beat * tap,
                        .3 * .5.pow(tap - 1), tap % 2 == 0, checkActive)
                }
            }
        }
        for (frame in 0 until frames) {
            if (frame and 2047 == 0) checkActive()
            val edge = if (audition) (minOf(frame, frames - frame - 1) / 220f).coerceAtMost(1f) else 1f
            val left = frame * 2
            val gain = MIX_GAIN * edge
            output[left] = (output[left] * gain).coerceIn(-1f, 1f)
            output[left + 1] = (output[left + 1] * gain).coerceIn(-1f, 1f)
        }
        return output
    }

    private fun readMix(track: MixPcm, start: Double, speed: Double, warped: FloatArray?, frame: Int, channel: Int) =
        warped?.get(frame * 2 + channel)?.toDouble() ?: track.read(start + frame * speed, channel)

    private fun filterPole(amount: Double): Double {
        if (amount == 0.0) return 1.0
        val frequency = if (amount > 0) 18_000 * (240.0 / 18_000).pow(amount) else 25 * 100.0.pow(-amount)
        return 1 - exp(-2 * Math.PI * frequency / MIX_SAMPLE_RATE)
    }

    private class DeckShape(exchangeBass: Boolean) {
        private val crossover = if (exchangeBass) BassCrossover() else null
        private val low = DoubleArray(4)
        private val mid = DoubleArray(4)
        private val filter1 = DoubleArray(4)
        private val filter2 = DoubleArray(4)

        fun process(sample: Double, index: Int, bass: Double, mids: Double, treble: Double, filter: Double, pole: Double): Double {
            val bassBand = if (crossover != null) sample - crossover.removeBass(sample, index) else {
                low[index] += .01695 * (sample - low[index])
                low[index]
            }
            mid[index] += .2264 * (sample - mid[index])
            val eq = bassBand * bass + (mid[index] - bassBand) * mids + (sample - mid[index]) * treble
            if (filter == 0.0) {
                filter1[index] = eq
                filter2[index] = eq
                return eq
            }
            filter1[index] += pole * (eq - filter1[index])
            val first = if (filter > 0) filter1[index] else eq - filter1[index]
            filter2[index] += pole * (first - filter2[index])
            val wet = if (filter > 0) filter2[index] else first - filter2[index]
            return eq + (wet - eq) * minOf(1.0, abs(filter) * 12)
        }
    }

    // A sixth-order Butterworth high-pass matches the deep kick attenuation measured
    // before the bass exchange in the mix reference. Its complement keeps unity EQ transparent.
    private class BassCrossover {
        private val stages = arrayOf(.5176380902, .7071067812, 1.9318516526).map(::HighPass)

        fun removeBass(input: Double, channel: Int): Double {
            var sample = input
            for (stage in stages) sample = stage.process(sample, channel)
            return sample
        }

        private class HighPass(q: Double) {
            private val angle = 2 * Math.PI * 190 / MIX_SAMPLE_RATE
            private val cosine = kotlin.math.cos(angle)
            private val a0 = 1 + kotlin.math.sin(angle) / (2 * q)
            private val b0 = (1 + cosine) / (2 * a0)
            private val a1 = -2 * cosine / a0
            private val a2 = 2 / a0 - 1
            private val z1 = DoubleArray(4)
            private val z2 = DoubleArray(4)

            fun process(x: Double, channel: Int): Double {
                val y = b0 * x + z1[channel]
                z1[channel] = -2 * b0 * x - a1 * y + z2[channel]
                z2[channel] = b0 * x - a2 * y
                return y
            }
        }
    }

    private fun addTap(
        output: FloatArray, send: FloatArray, seconds: Double, gain: Double, swap: Boolean, checkActive: () -> Unit,
    ) {
        val delay = (seconds * MIX_SAMPLE_RATE).roundFrame() * 2
        val channel = if (swap) 1 else 0
        for (i in delay until output.size) {
            if (i and 4095 == 0) checkActive()
            val edge = ((output.size - i - 1) / 440.0).coerceAtMost(1.0)
            output[i] += (send[(i - delay) xor channel] * gain * edge).toFloat()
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
