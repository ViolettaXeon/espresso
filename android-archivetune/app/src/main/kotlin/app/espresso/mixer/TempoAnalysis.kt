package app.espresso.mixer

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaDataSource
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class AudioAnalysis(
    val bpm: Int?,
    val waveform: List<Float>,
    val bass: List<Float> = emptyList(),
    val treble: List<Float> = emptyList(),
    val startSeconds: Float = 0f,
    val windowSeconds: Float = 0f,
)

object TempoAnalysis {
    private const val envelopeRate = 100
    private const val maxSeconds = 45
    private const val waveformSize = 320

    suspend fun read(context: Context, uri: Uri, startSeconds: Int = 0): AudioAnalysis =
        read(startSeconds) { setDataSource(context, uri, null) }

    internal suspend fun read(source: MediaDataSource, startSeconds: Int): AudioAnalysis =
        read(startSeconds) { setDataSource(source) }

    private suspend fun read(startSeconds: Int, configure: MediaExtractor.() -> Unit): AudioAnalysis {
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
            if (startUs > 0) extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val decoder = MediaCodec.createDecoderByType(mime)
            try {
                decoder.configure(format, null, null, 0)
                decoder.start()
                val samples = decodeEnvelope(extractor, decoder, format, startUs)
                return analyze(samples.full).copy(
                    bass = waveform(samples.bass, samples.full.maxOrNull() ?: 0.0),
                    treble = waveform(samples.treble, samples.full.maxOrNull() ?: 0.0),
                    startSeconds = startSeconds.toFloat(),
                    windowSeconds = samples.full.size.toFloat() / envelopeRate,
                )
            } finally {
                decoder.release()
            }
        } finally {
            extractor.release()
        }
    }

    private data class Bands(val full: List<Double>, val bass: List<Double>, val treble: List<Double>)

    private suspend fun decodeEnvelope(extractor: MediaExtractor, decoder: MediaCodec, source: MediaFormat, startUs: Long): Bands {
        var format = source
        var framesPerWindow = (format.getInteger(MediaFormat.KEY_SAMPLE_RATE) / envelopeRate).coerceAtLeast(1)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var encoding = AudioFormat.ENCODING_PCM_16BIT
        val peaks = ArrayList<Double>(maxSeconds * envelopeRate)
        var frames = 0
        var power = 0.0
        var lowPower = 0.0
        var highPower = 0.0
        var lowState = 0.0
        var highState = 0.0
        val bassPeaks = ArrayList<Double>(maxSeconds * envelopeRate)
        val treblePeaks = ArrayList<Double>(maxSeconds * envelopeRate)
        var inputEnded = false
        val info = MediaCodec.BufferInfo()

        while (peaks.size < maxSeconds * envelopeRate) {
            currentCoroutineContext().ensureActive()
            if (!inputEnded) {
                val inputIndex = decoder.dequeueInputBuffer(5_000)
                if (inputIndex >= 0) {
                    val buffer = requireNotNull(decoder.getInputBuffer(inputIndex))
                    val count = extractor.readSampleData(buffer, 0)
                    val time = extractor.sampleTime
                    inputEnded = count < 0 || time >= startUs + maxSeconds * 1_000_000L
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
                    framesPerWindow = (format.getInteger(MediaFormat.KEY_SAMPLE_RATE) / envelopeRate).coerceAtLeast(1)
                    encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING))
                        format.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                    require(encoding == AudioFormat.ENCODING_PCM_16BIT || encoding == AudioFormat.ENCODING_PCM_FLOAT)
                }
                else -> if (outputIndex >= 0) {
                    val bytesPerSample = if (encoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
                    val pcm = requireNotNull(decoder.getOutputBuffer(outputIndex)).order(ByteOrder.nativeOrder())
                    pcm.limit(info.offset + info.size)
                    pcm.position(info.offset)
                    while (pcm.remaining() >= channels * bytesPerSample && peaks.size < maxSeconds * envelopeRate) {
                        repeat(channels) {
                            val sample = if (bytesPerSample == 4) pcm.float.toDouble() else pcm.short / 32768.0
                            power += sample * sample
                        }
                        if (++frames == framesPerWindow) {
                            peaks += sqrt(power / (frames * channels))
                            power = 0.0
                            frames = 0
                        }
                    }
                    decoder.releaseOutputBuffer(outputIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        }
        return Bands(peaks, bassPeaks, treblePeaks)
    }

    private fun waveform(envelope: List<Double>, scale: Double): List<Float> {
        if (envelope.isEmpty() || scale < .0001) return emptyList()
        val count = minOf(waveformSize, envelope.size)
        return List(count) { index ->
            val from = index * envelope.size / count
            val until = (index + 1) * envelope.size / count
            ((envelope.subList(from, until).maxOrNull() ?: 0.0) / scale).toFloat().coerceIn(0f, 1f)
        }
    }

    private fun analyze(envelope: List<Double>): AudioAnalysis {
        val maximum = envelope.maxOrNull() ?: 0.0
        if (maximum < .0001) return AudioAnalysis(null, emptyList())
        val waveform = waveform(envelope, maximum)
        if (envelope.size < envelopeRate * 8) return AudioAnalysis(null, waveform)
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
        val bpm = (60.0 * envelopeRate / best).roundToInt().takeIf { score(best) > .12 }
        return AudioAnalysis(bpm, waveform)
    }

    fun matchingSpeed(firstBpm: Int?, secondBpm: Int?): Float {
        if (firstBpm == null || secondBpm == null) return 1f
        val ratio = listOf(.5, 1.0, 2.0).map { firstBpm / (secondBpm * it) }.minBy { abs(1 - it) }
        return ratio.takeIf { it in .85..1.15 }?.toFloat() ?: 1f
    }
}
