package app.espresso.mixer

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class AudioAnalysis(
    val bpm: Int?,
    val waveform: List<Float>,
    val bass: List<Float> = emptyList(),
    val treble: List<Float> = emptyList(),
    val startSeconds: Float = 0f,
    val windowSeconds: Float = 0f,
    val trackSeconds: Float? = null,
    val beatPhaseMs: Double? = null,
)

object TempoAnalysis {
    private const val envelopeRate = 100
    private const val tempoWindowSeconds = 45
    private const val waveformSize = 320

    suspend fun read(context: Context, uri: Uri, startSeconds: Int = 0, windowSeconds: Int = 45): AudioAnalysis =
        read(startSeconds, windowSeconds) { setDataSource(context, uri, null) }

    private suspend fun read(startSeconds: Int, windowSeconds: Int, configure: MediaExtractor.() -> Unit): AudioAnalysis {
        val extractor = MediaExtractor()
        try {
            extractor.configure()
            val index = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("No se encontró audio para analizar.")
            val format = extractor.getTrackFormat(index)
            val mime = requireNotNull(format.getString(MediaFormat.KEY_MIME))
            extractor.selectTrack(index)
            val startUs = startSeconds * 1_000_000L
            if (startUs > 0) {
                extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                if (extractor.sampleTime < 0 || extractor.sampleTime > startUs) {
                    extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                }
            }
            val decoder = MediaCodec.createDecoderByType(mime)
            try {
                decoder.configure(format, null, null, 0)
                decoder.start()
                val samples = decodeEnvelope(extractor, decoder, format, startUs, windowSeconds)
                val trackDuration = format.takeIf { it.containsKey(MediaFormat.KEY_DURATION) }
                    ?.getLong(MediaFormat.KEY_DURATION)?.takeIf { it > 0L }?.div(1_000_000f)
                return fromPlaybackEnvelope(
                    samples.full, startSeconds.toFloat(), trackDuration, samples.bass, samples.treble,
                )
            } finally {
                decoder.release()
            }
        } finally {
            extractor.release()
        }
    }

    private data class Bands(val full: List<Double>, val bass: List<Double>, val treble: List<Double>)

