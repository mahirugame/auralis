@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.auralis

import android.content.SharedPreferences
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import kotlin.math.*

/** RBJピーキングフィルター。OFF時は非アクティブ（完全バイパス） */
class ParametricEq(private val p: SharedPreferences) : BaseAudioProcessor() {
    companion object {
        fun default(k: String, i: Int) = when (k) { "pf" -> floatArrayOf(100f, 1000f, 8000f)[i]; "pq" -> 10f; else -> 0f }
    }
    private var c = emptyList<DoubleArray>()
    private var z = emptyArray<DoubleArray>()
    private var pre = 1.0

    override fun onConfigure(f: AudioFormat): AudioFormat =
        if (p.getBoolean("peqOn", false) && f.encoding == C.ENCODING_PCM_16BIT) f else AudioFormat.NOT_SET

    override fun onFlush() {
        if (inputAudioFormat.sampleRate <= 0) return
        fun v(k: String, i: Int) = p.getFloat("$k$i", default(k, i)).toDouble()
        c = (0..2).map { i ->
            val a = 10.0.pow(v("pg", i) / 40)
            val w = 2 * PI * min(v("pf", i), inputAudioFormat.sampleRate * 0.45) / inputAudioFormat.sampleRate
            val al = sin(w) / (2 * v("pq", i) / 10)
            val a0 = 1 + al / a
            doubleArrayOf((1 + al * a) / a0, -2 * cos(w) / a0, (1 - al * a) / a0, -2 * cos(w) / a0, (1 - al / a) / a0)
        }
        z = Array(inputAudioFormat.channelCount * 3) { DoubleArray(2) }
        pre = 10.0.pow(-(0..2).sumOf { max(0.0, v("pg", it)) } / 20)
    }

    override fun queueInput(input: ByteBuffer) {
        val out = replaceOutputBuffer(input.remaining())
        val ch = inputAudioFormat.channelCount
        var n = 0
        while (input.remaining() >= 2) {
            var x = input.short * pre
            c.forEachIndexed { b, k ->
                val s = z[(n % ch) * 3 + b]
                val y = k[0] * x + s[0]
                s[0] = k[1] * x - k[3] * y + s[1]
                s[1] = k[2] * x - k[4] * y
                x = y
            }
            out.putShort(x.roundToInt().coerceIn(-32768, 32767).toShort())
            n++
        }
        out.flip()
    }
}
