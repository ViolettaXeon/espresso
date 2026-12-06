package app.espresso.mixer

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.common.util.UnstableApi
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
): AudioAnalysis {
    val capture = WaveformCapture(startSeconds * 1_000_000L, windowSeconds * 100)
    val renderers = object : DefaultRenderersFactory(context) {
        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioOutputPlaybackParams: Boolean,
        ): AudioSink = WaveformSink(
            DefaultAudioSink.Builder(context).setEnableAudioOutputPlaybackParameters(false).build(),
            capture,
        )
    }.setEnableDecoderFallback(true)
    val player = ExoPlayer.Builder(context, renderers).setMediaSourceFactory(source).build()
    try {
        player.volume = 0f
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        player.setMediaItem(track.toMixMediaItem(), startSeconds * 1000L)
        player.setPlaybackSpeed(4f)
        player.prepare()
        player.play()
        while (!capture.complete && player.playbackState != Player.STATE_ENDED) {
            player.playerError?.let { throw it }
            delay(25)
        }
        val envelope = capture.snapshot()
        check(envelope.full.isNotEmpty()) { "WAVE_PCM_EMPTY" }
        val duration = player.duration.takeIf { it > 0 }?.div(1000f)
        return TempoAnalysis.fromPlaybackEnvelope(envelope.full, startSeconds.toFloat(), duration, envelope.bass, envelope.treble)
    } finally {
        player.release()
    }
}

@OptIn(UnstableApi::class)
private class WaveformSink(sink: AudioSink, private val capture: WaveformCapture) : ForwardingAudioSink(sink) {
    private var format: Format? = null
    private var streamOffsetUs = 0L
    private var bufferInProgress: ByteBuffer? = null

    override fun supportsFormat(format: Format): Boolean =
        format.sampleMimeType == MimeTypes.AUDIO_RAW && super.supportsFormat(format)

    override fun getFormatSupport(format: Format): Int =
        if (format.sampleMimeType == MimeTypes.AUDIO_RAW) super.getFormatSupport(format)
        else AudioSink.SINK_FORMAT_UNSUPPORTED

    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
        AudioOffloadSupport.DEFAULT_UNSUPPORTED

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        super.configure(audioSinkConfig)
        format = audioSinkConfig.format
    }

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        super.setOutputStreamOffsetUs(outputStreamOffsetUs)
        streamOffsetUs = outputStreamOffsetUs
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (buffer !== bufferInProgress) {
            bufferInProgress = buffer
            format?.let { pcm ->
                if (pcm.pcmEncoding == C.ENCODING_PCM_16BIT || pcm.pcmEncoding == C.ENCODING_PCM_FLOAT) {
                    capture.add(buffer, pcm.sampleRate, pcm.channelCount,
                        pcm.pcmEncoding == C.ENCODING_PCM_FLOAT, presentationTimeUs - streamOffsetUs)
                }
            }
        }
        return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount).also { consumed ->
            if (consumed) bufferInProgress = null
        }
    }

    override fun flush() {
        bufferInProgress = null
        super.flush()
    }
}
