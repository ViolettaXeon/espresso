package app.espresso.mixer

import kotlin.math.ceil

internal data class WaveformWindow(val start: Int, val length: Int) {
    companion object {
        fun around(cue: Float, duration: Float): WaveformWindow {
            val start = ((cue - 6f).toInt().coerceAtLeast(0) / 8) * 8
            val desiredLength = (cue + duration + 7f - start).coerceAtLeast(16f)
            return WaveformWindow(start, ceil(desiredLength / 8f).toInt() * 8)
        }
    }
}

internal fun AudioAnalysis.coversWaveform(start: Float, end: Float): Boolean {
    val neededEnd = minOf(end, trackSeconds ?: end)
    val coveredEnd = startSeconds + windowSeconds
    return waveform.isNotEmpty() && startSeconds <= start + .1f &&
        start < coveredEnd && coveredEnd + .35f >= neededEnd
}
