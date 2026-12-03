package xyz.sam1112220.silvra.core.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Downmixes 3–8 channel PCM (Android/WAVE order: L R C LFE BL BR SL SR) to stereo (PROJECT_SPEC §8.4):
 * ITU-R BS.775-style matrix with a dialogue (centre) boost, LFE dropped, then a slow RMS loudness leveller and a soft
 * peak limiter so quiet dialogue and loud effects end up balanced without clipping. Stereo input passes untouched.
 */
class StereoDownmixProcessor(@Volatile var dialogueBoost: Int = BOOST_LOW, @Volatile var loudness: Boolean = true,
                              private val enabled: Boolean = true) : BaseAudioProcessor() {

    private var inChannels = 0
    private var float = false
    private var gain = 1f

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        // Only 16-bit and float PCM with more than two channels are mixed; anything else passes through untouched.
        if (!enabled || inputAudioFormat.channelCount <= 2 ||
            (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT)) {
            return AudioProcessor.AudioFormat.NOT_SET   // inactive
        }
        inChannels = inputAudioFormat.channelCount
        float = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        return AudioProcessor.AudioFormat(inputAudioFormat.sampleRate, 2, inputAudioFormat.encoding)
    }

    override fun onFlush() {
        gain = 1f
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val bytesPerSample = if (float) 4 else 2
        val frameBytes = inChannels * bytesPerSample
        val frames = inputBuffer.remaining() / frameBytes
        if (frames == 0) return
        val input = FloatArray(frames * inChannels)
        val order = inputBuffer.order()
        inputBuffer.order(ByteOrder.nativeOrder())
        for (i in input.indices) input[i] = if (float) inputBuffer.float else inputBuffer.short / 32768f
        inputBuffer.order(order)

        val mixed = mix(input, frames, inChannels, centreGain(dialogueBoost))
        if (loudness) gain = level(mixed, gain)
        val out = replaceOutputBuffer(frames * 2 * bytesPerSample)
        for (s in mixed) {
            val v = limit(s * gain)
            if (float) out.putFloat(v) else out.putShort((v * 32767f).toInt().coerceIn(-32768, 32767).toShort())
        }
        out.flip()
    }

    companion object {
        const val BOOST_OFF = 0
        const val BOOST_LOW = 1
        const val BOOST_HIGH = 2
        private const val S = 0.7071f
        private const val TARGET_RMS = 0.12f

        fun centreGain(boost: Int) = S * when (boost) { BOOST_HIGH -> 2.0f; BOOST_LOW -> 1.41f; else -> 1f }

        /** Matrix downmix to interleaved stereo, pre-scaled so a full-scale 5.1/7.1 frame cannot clip. */
        fun mix(input: FloatArray, frames: Int, ch: Int, c: Float): FloatArray {
            val out = FloatArray(frames * 2)
            val pre = 1f / (1f + c + S * if (ch >= 8) 2 else 1)
            for (f in 0 until frames) {
                val b = f * ch
                fun s(i: Int) = if (i < ch) input[b + i] else 0f
                var l: Float
                var r: Float
                when (ch) {
                    3 -> { l = s(0) + c * s(2); r = s(1) + c * s(2) }                                   // L R C
                    4 -> { l = s(0) + S * s(2); r = s(1) + S * s(3) }                                   // quad
                    5 -> { l = s(0) + c * s(2) + S * s(3); r = s(1) + c * s(2) + S * s(4) }             // 5.0
                    6 -> { l = s(0) + c * s(2) + S * s(4); r = s(1) + c * s(2) + S * s(5) }             // 5.1
                    7 -> { l = s(0) + c * s(2) + S * s(5) + 0.5f * s(4); r = s(1) + c * s(2) + S * s(6) + 0.5f * s(4) } // 6.1
                    else -> { l = s(0) + c * s(2) + S * s(4) + S * s(6); r = s(1) + c * s(2) + S * s(5) + S * s(7) }   // 7.1
                }
                out[f * 2] = l * pre
                out[f * 2 + 1] = r * pre
            }
            return out
        }

        /** Slow upward / fast downward gain towards the target RMS (no pumping on quiet scenes). Returns the new gain. */
        fun level(samples: FloatArray, current: Float): Float {
            var sum = 0.0
            for (s in samples) sum += (s * s).toDouble()
            val rms = sqrt(sum / samples.size.coerceAtLeast(1)).toFloat()
            if (rms < 0.002f) return current                       // silence: hold the gain
            val desired = (TARGET_RMS / rms).coerceIn(0.5f, 4f)
            val rate = if (desired < current) 0.3f else 0.02f
            return current + (desired - current) * rate
        }

        /** Soft knee above 0.9 full scale. */
        fun limit(v: Float): Float {
            val a = abs(v)
            if (a <= 0.9f) return v
            val y = 0.9f + 0.1f * tanh((a - 0.9f) / 0.1f)
            return if (v < 0) -y else y
        }
    }
}
