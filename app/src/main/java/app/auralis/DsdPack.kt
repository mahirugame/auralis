package app.auralis

/** DSDバイト列の詰め替え。Androidに依存しない */
object DsdPack {
    fun msbFirst(b: Byte, lsbFirst: Boolean) = if (lsbFirst) (Integer.reverse(b.toInt()) ushr 24).toByte() else b
    fun native(src: ByteArray, at: Int, out: ByteArray, o: Int, lsbFirst: Boolean) {
        for (k in 0..3) out[o + k] = msbFirst(src[at + k], lsbFirst)
    }
    /** 24bit LE: [後のDSD, 先のDSD, マーカー] */
    fun dop(src: ByteArray, at: Int, out: ByteArray, o: Int, frame: Int, lsbFirst: Boolean) {
        out[o] = msbFirst(src[at + 1], lsbFirst); out[o + 1] = msbFirst(src[at], lsbFirst); out[o + 2] = Logic.dopMarker(frame)
    }
    fun key(mode: Int, dsdRate: Int) = "$mode:$dsdRate"
    /** 0=PCM 1=ネイティブ 2=DoP。失敗した組合せはPCM */
    fun mode(wanted: Int, dsdRate: Int, blocked: String?) =
        if (key(wanted, dsdRate) in blocked.orEmpty().split(",")) 0 else wanted
}
