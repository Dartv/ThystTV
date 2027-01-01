package com.github.andreyasadchy.xtra.ui.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.nio.ByteBuffer
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Keeps gunshots and other sudden loud sounds from being louder than speech. It turns the whole sound up or
 * down together, so voices keep their tone. Levels are in dB below full scale, measured in 1 ms blocks.
 *
 * shortcut: the last 10 ms of a stream are never played, add a drain in getOutput if playlists need to be gapless.
 */
@OptIn(UnstableApi::class)
internal class StableVolumeProcessor(@Volatile var enabled: Boolean) : BaseAudioProcessor() {
    private val energies = DoubleArray(LOOKAHEAD_BLOCKS)
    private var delayed = ShortArray(0)
    private var blockSamples = 0
    private var written = 0
    private var block = 0
    private var smoothedEnergy = 0.0
    private var speechDb = TARGET_DB
    private var gainDb = 0.0
    private var gain = 1f

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat else AudioFormat.NOT_SET

    /** The learned speech level stays, so a seek or quality change doesn't start over. */
    override fun onFlush(streamMetadata: StreamMetadata) {
        blockSamples = inputAudioFormat.sampleRate / 1000 * inputAudioFormat.channelCount
        delayed = ShortArray(max(blockSamples, 0) * LOOKAHEAD_BLOCKS)
        energies.fill(0.0)
        written = 0
        block = 0
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val samples = inputBuffer.remaining() / 2
        val output = replaceOutputBuffer((written + samples) / blockSamples * blockSamples * 2)
        repeat(samples) {
            delayed[block * blockSamples + written++] = inputBuffer.short
            if (written == blockSamples) {
                written = 0
                updateGain()
                block = (block + 1) % LOOKAHEAD_BLOCKS
                writeOldestBlock(output)
            }
        }
        output.flip()
    }

    private fun updateGain() {
        energies[block] = blockEnergy()
        val average = energies.average()
        smoothedEnergy += (average - smoothedEnergy) * 0.01
        val longDb = toDb(smoothedEnergy)
        // Pauses don't count as speech, and sounds far above it barely do, so a firefight can't move the level.
        if (longDb > max(SILENCE_DB, speechDb - 14)) {
            val step = if (longDb < speechDb + 8) 0.003 else 0.0005
            speechDb = (if (longDb > speechDb) speechDb + step else speechDb - step).coerceIn(-36.0, -14.0)
        }
        val wanted = if (enabled) {
            val speechGain = min(TARGET_DB - speechDb, MAX_BOOST_DB)
            // A single loud block counts as 6 dB less than its level, so clicks are caught too.
            val over = toDb(max(average, energies.max() / 4)) + speechGain - (TARGET_DB + 2)
            // Well above speech, the louder the sound the quieter it ends up.
            speechGain - max(over, 0.0) - 0.8 * max(over - 5, 0.0)
        } else {
            0.0
        }
        gainDb = if (wanted < gainDb) wanted else gainDb + (wanted - gainDb) * RELEASE
    }

    /** The loudest channel's, so a shot on one side counts in full. */
    private fun blockEnergy(): Double {
        val channels = inputAudioFormat.channelCount
        val start = block * blockSamples
        return (0 until channels).maxOf { channel ->
            var sum = 0.0
            for (i in start + channel until start + blockSamples step channels) {
                val sample = delayed[i] / 32768.0
                sum += sample * sample
            }
            sum * channels / blockSamples
        }
    }

    /** Ramps to the new gain within the block, so the change doesn't click. */
    private fun writeOldestBlock(output: ByteBuffer) {
        val from = gain
        gain = 10.0.pow(gainDb / 20).toFloat()
        val channels = inputAudioFormat.channelCount
        val frames = blockSamples / channels
        for (i in 0 until blockSamples) {
            val sampleGain = from + (gain - from) * (i / channels + 1) / frames
            output.putShort((delayed[block * blockSamples + i] * sampleGain).roundToInt().coerceIn(-32768, 32767).toShort())
        }
    }

    private fun toDb(energy: Double) = 10 * log10(max(energy, 1e-10))

    companion object {
        const val LOOKAHEAD_BLOCKS = 10
        private const val TARGET_DB = -23.0
        private const val SILENCE_DB = -55.0
        private const val MAX_BOOST_DB = 8.0
        /** Recovers from a loud sound in about 100 ms. */
        private const val RELEASE = 0.00995
    }
}

@OptIn(UnstableApi::class)
internal fun stableVolumeRenderers(context: Context, processor: StableVolumeProcessor) =
    object : DefaultRenderersFactory(context) {
        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioOutputPlaybackParams: Boolean,
        ): AudioSink = DefaultAudioSink.Builder(context)
            .setAudioProcessors(arrayOf(processor))
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
            .build()
    }
