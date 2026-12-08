package app.espresso.mixer

import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopMixRendererTest {
    @Test
    fun mutedOutgoingDeckCannotLeakThroughEchoOrReverb() {
        val samples = stereoTone(1000)
        for (effect in listOf(MixEffect.Echo, MixEffect.Reverb, MixEffect.ReverbMid)) {
            val output = DesktopMixRenderer.render(
                MixPcm(0, samples), MixPcm(0, FloatArray(samples.size)),
                MixSettings(curve = MixCurve.Custom, effect = effect,
                    advanced = AdvancedTransition(volume = MixEnvelopes(
                        Envelope(0f, 0f, 0f), Envelope(0f, 0f, 0f)))),
                120, window, audition = false,
            ) {}
            assertTrue("Muted deck leaked through $effect", output.all { it == 0f })
        }
    }

    @Test
    fun bassExchangeSuppressesTheIncomingKickUntilTheCenter() {
        val before = rms(renderTone(80, MixEq.BassSwap), .3, .45)
        val after = rms(renderTone(80, MixEq.BassSwap), 1.5, 1.75)
        assertTrue("Incoming bass leaked before the exchange: ${before / after}", before / after < .018)
        assertEquals(.5 * MIX_GAIN / sqrt(2.0), after, .0001)
    }

    @Test
    fun bassExchangeRetainsMidsBeforeTheHandoff() {
        val tone = renderTone(1000, MixEq.BassSwap)
        assertEquals(rms(tone, 1.5, 1.75), rms(tone, .3, .45), .0001)
    }

    @Test
    fun filteredOverlapLetsTheIncomingTrackRiseUnderTheOutgoingTrack() {
        val a = stereoTone(1000, 0)
        val b = stereoTone(1000, 1)
        val output = DesktopMixRenderer.render(
            MixPcm(0, a), MixPcm(0, b),
            MixSettings(curve = MixCurve.Overlap, filter = MixFilter.LowIncoming, eq = MixEq.BassSwap),
            120, window, audition = false,
        ) {}
        val outgoingLevel = .5 * MIX_GAIN / sqrt(2.0)
        val incoming = listOf(.1, .3, .5, .7, .93).map { rms(output, it, it + .04, 1) }

        assertEquals(outgoingLevel, rms(output, .25, .45, 0), .0001)
        assertTrue(incoming.zipWithNext().all { (earlier, later) -> earlier < later })
        assertTrue(incoming[1] < .08 * outgoingLevel)
        assertTrue(incoming[2] < .25 * outgoingLevel)
        assertTrue(incoming.last() > .95 * outgoingLevel)
        assertTrue(rms(output, 1.05, 1.15, 0) < .15 * outgoingLevel)
        assertTrue(rms(output, 1.85, 1.9, 0) < .02 * outgoingLevel)
    }

    @Test
    fun filteredOverlapOpensWhileTheIncomingTrackRisesTowardTheBassExchange() {
        val incoming = stereoTone(4000)
        val filtered = DesktopMixRenderer.render(
            MixPcm(0, FloatArray(incoming.size)), MixPcm(0, incoming),
            MixSettings(curve = MixCurve.Overlap, filter = MixFilter.LowIncoming, eq = MixEq.BassSwap),
            120, window, audition = false,
        ) {}
        val fullLevel = .5 * MIX_GAIN / sqrt(2.0)

        assertTrue(rms(filtered, .5, .55) < .06 * fullLevel)
        assertTrue(rms(filtered, .8, .85) in (.25 * fullLevel)..(.55 * fullLevel))
        assertEquals(fullLevel, rms(filtered, 1.05, 1.10), .0001)
    }

    @Test
    fun eightBarMixKeepsIncomingPercussionBelowTheOutgoingPhraseUntilTheHandoff() {
        val take = MixTrackTiming(210_000, 103)
        val (settings, bpm, actualWindow) = MixSettings(automatic = true).desktopPlan(take, take, audition = true)
        assertEquals(8, settings.advanced.bars)
        assertEquals(18_641L, actualWindow.overlap)
        val duration = actualWindow.overlap / 1000.0
        val frames = (duration * MIX_SAMPLE_RATE).toInt() + 1
        val a = FloatArray(frames * 2) { i -> if (i % 2 == 0) toneSample(4000, i / 2) else 0f }
        val b = FloatArray(frames * 2) { i -> if (i % 2 == 1) toneSample(4000, i / 2) else 0f }
        val result = DesktopMixRenderer.render(MixPcm(0, a), MixPcm(0, b), settings, bpm,
            actualWindow.copy(startA = 0, startB = 0, lead = 0, tail = 0), audition = false) {}
        val fullLevel = .5 * MIX_GAIN / sqrt(2.0)
        assertTrue(rms(result, duration * .34, duration * .36, 1) < .3 * fullLevel)
        assertEquals(fullLevel, rms(result, duration * .34, duration * .36, 0), .004)
        assertEquals(fullLevel, rms(result, duration * .52, duration * .54, 1), .0002)
        val beforeSwap = rms(result, duration * .46, duration * .468, 0)
        val afterSwap = rms(result, duration * .502, duration * .51, 0)
        assertTrue("The outgoing phrase should lead until the last beat", beforeSwap > .95 * fullLevel)
        assertTrue("The outgoing phrase should stay audible under the new lead", afterSwap in
            (.10 * fullLevel)..(.15 * fullLevel))
    }

    @Test
    fun firstIncomingKickHasReachedItsSteadyLevelAtTheExchange() {
        val incoming = stereoTone(80)
        val filtered = DesktopMixRenderer.render(
            MixPcm(0, FloatArray(incoming.size)), MixPcm(0, incoming),
            MixSettings(curve = MixCurve.Overlap, filter = MixFilter.LowIncoming, eq = MixEq.BassSwap),
            120, window, audition = false,
        ) {}
        val after = rms(filtered, 1.5, 1.75)
        assertTrue(rms(filtered, .85, .95) < .018 * after)
        assertEquals(after, rms(filtered, 1.05, 1.15), .0001)
    }

    @Test
    fun threeBandOverlapAlsoTransfersTheKickAtTheCenter() {
        val outgoing = stereoTone(80, 0)
        val incoming = stereoTone(80, 1)
        val output = DesktopMixRenderer.render(
            MixPcm(0, outgoing), MixPcm(0, incoming),
            MixSettings(curve = MixCurve.Overlap, filter = MixFilter.LowIncoming, eq = MixEq.ThreeBands),
            120, window, audition = false,
        ) {}
        val outgoingKick = rms(output, .85, .95, 0)
        assertTrue(rms(output, .85, .95, 1) < .04 * outgoingKick)
        assertTrue(rms(output, 1.05, 1.15, 0) < .04 * outgoingKick)
        assertEquals(outgoingKick, rms(output, 1.05, 1.15, 1), .004)
    }

    @Test
    fun filterSweepAndBassCutsFollowTheirIndependentTimings() {
        val lowBoth = MixSettings(curve = MixCurve.Overlap, filter = MixFilter.LowBoth)
        assertEquals(.5, lowBoth.filterAmount(true, .25), .0001)
        assertEquals(0.0, lowBoth.filterAmount(true, .5), .0001)
        assertEquals(.5, lowBoth.filterAmount(false, .75), .0001)

        val quick = MixSettings(eq = MixEq.BassFast)
        val long = MixSettings(eq = MixEq.BassLong)
        assertEquals(1.0, quick.bassGain(false, .25), 0.0)
        assertEquals(0.0, quick.bassGain(false, .75), 0.0)
        assertEquals(0.0, long.bassGain(false, .25), 0.0)
        assertEquals(0.0, long.bassGain(true, .75), 0.0)
        assertEquals(1.0, long.bassGain(true, .99), 0.0)
    }

    @Test
    fun oneBarModesCompleteTheirHandoffAfterTheFirstBar() {
        val fade = MixSettings(curve = MixCurve.BarFade)
        val overlap = MixSettings(curve = MixCurve.BarOverlap)
        assertEquals(.5, fade.volumeGain(true, .125, 120, 8000), 0.0)
        assertEquals(1.0, fade.volumeGain(true, .25, 120, 8000), 0.0)
        assertEquals(1.0, overlap.volumeGain(true, 0.0, 120, 8000), 0.0)
        assertEquals(1.0, overlap.volumeGain(false, .249, 120, 8000), 0.0)
        assertEquals(0.0, overlap.volumeGain(false, .25, 120, 8000), 0.0)
    }

    @Test
    fun cutEchoRampsInBeforeTheCutAndSharesTheDrySignalHeadroom() {
        val impulseFrame = MIX_SAMPLE_RATE * 5 / 4
        val echoFrame = impulseFrame + MIX_SAMPLE_RATE / 4
        val outgoing = FloatArray(MIX_SAMPLE_RATE * 4).apply { this[2 * impulseFrame] = .5f }
        val output = DesktopMixRenderer.render(
            MixPcm(0, outgoing), MixPcm(0, FloatArray(outgoing.size)),
            MixSettings(curve = MixCurve.CutFadeIn, effect = MixEffect.EchoHalfCut),
            120, window, audition = false,
        ) {}
        assertEquals(.5 * MIX_GAIN, output[2 * impulseFrame].toDouble(), .000001)
        assertEquals(.5 * MIX_GAIN * .25 * .3, output[2 * echoFrame].toDouble(), .000001)
    }

    private val window = DesktopMixWindow(0, 0, 2000, 0, 0, 1.0, 1.0)

    private fun stereoTone(frequency: Int, channel: Int? = null): FloatArray =
        FloatArray(MIX_SAMPLE_RATE * 4) { i ->
            if (channel != null && i % 2 != channel) 0f
            else toneSample(frequency, i / 2)
        }

    private fun toneSample(frequency: Int, frame: Int): Float =
        (.5 * sin(2 * PI * frequency * frame / MIX_SAMPLE_RATE)).toFloat()

    private fun renderTone(frequency: Int, eq: MixEq): FloatArray {
        val samples = stereoTone(frequency)
        val unity = Envelope(1f, 1f, 1f)
        return DesktopMixRenderer.render(
            MixPcm(0, FloatArray(samples.size)), MixPcm(0, samples),
            MixSettings(curve = MixCurve.Custom, eq = eq,
                advanced = AdvancedTransition(volume = MixEnvelopes(unity, unity))),
            120, window, audition = false,
        ) {}
    }

    private fun rms(samples: FloatArray, from: Double, to: Double, channel: Int? = null): Double {
        val start = (from * MIX_SAMPLE_RATE).toInt() * 2
        val end = (to * MIX_SAMPLE_RATE).toInt() * 2
        val indices = if (channel == null) (start until end) else (start + channel until end step 2)
        val power = indices.sumOf { samples[it].toDouble() * samples[it] }
        return sqrt(power / if (channel == null) (end - start) else (end - start) / 2)
    }
}
