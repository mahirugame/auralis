package app.auralis

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DsdHeaderTest {
    private fun chunk(id: String, body: ByteArray) =
        ByteBuffer.allocate(12 + body.size + body.size % 2).put(id.toByteArray()).putLong(body.size.toLong()).put(body).array()
    private fun dff(rate: Int) = chunk("FRM8", "DSD ".toByteArray() + chunk("PROP", "SND ".toByteArray() +
        chunk("FS  ", ByteBuffer.allocate(4).putInt(rate).array()) + chunk("CHNL", byteArrayOf(0, 2)) +
        chunk("CMPR", "DSD ".toByteArray() + byteArrayOf(0))) + chunk("DSD ", ByteArray(64)))
    private fun parse(b: ByteArray) = DsdHeader.parse(b.size.toLong()) { at, n -> b.copyOfRange(at.toInt(), at.toInt() + n) }
    private fun fails(b: ByteArray) = try { parse(b); false } catch (e: java.io.IOException) { true }

    @Test fun restoreNeverRaisesVolume() {
        assertEquals(-30, Logic.restoredDb(-30, 0)); assertEquals(-40, Logic.restoredDb(-30, -40))
        assertEquals(false, Logic.restorable("sleepWall")); assertEquals(true, Logic.restorable("pl:x"))
    }
    @Test fun onlyFormatErrorsAreTranscoded() {
        assertEquals(true, Logic.canTranscode(3003)); assertEquals(true, Logic.canTranscode(4001)); assertEquals(false, Logic.canTranscode(2005))
    }
    @Test fun layoutFollowsSizeAndOrientation() {
        assertEquals(false, Logic.isWide(360, 800)); assertEquals(true, Logic.isWide(800, 360)); assertEquals(true, Logic.isWide(800, 1280))
        assertEquals(220, Logic.artSize(800, 360)); assertEquals(328, Logic.artSize(360, 800)); assertEquals(120, Logic.artSize(300, 200))
    }
    @Test fun offloadIsExclusive() { assertEquals(false, Logic.offloadAllowed(true, true)); assertEquals(true, Logic.offloadAllowed(true, false)) }
    @Test fun unknownValuesAreNotGuessed() {
        assertEquals("取得不可", Logic.hz(0)); assertEquals("44.1 kHz", Logic.hz(44100)); assertEquals("192 kHz", Logic.hz(192000))
        assertEquals("取得不可", Logic.bits(0))
    }
    @Test fun dffRates() {
        for (r in listOf(2822400, 5644800, 11289600)) { val i = parse(dff(r)); assertEquals(r, i.rate); assertEquals(32L, i.bytesPerChannel) }
    }
    @Test fun brokenDffIsRejected() {
        assertEquals(true, fails(dff(2822400).copyOf(60))); assertEquals(true, fails(dff(44100)))
        assertEquals(true, fails(dff(2822400).also { it[20] = 0x7f }))
    }
    @Test fun dsfStillParses() {
        val b = ByteBuffer.allocate(92 + 8192).order(ByteOrder.LITTLE_ENDIAN)
        b.put("DSD ".toByteArray()); b.position(28); b.put("fmt ".toByteArray()); b.position(52)
        b.putInt(2); b.putInt(2822400); b.putInt(1); b.putLong(32768); b.putInt(4096); b.position(80); b.put("data".toByteArray())
        val i = parse(b.array()); assertEquals(92L, i.dataStart); assertEquals(4096L, i.bytesPerChannel); assertEquals(true, i.lsbFirst)
        assertEquals(true, fails(b.array().copyOf(200)))
    }
    @Test fun externalUriNeedsItsOwnGrant() {
        assertEquals(true, Logic.canRead("content://x", false, setOf("content://x")))
        assertEquals(false, Logic.canRead("content://x", true, emptySet())); assertEquals(true, Logic.canRead("12", true, emptySet()))
    }
}
