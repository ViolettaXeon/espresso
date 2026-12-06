package app.espresso.mixer

import androidx.media3.exoplayer.source.MediaSource
import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

@OptIn(UnstableApi::class)
internal class TransitionAudioProcessor : BaseAudioProcessor() {
    @Volatile var treatment = AudioTreatment()
    @Volatile var previewAutomation: MixPreviewAutomation? = null
    private var engine: PcmTreatment? = null
    private var streamStartUs = 0L
    private var framesProcessed = 0L

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT)
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        return inputAudioFormat
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        streamStartUs = streamMetadata.positionOffsetUs.coerceAtLeast(0L)
        framesProcessed = 0L
        engine = if (inputAudioFormat == AudioProcessor.AudioFormat.NOT_SET) null
        else PcmTreatment(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
    }

    override fun onReset() { engine = null }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val processor = checkNotNull(engine)
        val automation = previewAutomation
        val output = replaceOutputBuffer(inputBuffer.remaining()).order(ByteOrder.nativeOrder())
        inputBuffer.order(ByteOrder.nativeOrder())
        val channels = inputAudioFormat.channelCount
        val sampleRate = inputAudioFormat.sampleRate
        val automationInterval = (sampleRate / 200).coerceAtLeast(1)
        val floatPcm = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        if (automation == null) processor.setTreatment(treatment)
        while (inputBuffer.hasRemaining()) {
            if (automation != null && framesProcessed % automationInterval == 0L) {
                val positionMs = streamStartUs / 1000.0 + framesProcessed * 1000.0 / sampleRate
                processor.setTreatment(automation.at(positionMs))
            }
            for (channel in 0 until channels) {
                val sample = if (floatPcm) inputBuffer.float else inputBuffer.short / 32768f
                val processed = processor.process(sample, channel)
                if (floatPcm) output.putFloat(processed)
                else output.putShort((processed * 32768f).roundToInt().coerceIn(-32768, 32767).toShort())
            }
            framesProcessed++
        }
        output.flip()
    }
}

@OptIn(UnstableApi::class)
internal fun transitionPlayer(context: Context, processor: AudioProcessor, source: MediaSource.Factory? = null): ExoPlayer {
    val renderers = object : DefaultRenderersFactory(context) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean,
            enableAudioOutputPlaybackParams: Boolean): AudioSink =
            DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(false)
                .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                .setAudioProcessors(arrayOf(processor))
                .build()
    }
    return ExoPlayer.Builder(context, renderers).apply {
        if (source != null) setMediaSourceFactory(source)
    }.build()
}
