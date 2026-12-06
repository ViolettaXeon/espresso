package app.espresso.mixer

import android.content.Context
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.source.MediaSource
import kotlinx.coroutines.delay
import java.nio.ByteBuffer

@OptIn(UnstableApi::class)
internal suspend fun analyzePlaybackWaveform(
    context: Context,
    source: MediaSource.Factory,
    track: Track,
    startSeconds: Int,
    windowSeconds: Int,
    onProgress: ((AudioAnalysis) -> Unit)? = null,
): AudioAnalysis {
    val capture = WaveformCapture(startSeconds * 1_000_000L, windowSeconds * 100)
    val renderers = pcmCaptureRenderers(context, capture::add)
    val loadControl = pcmCaptureLoadControl()
    val player = ExoPlayer.Builder(context, renderers)
        .setMediaSourceFactory(source)
        .setLoadControl(loadControl)
        .build()
    try {
        player.volume = 0f
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        player.setMediaItem(track.toMixMediaItem(), startSeconds * 1000L)
        player.prepare()
        player.play()
        fun currentAnalysis(): AudioAnalysis {
            val envelope = capture.snapshot()
            val duration = player.duration.takeIf { it > 0 }?.div(1000f)
            return TempoAnalysis.fromPlaybackEnvelope(envelope.full, startSeconds.toFloat(), duration,
                envelope.bass, envelope.treble)
        }
        var lastReport = SystemClock.elapsedRealtime()
        var lastReportedSeconds = 0f
        while (!capture.complete && player.playbackState != Player.STATE_ENDED) {
            player.playerError?.let { throw it }
            val now = SystemClock.elapsedRealtime()
            val covered = capture.capturedSeconds
            val duration = player.duration
            if (duration > startSeconds * 1000L && covered > 0f &&
                (startSeconds + covered) * 1000 >= duration - 120) break
            if (onProgress != null && covered > lastReportedSeconds && now - lastReport >= 350) {
                currentAnalysis().takeIf { it.waveform.isNotEmpty() }?.let(onProgress)
                lastReportedSeconds = covered
                lastReport = now
            }
            delay(25)
        }
        return currentAnalysis().also { check(it.windowSeconds > 0f) { "WAVE_PCM_EMPTY" } }
    } finally {
        player.release()
    }
}

@OptIn(UnstableApi::class)
internal fun pcmCaptureLoadControl(): DefaultLoadControl =
    DefaultLoadControl.Builder().setBufferDurationsMs(500, 5_000, 100, 250).build()

@OptIn(UnstableApi::class)
internal fun pcmCaptureRenderers(
    context: Context,
    capture: (ByteBuffer, Int, Int, Boolean, Long) -> Unit,
): DefaultRenderersFactory = object : DefaultRenderersFactory(context) {
    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioOutputPlaybackParams: Boolean,
    ): AudioSink = PcmCaptureSink(
        DefaultAudioSink.Builder(context).setEnableAudioOutputPlaybackParameters(false).build(),
        capture,
    )
}.setEnableDecoderFallback(true)

@OptIn(UnstableApi::class)
private class PcmCaptureSink(
    sink: AudioSink,
    private val capture: (ByteBuffer, Int, Int, Boolean, Long) -> Unit,
) : ForwardingAudioSink(sink) {
    private var format: Format? = null
    private var streamOffsetUs = 0L
    private var positionUs = AudioSink.CURRENT_POSITION_NOT_SET

    override fun supportsFormat(format: Format): Boolean =
        format.sampleMimeType == MimeTypes.AUDIO_RAW && super.supportsFormat(format)

    override fun getFormatSupport(format: Format): Int =
        if (format.sampleMimeType == MimeTypes.AUDIO_RAW) super.getFormatSupport(format)
        else AudioSink.SINK_FORMAT_UNSUPPORTED

    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
        AudioOffloadSupport.DEFAULT_UNSUPPORTED

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        format = audioSinkConfig.format
    }

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        super.setOutputStreamOffsetUs(outputStreamOffsetUs)
        streamOffsetUs = outputStreamOffsetUs
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        format?.let { pcm ->
            if (pcm.pcmEncoding == C.ENCODING_PCM_16BIT || pcm.pcmEncoding == C.ENCODING_PCM_FLOAT) {
                capture(buffer, pcm.sampleRate, pcm.channelCount,
                    pcm.pcmEncoding == C.ENCODING_PCM_FLOAT, presentationTimeUs - streamOffsetUs)
                positionUs = presentationTimeUs
            }
        }
        buffer.position(buffer.limit())
        return true
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long = positionUs
    override fun hasPendingData(): Boolean = false
    override fun isEnded(): Boolean = true
    override fun playToEndOfStream() = Unit

    override fun flush() {
        positionUs = AudioSink.CURRENT_POSITION_NOT_SET
        super.flush()
    }
}
