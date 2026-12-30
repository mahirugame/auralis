package app.auralis

/** ヘッダーから形式を読む。分からない値は0 */
object AudioProbe {
    data class Info(val rate: Int = 0, val bits: Int = 0, val lossless: Boolean = false) {
        val hiRes get() = lossless && (bits > 16 || rate > 48000 || bits == 1)
        fun encode() = "$rate:$bits:$lossless"
    }
    fun decode(s: String?) = s?.split(":")?.takeIf { it.size == 3 }?.let { Info(it[0].toInt(), it[1].toInt(), it[2].toBoolean()) }

    fun probe(ext: String, size: Long, read: (Long, Int) -> ByteArray): Info {
        fun u(b: ByteArray, at: Int, n: Int, little: Boolean = false) =
            (0 until n).fold(0L) { v, i -> v or ((b[at + i].toLong() and 255) shl 8 * (if (little) i else n - 1 - i)) }
        fun text(b: ByteArray) = String(b, Charsets.ISO_8859_1)
        /** RIFF/AIFFのチャンク本体の先頭を探す */
        fun chunk(id: String, little: Boolean): Long {
            var at = 12L
            while (at + 8 <= size) {
                val h = read(at, 8)
                if (text(h).startsWith(id)) return at + 8
                val len = u(h, 4, 4, little); at += 8 + len + (len and 1)
            }
            return -1
        }
        return when (ext.lowercase()) {
            "flac" -> {
                var at = 0L
                val h = read(0, 10)
                if (text(h).startsWith("ID3")) at = 10 + (6..9).fold(0L) { v, i -> v * 128 + (h[i].toLong() and 127) }
                val b = read(at, 26)
                Info((u(b, 18, 3) shr 4).toInt(), ((u(b, 20, 2) shr 4).toInt() and 31) + 1, true)
            }
            "wav" -> chunk("fmt ", true).let { if (it < 0) Info(lossless = true) else read(it, 16).let { b -> Info(u(b, 4, 4, true).toInt(), u(b, 14, 2, true).toInt(), true) } }
            "aif", "aiff" -> chunk("COMM", false).let {
                if (it < 0) Info(lossless = true) else read(it, 18).let { b ->
                    val exp = (u(b, 8, 2).toInt() and 0x7fff) - 16383
                    Info(if (exp in 1..62) (u(b, 10, 8) ushr (63 - exp)).toInt() else 0, u(b, 6, 2).toInt(), true)
                }
            }
            "m4a", "mp4", "alac" -> listOf(0L, maxOf(0L, size - 262144)).firstNotNullOfOrNull { from ->
                val b = read(from, minOf(262144L, size - from).toInt())
                val s = text(b)
                generateSequence(s.indexOf("alac", 4)) { s.indexOf("alac", it + 4).takeIf { n -> n > 0 } }.takeWhile { it >= 4 }
                    .firstOrNull { it + 32 <= b.size && u(b, it - 4, 4) == 36L }
                    ?.let { Info(u(b, it + 28, 4).toInt(), b[it + 13].toInt(), true) }
            } ?: Info()
            "dsf", "dff" -> Info(DsdHeader.parse(size, read).rate, 1, true)
            "wv" -> read(0, 32).let { b ->
                val f = u(b, 24, 4, true).toInt()
                val rates = listOf(6000, 8000, 9600, 11025, 12000, 16000, 22050, 24000, 32000, 44100, 48000, 64000, 88200, 96000, 192000)
                Info(rates.getOrElse((f shr 23) and 15) { 0 }, ((f and 3) + 1) * 8, true)
            }
            "ape" -> read(0, 12).let { h ->
                if (u(h, 4, 2, true) < 3980) Info(lossless = true) else read(u(h, 8, 4, true), 24).let { b ->
                    Info(u(b, 20, 4, true).toInt(), u(b, 16, 2, true).toInt(), true) }
            }
            "tta" -> Info(lossless = true)
            else -> Info()
        }
    }
}
