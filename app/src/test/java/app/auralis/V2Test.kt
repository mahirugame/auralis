package app.auralis

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class V2Test {
    @Test fun nextCycleAlwaysDiffers() {
        for (seed in 0L..200L) { val rest = listOf(5, 9); val next = Logic.nextCycle(rest, seed); assertEquals(listOf(9, 5), next) }
    }
    @Test fun presetsFoldersUpdates() {
        assertEquals(5, Logic.eqPreset("低音", 60)); assertEquals(0, Logic.eqPreset("フラット", 60))
        assertEquals("内部ストレージ/Music", Logic.folderLabel("/storage/emulated/0/Music")); assertEquals("SDカード(1A2B-3C4D)/A", Logic.folderLabel("/storage/1A2B-3C4D/A"))
        assertEquals(false, Logic.isUpdate("other.app", 99, "app.auralis", 1)); assertEquals(false, Logic.isUpdate("app.auralis", 35, "app.auralis", 35))
        assertEquals(true, Logic.isUpdate("app.auralis", 36, "app.auralis", 35))
    }
    @Test fun authenticityFindsUpsampling() {
        fun tone(hz: Double, rate: Int) = IntArray(rate) { ((Math.sin(2 * Math.PI * hz * it / rate) * 1e9).toInt() shr 16) shl 16 }
        val s = tone(1000.0, 96000)
        assertEquals(16, Authenticity.usedBits(s)); assertEquals(true, Authenticity.cutoff(s, 96000) < 24000)
        assertEquals(true, Authenticity.cutoff(tone(30000.0, 96000), 96000) in 29000..31000)
        assertEquals(true, Authenticity.verdict(96000, 24, 16, 20000).startsWith("疑いあり"))
    }
    @Test fun sectionsAndDrag() {
        val s = Logic.sectionStarts(listOf("1st", "apple", "Avocado", "banana", "かき", "キウイ"))
        assertEquals("[#, A, B, か]", s.map { it.first }.toString()); assertEquals(1, Logic.sectionAt(s.map { it.second }, 2))
        assertEquals(0, Logic.dragIndex(s.map { it.second }, 6, 0f)); assertEquals(5, Logic.dragIndex(s.map { it.second }, 6, 1f))
    }
    @Test fun sortIgnoresCase() { assertEquals(listOf("2", "a", "B", "c", "あ"), listOf("c", "あ", "B", "2", "a").sortedWith(Logic.titleOrder)) }
    @Test fun scaleNeverExceeds13Size() { assertEquals(85, Logic.uiScale(0, 411)); assertEquals(100, Logic.uiScale(0, 800)); assertEquals(100, Logic.uiScale(130, 360)) }
    @Test fun themeFollowsSystem() { assertEquals(false, Logic.isLight(0, true)); assertEquals(true, Logic.isLight(0, false)); assertEquals(true, Logic.isLight(1, true)) }
    private fun info(ext: String, b: ByteArray) = AudioProbe.probe(ext, b.size.toLong()) { at, n -> b.copyOfRange(at.toInt(), minOf(b.size, at.toInt() + n)).copyOf(n) }
    @Test fun alacCookieInM4a() {
        val b = ByteBuffer.allocate(100).putInt(36).put("alac".toByteArray()).putInt(0).putInt(4096).put(0).put(24)
        b.position(32); b.putInt(96000)
        assertEquals("96000:24:true", info("m4a", b.array()).encode()); assertEquals(false, info("m4a", ByteArray(100)).lossless)
    }
    @Test fun flacAndWav() {
        val f = ByteArray(42); "fLaC".toByteArray().copyInto(f); f[18] = 0x17; f[19] = 0x70; f[20] = 0x03; f[21] = 0x70 // 96kHz 24bit
        assertEquals("96000:24:true", info("flac", f).encode()); assertEquals(true, info("flac", f).hiRes)
        val w = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        w.put("RIFF".toByteArray()).putInt(36).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(2).putInt(44100).putInt(176400).putShort(4).putShort(16)
        assertEquals("44100:16:true", info("wav", w.array()).encode()); assertEquals(false, info("wav", w.array()).hiRes)
        assertEquals(false, info("mp3", w.array()).lossless)
    }
}
