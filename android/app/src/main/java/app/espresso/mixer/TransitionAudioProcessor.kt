package app.espresso.mixer

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

@OptIn(UnstableApi::class)
internal class TransitionAudioProcessor : BaseAudioProcessor() {
    @Volatile var window: MixWindow? = null
    var presentationUs = 0L
    private val pendingTail = java.util.concurrent.atomic.AtomicReference<Reflections?>()

    fun continueEffectsFrom(previous: TransitionAudioProcessor) {
        pendingTail.set(synchronized(previous) { previous.engine?.detach() })
    }

    fun clearMix() {
        window = null
        pendingTail.set(null)
    }
    private var engine: PcmTreatment? = null

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT)
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        return inputAudioFormat
    }

    @Synchronized override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        engine = if (inputAudioFormat == AudioProcessor.AudioFormat.NOT_SET) null
        else PcmTreatment(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
    }

    @Synchronized override fun onReset() { engine = null }

    @Synchronized override fun queueInput(inputBuffer: ByteBuffer) {
        val processor = checkNotNull(engine)
        processor.configure(window, presentationUs * inputAudioFormat.sampleRate / 1_000_000)
        pendingTail.getAndSet(null)?.let(processor::receiveTail)
        val output = replaceOutputBuffer(inputBuffer.remaining()).order(ByteOrder.nativeOrder())
        inputBuffer.order(ByteOrder.nativeOrder())
        val channels = inputAudioFormat.channelCount
        if (inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT) {
            while (inputBuffer.hasRemaining()) for (channel in 0 until channels) {
                output.putFloat(processor.process(inputBuffer.float, channel))
            }
        } else {
            while (inputBuffer.hasRemaining()) for (channel in 0 until channels) {
                val sample = processor.process(inputBuffer.short / 32768f, channel)
                output.putShort((sample * 32768f).roundToInt().coerceIn(-32768, 32767).toShort())
            }
        }
        output.flip()
    }
}

@OptIn(UnstableApi::class)
internal fun transitionPlayer(context: Context, processor: TransitionAudioProcessor): ExoPlayer {
    val renderers = object : DefaultRenderersFactory(context) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean,
            enableAudioOutputPlaybackParams: Boolean): AudioSink {
            val sink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(false)
                .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                .setAudioProcessors(arrayOf(processor))
                .build()
            return object : ForwardingAudioSink(sink) {
                override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
                    processor.presentationUs = presentationTimeUs
                    return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
                }
            }
        }
    }
    return ExoPlayer.Builder(context, renderers).build()
}
