package app.auralis

import org.junit.Assert.assertEquals
import org.junit.Test

class LogicTest {
    @Test fun largeArtIsDownsampled() { assertEquals(16, Logic.sampleSize(3000, 3000, 168)); assertEquals(1, Logic.sampleSize(100, 100, 168)) }
    @Test fun badSizeIsSafe() { assertEquals(1, Logic.sampleSize(-1, -1, 168)) }
    @Test fun changedFileGetsNewKey() { assertEquals(false, Logic.fileName("a|1") == Logic.fileName("a|2")) }
    @Test fun sleepRemaining() {
        assertEquals("スリープタイマー作動中：あと30分で停止", Logic.sleepLabel(1_799_000, false))
        assertEquals("スリープタイマー作動中：あと1分未満で停止", Logic.sleepLabel(500, false))
        assertEquals("スリープタイマー：OFF", Logic.sleepLabel(-5, false))
        assertEquals("スリープタイマーで再生を停止しました", Logic.sleepLabel(-5, true))
    }
    @Test fun mediaResumptionRestoresQueueIndexAndPosition() {
        assertEquals(Logic.ResumeState(listOf("10", "20"), 1, 1234), Logic.resumeState("10,20", 1, 1234))
        assertEquals(Logic.ResumeState(listOf("10", "20"), 0, 0), Logic.resumeState("10,, 20,", -4, -1))
        assertEquals(null, Logic.resumeState(" , , ", 0, 10))
    }
    @Test fun audioPermissionNameIsApiAware() {
        assertEquals("android.permission.READ_EXTERNAL_STORAGE", Logic.audioReadPermissionName(28))
        assertEquals("android.permission.READ_EXTERNAL_STORAGE", Logic.audioReadPermissionName(32))
        assertEquals("android.permission.READ_MEDIA_AUDIO", Logic.audioReadPermissionName(33))
    }
    @Test fun audioExtensionGate() {
        assertEquals(true, Logic.isAudioExtension("mp3"))
        assertEquals(true, Logic.isAudioExtension("FLAC"))
        assertEquals(true, Logic.isAudioExtension("dsf"))
        assertEquals(false, Logic.isAudioExtension("jpg"))
        assertEquals(false, Logic.isAudioExtension("zip"))
        assertEquals(false, Logic.isAudioExtension(""))
        assertEquals(false, Logic.isAudioExtension(null))
    }
    @Test fun audioMimeGate() {
        assertEquals(true, Logic.isAudioMime("audio/mpeg"))
        assertEquals(true, Logic.isAudioMime("application/ogg"))
        assertEquals(true, Logic.isAudioMime("video/mp4"))
        assertEquals(true, Logic.isAudioMime("audio/flac; charset=binary"))
        assertEquals(false, Logic.isAudioMime("image/png"))
        assertEquals(false, Logic.isAudioMime("text/plain"))
        assertEquals(false, Logic.isAudioMime("application/zip"))
        assertEquals(false, Logic.isAudioMime(null))
        assertEquals(false, Logic.isAudioMime(""))
    }
    @Test fun failedItemLeavesQueueOnce() {
        assertEquals(null, Logic.withoutFailed(listOf("bad"), 0, 0))
        assertEquals(Logic.ResumeState(listOf("a", "c"), 1, 0), Logic.withoutFailed(listOf("a", "bad", "c"), 1, 1))
        assertEquals(Logic.ResumeState(listOf("bad", "c"), 0, 0), Logic.withoutFailed(listOf("a", "bad", "c"), 1, 0))
        assertEquals(Logic.ResumeState(listOf("a", "bad"), 1, 0), Logic.withoutFailed(listOf("a", "bad", "c"), 1, 2))
        assertEquals(Logic.ResumeState(listOf("a", "b"), 1, 0), Logic.withoutFailed(listOf("a", "b"), 1, 9))
    }
    @Test fun usbDirectGateFollowsUserSetting() {
        // 既定（OFF）のときは独自ドライバ経路を使わない
        assertEquals(false, Logic.usbDirectAllowed(false))
        // ユーザーが設定で許可したときだけ独自ドライバ経路を許可する
        assertEquals(true, Logic.usbDirectAllowed(true))
    }
    @Test fun probeGateRejectsFakeAudio() {
        // 中身が音声（durationが読める）なら拡張子によらず通す
        assertEquals(true, Logic.probeAllows("mp3", true))
        assertEquals(true, Logic.probeAllows("flac", true))
        // 拡張子を偽装した非音声ファイル（durationが読めない）は弾く
        assertEquals(false, Logic.probeAllows("mp3", false))
        assertEquals(false, Logic.probeAllows("wav", false))
        assertEquals(false, Logic.probeAllows("jpg", false))
        assertEquals(false, Logic.probeAllows(null, false))
        // MediaMetadataRetriever が読めないが FFmpegKit で再生する正当な形式は弾かない
        assertEquals(true, Logic.probeAllows("dsf", false))
        assertEquals(true, Logic.probeAllows("dff", false))
        assertEquals(true, Logic.probeAllows("ape", false))
        assertEquals(true, Logic.probeAllows("wv", false))
        assertEquals(true, Logic.probeAllows("tta", false))
        assertEquals(true, Logic.probeAllows("mid", false))
        assertEquals(true, Logic.probeAllows("wma", false))
        assertEquals(true, Logic.probeAllows("DSF", false))
    }
    @Test fun probeCacheKeyIncludesStamp() {
        assertEquals("content://x/1|123", Logic.probeKey("content://x/1", 123))
        // 更新時刻が取れない場合は毎回プローブする（キャッシュを使わない）
        assertEquals(false, Logic.probeCached(setOf("content://x/1|0"), "content://x/1", 0))
        assertEquals(true, Logic.probeCached(setOf("content://x/1|123"), "content://x/1", 123))
        // ファイルが差し替わったら（更新時刻が変わったら）再プローブする
        assertEquals(false, Logic.probeCached(setOf("content://x/1|123"), "content://x/1", 456))
    }
    @Test fun capNeverExceedsMax() { assertEquals(7, Logic.cap(15, 50)); assertEquals(15, Logic.cap(15, 200)) }
    @Test fun dimOnlyWhenSet() {
        assertEquals(1f, Logic.dim(0, 999_999), 0f); assertEquals(1f, Logic.dim(1, 60_000), 0f); assertEquals(0.5f, Logic.dim(1, 180_000), 0f)
    }
    @Test fun dopAlternates() { assertEquals(5.toByte(), Logic.dopMarker(0)); assertEquals((-6).toByte(), Logic.dopMarker(1)) }
    @Test fun oldProfileStillLoads() { assertEquals(6, Logic.profile("true,1,2,3,4,5")!!.first.size) }
    @Test fun peqProfileLoads() { assertEquals(9, Logic.profile("true,0,0,0,0,0,true,100,0,10,1000,0,10,8000,0,10")!!.second.size) }
    @Test fun offloadLabel() { assertEquals("Android AudioTrack / Offload", Logic.backend(true, null)) }
    @Test fun versionNumericCoreFirst() {
        assertEquals(true, Logic.isNewer("0.10", "0.2"))
        assertEquals(true, Logic.isNewer("v0.10-beta", "0.2-beta"))
        assertEquals(false, Logic.isNewer("0.2", "0.10"))
        assertEquals(false, Logic.isNewer("0.2-beta", "0.2-beta"))
    }
    @Test fun versionPrereleaseRules() {
        assertEquals(false, Logic.isNewer("0.2-beta", "0.2")) // beta < 正式版
        assertEquals(true, Logic.isNewer("0.2", "0.2-beta"))
        assertEquals(true, Logic.isNewer("0.2-beta", "0.1-beta"))
        assertEquals(true, Logic.isNewer("0.2-beta.2", "0.2-beta.1"))
        assertEquals(false, Logic.isNewer("0.2-beta.1", "0.2-beta.2"))
        assertEquals(0, Logic.compareVersion("v0.1-beta", "0.1 Beta"))
        assertEquals(1, Logic.compareVersion("0.2-beta.2", "0.2-beta.1"))
        assertEquals(-1, Logic.compareVersion("0.2-beta", "0.2"))
    }
}
