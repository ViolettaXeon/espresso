package app.espresso.mixer

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.MediaSource
import kotlinx.coroutines.delay
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

@OptIn(UnstableApi::class)
internal suspend fun analyzePlaybackWaveform(
    context: Context,
    source: MediaSource.Factory,
    track: Track,
    startSeconds: Int,
    windowSeconds: Int,
): AudioAnalysis? {
    val capture = WaveformCapture(windowSeconds * 100)
    val player = transitionPlayer(context, capture, source)
    try {
        player.volume = 0f
        player.setTrackSelectionParameters(
            player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build(),
        )
        player.setMediaItem(track.toMixMediaItem(), startSeconds * 1000L)
        player.setPlaybackSpeed(6f)
        player.prepare()
        while (player.playbackState != Player.STATE_READY) {
            player.playerError?.let { throw it }
            if (player.playbackState == Player.STATE_ENDED) return null
            delay(20)
        }
        val actualStartMs = player.currentPosition
        val captureStartMs = maxOf(startSeconds * 1000L, actualStartMs)
        capture.start(captureStartMs - actualStartMs)
        player.play()
        while (!capture.complete && player.playbackState != Player.STATE_ENDED) {
            player.playerError?.let { throw it }
            delay(25)
        }
        val envelope = capture.snapshot()
        val duration = player.duration.takeIf { it > 0 }?.div(1000f)
        return envelope.takeIf { it.isNotEmpty() }?.let {
            TempoAnalysis.fromPlaybackEnvelope(it, captureStartMs / 1000f, duration)
        }
    } finally {
        player.release()
    }
}

@OptIn(UnstableApi::class)
private class WaveformCapture(private val envelopeSize: Int) : BaseAudioProcessor() {
    private val envelope = ArrayList<Double>(envelopeSize)
    private var skipMs = 0L
    private var frameIndex = 0L
    private var framesInPoint = 0
    private var power = 0.0

    val complete: Boolean @Synchronized get() = envelope.size >= envelopeSize

    @Synchronized
    fun start(skipMs: Long) {
        if (skipMs != this.skipMs) {
            this.skipMs = skipMs
            envelope.clear()
            framesInPoint = 0
            power = 0.0
        }
    }

    @Synchronized
    fun snapshot(): List<Double> = envelope.toList()

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT || inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT) {
            inputAudioFormat
        } else {
            AudioProcessor.AudioFormat.NOT_SET
        }

    @Synchronized
    override fun queueInput(inputBuffer: ByteBuffer) {
        val format = inputAudioFormat
        if (envelope.size < envelopeSize) {
            val pcm = inputBuffer.duplicate().order(ByteOrder.nativeOrder())
            val floatPcm = format.encoding == C.ENCODING_PCM_FLOAT
            val frameBytes = (if (floatPcm) 4 else 2) * format.channelCount
            val skipFrames = skipMs * format.sampleRate / 1000
            val framesPerPoint = (format.sampleRate / 100).coerceAtLeast(1)
            while (pcm.remaining() >= frameBytes && envelope.size < envelopeSize) {
                if (frameIndex++ < skipFrames) {
                    pcm.position(pcm.position() + frameBytes)
                    continue
                }
                repeat(format.channelCount) {
                    val value = if (floatPcm) pcm.float.toDouble() else pcm.short / 32768.0
                    power += value * value
                }
                if (++framesInPoint == framesPerPoint) {
                    envelope.add(sqrt(power / (framesInPoint * format.channelCount)))
                    power = 0.0
                    framesInPoint = 0
                }
            }
        }
        replaceOutputBuffer(inputBuffer.remaining()).apply {
            put(inputBuffer)
            flip()
        }
    }
}