    private suspend fun decodeEnvelope(
        extractor: MediaExtractor,
        decoder: MediaCodec,
        source: MediaFormat,
        startUs: Long,
        windowSeconds: Int,
    ): Bands {
        var format = source
        var framesPerWindow = (format.getInteger(MediaFormat.KEY_SAMPLE_RATE) / envelopeRate).coerceAtLeast(1)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var encoding = AudioFormat.ENCODING_PCM_16BIT
        var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var lowPassAlpha = bandCoefficient(180, sampleRate)
        var highPassAlpha = bandCoefficient(1_800, sampleRate)
        val peaks = ArrayList<Double>(windowSeconds * envelopeRate)
        var frames = 0
        var power = 0.0
        var lowPower = 0.0
        var highPower = 0.0
        var lowState = 0.0
        var highState = 0.0
        val bassPeaks = ArrayList<Double>(windowSeconds * envelopeRate)
        val treblePeaks = ArrayList<Double>(windowSeconds * envelopeRate)
        var inputEnded = false
        val info = MediaCodec.BufferInfo()

        while (peaks.size < windowSeconds * envelopeRate) {
            currentCoroutineContext().ensureActive()
            if (!inputEnded) {
                val inputIndex = decoder.dequeueInputBuffer(5_000)
                if (inputIndex >= 0) {
                    val buffer = requireNotNull(decoder.getInputBuffer(inputIndex))
                    val count = extractor.readSampleData(buffer, 0)
                    val time = extractor.sampleTime
                    inputEnded = count < 0 || time >= startUs + windowSeconds * 1_000_000L
                    if (inputEnded) {
                        decoder.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    } else {
                        decoder.queueInputBuffer(inputIndex, 0, count, time, 0)
                        extractor.advance()
                    }
                }
            }

            when (val outputIndex = decoder.dequeueOutputBuffer(info, 5_000)) {
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    format = decoder.outputFormat
                    channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    framesPerWindow = (sampleRate / envelopeRate).coerceAtLeast(1)
                    lowPassAlpha = bandCoefficient(180, sampleRate)
                    highPassAlpha = bandCoefficient(1_800, sampleRate)
                    encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING))
                        format.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                    require(encoding == AudioFormat.ENCODING_PCM_16BIT || encoding == AudioFormat.ENCODING_PCM_FLOAT)
                }
                else -> if (outputIndex >= 0) {
                    val outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (info.size == 0) {
                        decoder.releaseOutputBuffer(outputIndex, false)
                        if (outputEnded) break
                        continue
                    }
                    val bytesPerSample = if (encoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
                    val pcm = requireNotNull(decoder.getOutputBuffer(outputIndex)).order(ByteOrder.nativeOrder())
                    pcm.limit(info.offset + info.size)
                    pcm.position(info.offset)
                    val frameBytes = channels * bytesPerSample
                    val leadingFrames = ((startUs - info.presentationTimeUs).coerceAtLeast(0L) *
                        sampleRate / 1_000_000L).coerceAtMost((pcm.remaining() / frameBytes).toLong())
                    pcm.position(pcm.position() + leadingFrames.toInt() * frameBytes)
                    while (pcm.remaining() >= frameBytes && peaks.size < windowSeconds * envelopeRate) {
                        var mono = 0.0
                        repeat(channels) {
                            val sample = if (bytesPerSample == 4) pcm.float.toDouble() else pcm.short / 32768.0
                            mono += sample
                            power += sample * sample
                        }
                        mono /= channels
                        lowState += lowPassAlpha * (mono - lowState)
                        highState += highPassAlpha * (mono - highState)
                        val treble = mono - highState
                        lowPower += lowState * lowState
                        highPower += treble * treble
                        if (++frames == framesPerWindow) {
                            peaks += sqrt(power / (frames * channels))
                            bassPeaks += sqrt(lowPower / frames)
                            treblePeaks += sqrt(highPower / frames)
                            power = 0.0
                            lowPower = 0.0
                            highPower = 0.0
                            frames = 0
                        }
                    }
                    decoder.releaseOutputBuffer(outputIndex, false)
                    if (outputEnded) break
                }
            }
        }
        return Bands(peaks, bassPeaks, treblePeaks)
    }

    internal fun fromPlaybackEnvelope(
        samples: List<Double>,
        start: Float,
        duration: Float?,
        bass: List<Double> = emptyList(),
        treble: List<Double> = emptyList(),
    ): AudioAnalysis {
        val scale = samples.maxOrNull() ?: 0.0
        val points = maxOf(waveformSize, samples.size / 5)
        val beat = estimateBeat(samples.take(tempoWindowSeconds * envelopeRate), start)
        return AudioAnalysis(
            bpm = beat?.first,
            waveform = waveform(samples, scale, points),
            bass = waveform(bass, scale, points),
            treble = waveform(treble, scale, points),
            startSeconds = start,
            windowSeconds = samples.size.toFloat() / envelopeRate,
            trackSeconds = duration,
            beatPhaseMs = beat?.second,
        )
    }

    private fun bandCoefficient(frequency: Int, sampleRate: Int): Double =
        1 - kotlin.math.exp(-2 * Math.PI * frequency / sampleRate)

    private fun waveform(envelope: List<Double>, scale: Double, points: Int = waveformSize): List<Float> {
        if (envelope.isEmpty() || scale < .0001) return emptyList()
        val count = minOf(points, envelope.size)
        return List(count) { index ->
            val from = index * envelope.size / count
            val until = (index + 1) * envelope.size / count
            ((envelope.subList(from, until).maxOrNull() ?: 0.0) / scale).toFloat().coerceIn(0f, 1f)
        }
    }

    private fun estimateBeat(envelope: List<Double>, start: Float): Pair<Int, Double>? {
        if (envelope.size < envelopeRate * 8 || (envelope.maxOrNull() ?: 0.0) < .0001) return null
        val onsets = DoubleArray(envelope.size) { index ->
            if (index < 4) 0.0 else (envelope[index] - envelope[index - 4]).coerceAtLeast(0.0)
        }
        val mean = onsets.average()
        for (index in onsets.indices) onsets[index] -= mean

        fun score(lag: Int): Double {
            var correlation = 0.0
            var left = 0.0
            var right = 0.0
            for (index in lag until onsets.size) {
                val a = onsets[index]
                val b = onsets[index - lag]
                correlation += a * b
                left += a * a
                right += b * b
            }
            return correlation / sqrt(left * right).coerceAtLeast(1e-10)
        }

        val lags = 33..100
        val best = lags.maxBy { lag -> score(lag) + .35 * score(lag * 2) }
        if (score(best) <= .12) return null
        val bpm = (60.0 * envelopeRate / best).roundToInt()
        val period = 60.0 * envelopeRate / (desktopGridTempo(bpm) ?: return null)
        var real = 0.0
        var imaginary = 0.0
        for (index in 1 until onsets.lastIndex) {
            val onset = onsets[index]
            if (onset <= 0 || onset < onsets[index - 1] || onset < onsets[index + 1]) continue
            val angle = 2 * Math.PI * (index + start * envelopeRate) / period
            real += onset * kotlin.math.cos(angle)
            imaginary += onset * kotlin.math.sin(angle)
        }
        val phase = kotlin.math.atan2(imaginary, real) * period / (2 * Math.PI)
        return bpm to (phase * 1000 / envelopeRate)
    }

    fun matchingSpeed(firstBpm: Int?, secondBpm: Int?): Double =
        desktopTempoRatio(firstBpm, secondBpm)
}
