package app.espresso.mixer

import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopMixRendererTest {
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

        assertEquals(outgoingLevel, rms(output, .25, .8, 0), .0001)
        assertTrue(incoming.zipWithNext().all { (earlier, later) -> earlier < later })
        assertTrue(incoming[1] < .08 * outgoingLevel)
        assertTrue(incoming[2] < .25 * outgoingLevel)
        assertTrue(incoming.last() > .95 * outgoingLevel)
        assertTrue(rms(output, 1.85, 1.9, 0) < .08 * outgoingLevel)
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

        assertTrue(rms(filtered, .5, .55) < .02 * fullLevel)
        assertTrue(rms(filtered, .8, .85) > .4 * fullLevel)
        assertEquals(fullLevel, rms(filtered, 1.05, 1.10), .0001)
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

    private val window = DesktopMixWindow(0, 0, 2000, 0, 0, 1.0, 1.0)

    private fun stereoTone(frequency: Int, channel: Int? = null): FloatArray =
        FloatArray(MIX_SAMPLE_RATE * 4) { i ->
            if (channel != null && i % 2 != channel) 0f
            else (.5 * sin(2 * PI * frequency * (i / 2) / MIX_SAMPLE_RATE)).toFloat()
        }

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
