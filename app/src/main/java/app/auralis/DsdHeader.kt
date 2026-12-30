package app.auralis

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** DSF/DFFのヘッダー解析。範囲外や欠けたファイルはIOException */
object DsdHeader {
    data class Info(val rate: Int, val channels: Int, val dataStart: Long, val bytesPerChannel: Long,
                    val blockSize: Int, val lsbFirst: Boolean, val dst: Boolean = false)
    private fun check(ok: Boolean, m: String) { if (!ok) throw IOException("DSD: $m") }

    fun parse(size: Long, read: (Long, Int) -> ByteArray): Info {
        fun bytes(at: Long, n: Int): ByteBuffer {
            check(at >= 0 && at <= size - n, "ファイルが途中で切れている")
            val b = read(at, n); check(b.size == n, "読み取り不足"); return ByteBuffer.wrap(b)
        }
        fun tag(at: Long) = String(bytes(at, 4).array(), Charsets.ISO_8859_1)
        val info = when (tag(0)) {
            "DSD " -> {
                val h = bytes(0, 92).order(ByteOrder.LITTLE_ENDIAN)
                val ch = h.getInt(52); val block = h.getInt(72); val n = h.getLong(64) / 8
                check(tag(28) == "fmt " && tag(80) == "data", "DSFのチャンクが不正")
                check(ch in 1..2 && block in 1..65536 && n > 0 && n <= size, "DSFの値が不正")
                check((n + block - 1) / block * block * ch <= size - 92, "DSFのデータ不足")
                Info(h.getInt(56), ch, 92, n, block, h.getInt(60) == 1)
            }
            "FRM8" -> {
                check(tag(12) == "DSD ", "DFFではない")
                var rate = 0; var ch = 0; var start = 0L; var length = 0L; var dst = false
                fun walk(from: Long, to: Long, inProp: Boolean) {
                    var at = from
                    while (at + 12 <= to) {
                        val id = tag(at); val len = bytes(at + 4, 8).long; val body = at + 12
                        check(len >= 0 && len <= to - body, "チャンク長が不正($id)")
                        if (!inProp && id == "PROP") { check(len >= 4 && tag(body) == "SND ", "PROPが不正"); walk(body + 4, body + len, true) }
                        if (inProp && id == "FS  ") { check(len >= 4, "FS"); rate = bytes(body, 4).int }
                        if (inProp && id == "CHNL") { check(len >= 2, "CHNL"); ch = bytes(body, 2).short.toInt() }
                        if (inProp && id == "CMPR") { check(len >= 4, "CMPR"); dst = tag(body) != "DSD " }
                        if (!inProp && id == "DSD ") { start = body; length = len }
                        if (!inProp && id == "DST ") dst = true
                        at = body + len + (len and 1)
                    }
                }
                walk(16, size, false)
                check(ch in 1..2, "チャンネル数が非対応")
                check(dst || (start > 0 && length > 0 && length % ch == 0L), "DSDデータがない")
                Info(rate, ch, start, length / ch, 4096, false, dst)
            }
            else -> throw IOException("DSDではない")
        }
        check(info.rate >= 2822400 && info.rate % 705600 == 0 && info.rate <= 22579200, "非対応の周波数")
        return info
    }
}
