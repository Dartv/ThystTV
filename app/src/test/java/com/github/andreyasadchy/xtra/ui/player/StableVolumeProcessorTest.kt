package com.github.andreyasadchy.xtra.ui.player

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class StableVolumeProcessorTest {

    @Test fun `gunshots end up no louder than speech, whatever the speech level`() {
        for (speechDb in listOf(-32, -23, -17)) {
            val output = process(StableVolumeProcessor(true), speech(6.0, speechDb) + shot() + speech(1.0, speechDb))
            val speech = level(output, 5.0, 6.0)
            assertEquals("speech at $speechDb", -23.0, speech, 3.0)
            assertTrue("shot over speech at $speechDb", level(output, 6.02, 6.3) < speech)
            assertEquals("speech after the shot", speech, level(output, 6.7, 7.0), 2.0)
        }
    }

    @Test fun `a long firefight doesn't turn speech down`() {
        val output = process(StableVolumeProcessor(true), speech(4.0, -23) + shot(7.0) + speech(2.0, -23))
        assertEquals(level(output, 3.0, 4.0), level(output, 11.5, 12.5), 3.0)
    }

    @Test fun `off leaves the sound unchanged apart from the short delay`() {
        val input = speech(1.0, -23) + shot()
        val output = process(StableVolumeProcessor(false), input)
        val delay = (StableVolumeProcessor.LOOKAHEAD_BLOCKS - 1) * RATE / 1000 * 2
        assertEquals(input.size, output.size)
        assertArrayEquals(input.copyOf(input.size - delay), output.copyOfRange(delay, output.size))
    }

    /** Stereo, in uneven buffers as a decoder may deliver them. */
    private fun process(processor: StableVolumeProcessor, input: ShortArray): ShortArray {
        processor.configure(AudioFormat(RATE, 2, C.ENCODING_PCM_16BIT))
        processor.flush(StreamMetadata.DEFAULT)
        val output = ArrayList<Short>(input.size)
        for (chunk in input.toList().chunked(1022)) {
            val buffer = ByteBuffer.allocateDirect(chunk.size * 2).order(ByteOrder.nativeOrder())
            chunk.forEach(buffer::putShort)
            buffer.flip()
            processor.queueInput(buffer)
            val result = processor.output
            while (result.hasRemaining()) output.add(result.short)
        }
        return output.toShortArray()
    }

    private fun speech(seconds: Double, db: Int) = stereo(seconds) { Math.pow(10.0, db / 20.0) * Math.sqrt(2.0) * sin(2 * PI * 300 * it / RATE) }

    private fun shot(seconds: Double = 0.3) = Random(1).let { random -> stereo(seconds) { random.nextDouble(-0.95, 0.95) } }

    private fun stereo(seconds: Double, sample: (Int) -> Double) = ShortArray((seconds * RATE).roundToInt() * 2).also { samples ->
        for (i in samples.indices step 2) {
            samples[i] = (sample(i / 2) * 32767).roundToInt().toShort()
            samples[i + 1] = samples[i]
        }
    }

    private fun level(samples: ShortArray, from: Double, to: Double) =
        10 * log10(samples.slice((from * RATE).toInt() * 2 until (to * RATE).toInt() * 2).map { (it / 32768.0).let { s -> s * s } }.average())

    private companion object {
        const val RATE = 48000
    }
}
