package app.auralis

import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationTest {
    @Test fun versionsAndBrowsedFiles() {
        assertEquals(false, Logic.isNewer("v0.1-beta", "0.1 Beta")); assertEquals(true, Logic.isNewer("v0.2-beta", "0.1 Beta"))
        assertEquals(true, Logic.isNewer("v0.1", "0.1 Beta")); assertEquals(false, Logic.isNewer("nightly", "0.1 Beta"))
        assertEquals(true, Logic.canRead("content://a/tree/t/document/x", false, setOf("content://a/tree/t")))
        assertEquals(false, Logic.canRead("content://a/tree/tz/document/x", false, setOf("content://a/tree/t")))
    }
    @Test fun barPosition() {
        assertEquals(0, Logic.permille(5000, 0)); assertEquals(500, Logic.permille(60_000, 120_000)); assertEquals(1000, Logic.permille(130_000, 120_000))
    }
    @Test fun seekPartsStayInside() {
        assertEquals(0, Logic.seekPart(0, 20)); assertEquals(75, Logic.seekPart(1, 20)); assertEquals(975, Logic.seekPart(19, 20))
    }
    @Test fun nextSongText() {
        assertEquals("b.flac", Logic.nextText(false, "b.flac")); assertEquals("この曲をもう一度", Logic.nextText(true, "b.flac"))
        assertEquals("なし（この曲で終わり）", Logic.nextText(false, null))
    }
    @Test fun oldApiKeyIsNotRestored() { assertEquals(false, Logic.restorable("driveKey")); assertEquals(true, Logic.restorable("cap")) }
}
