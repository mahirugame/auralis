package app.auralis

import org.junit.Assert.assertEquals
import org.junit.Test

class DsdPackTest {
    private val src = byteArrayOf(1, 2, 3, 4)
    @Test fun dopLayout() { val o = ByteArray(3); DsdPack.dop(src, 0, o, 0, 1, false); assertEquals("[2, 1, -6]", o.contentToString()) }
    @Test fun nativeReversesLsbFirst() { val o = ByteArray(4); DsdPack.native(src, 0, o, 0, true); assertEquals("[-128, 64, -64, 32]", o.contentToString()) }
    @Test fun failedModeFallsBackToPcm() {
        assertEquals(0, DsdPack.mode(1, 2822400, ",1:2822400")); assertEquals(2, DsdPack.mode(2, 2822400, ",1:2822400"))
    }
}
