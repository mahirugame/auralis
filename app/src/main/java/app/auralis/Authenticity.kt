package app.auralis

import kotlin.math.*

/** 可逆/ハイレゾ表記と中身の矛盾を探す目安。本物であることの証明ではない */
object Authenticity {
    fun usedBits(s: IntArray): Int { val all = s.fold(0) { a, v -> a or v }; return if (all == 0) 0 else 32 - Integer.numberOfTrailingZeros(all) }

    /** 平均スペクトルで、ピークから90dB以内の成分がある最高周波数 */
    fun cutoff(s: IntArray, rate: Int): Int {
        val n = 4096
        if (s.size < n) return 0
        val power = DoubleArray(n / 2)
        val step = maxOf(n, (s.size - n) / 200)
        for (start in 0..s.size - n step step) {
            val re = DoubleArray(n) { s[start + it] / 2147483648.0 * (0.5 - 0.5 * cos(2 * PI * it / n)) }
            val im = DoubleArray(n)
            fft(re, im)
            for (k in power.indices) power[k] += re[k] * re[k] + im[k] * im[k]
        }
        val limit = power.max() * 1e-9
        return (power.indexOfLast { it > limit }.coerceAtLeast(0).toLong() * rate / n).toInt()
    }
    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { re[i] = re[j].also { re[j] = re[i] }; im[i] = im[j].also { im[j] = im[i] } }
        }
        var len = 2
        while (len <= n) {
            for (k in 0 until len / 2) {
                val c = cos(-2 * PI * k / len); val d = sin(-2 * PI * k / len)
                for (i in 0 until n step len) {
                    val a = i + k; val b = a + len / 2
                    val tr = re[b] * c - im[b] * d; val ti = re[b] * d + im[b] * c
                    re[b] = re[a] - tr; im[b] = im[a] - ti; re[a] += tr; im[a] += ti
                }
            }
            len *= 2
        }
    }
    fun verdict(rate: Int, bits: Int, used: Int, cut: Int) = when {
        used == 0 || cut == 0 -> "判定できません（無音、または短すぎます）"
        bits > 16 && used <= 16 -> "疑いあり: 16bitを超える情報がありません"
        rate > 48000 && cut < 24000 -> "疑いあり: 24kHzを超える成分がなく、アップサンプリングの可能性"
        cut < 19000 -> "疑いあり: 高域が途切れており、非可逆圧縮からの変換の可能性"
        else -> "不自然な点は見つかりません（本物の証明ではありません）"
    } + "\n実質 ${used}bit / 成分の上限 約${cut / 1000}kHz"
}
