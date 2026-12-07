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

    private fun renderTone(frequency: Int, eq: MixEq): FloatArray {
        val samples = FloatArray(MIX_SAMPLE_RATE * 4) { i ->
            (.5 * sin(2 * PI * frequency * (i / 2) / MIX_SAMPLE_RATE)).toFloat()
        }
        val window = DesktopMixWindow(0, 0, 2000, 0, 0, 1.0, 1.0)
        return DesktopMixRenderer.render(
            MixPcm(0, FloatArray(samples.size)), MixPcm(0, samples),
            MixSettings(curve = MixCurve.Overlap, eq = eq), 120, window, audition = false,
        ) {}
    }

    private fun rms(samples: FloatArray, from: Double, to: Double): Double {
        val start = (from * MIX_SAMPLE_RATE).toInt() * 2
        val end = (to * MIX_SAMPLE_RATE).toInt() * 2
        return sqrt((start until end).sumOf { samples[it].toDouble() * samples[it] } / (end - start))
    }
}
