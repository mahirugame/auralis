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
    @Test fun dismissedNotificationRepostGuard() {
        // 再生中・曲あり・非停止中なら再表示
        assertEquals(true, Logic.shouldRepostDismissedNotification(stopping = false, suppressed = false, playing = true, hasMedia = true, nowMs = 5_000L, lastRepostMs = 0L))
        // 一時停止中でも × 押下前（非停止・非抑止・曲あり）なら再表示を維持
        assertEquals(true, Logic.shouldRepostDismissedNotification(stopping = false, suppressed = false, playing = false, hasMedia = true, nowMs = 5_000L, lastRepostMs = 0L))
        // ×完全停止中(stopping / suppressed)は再生中・一時停止中とも再表示しない
        assertEquals(false, Logic.shouldRepostDismissedNotification(stopping = true, suppressed = false, playing = true, hasMedia = true, nowMs = 5_000L, lastRepostMs = 0L))
        assertEquals(false, Logic.shouldRepostDismissedNotification(stopping = true, suppressed = false, playing = false, hasMedia = true, nowMs = 5_000L, lastRepostMs = 0L))
        assertEquals(false, Logic.shouldRepostDismissedNotification(stopping = false, suppressed = true, playing = true, hasMedia = true, nowMs = 5_000L, lastRepostMs = 0L))
        assertEquals(false, Logic.shouldRepostDismissedNotification(stopping = false, suppressed = true, playing = false, hasMedia = true, nowMs = 5_000L, lastRepostMs = 0L))
        assertEquals(false, Logic.shouldRepostDismissedNotification(stopping = true, suppressed = true, playing = true, hasMedia = true, nowMs = 5_000L, lastRepostMs = 0L))
        // 曲なしは再生状態にかかわらず再表示しない
        assertEquals(false, Logic.shouldRepostDismissedNotification(stopping = false, suppressed = false, playing = true, hasMedia = false, nowMs = 5_000L, lastRepostMs = 0L))
        assertEquals(false, Logic.shouldRepostDismissedNotification(stopping = false, suppressed = false, playing = false, hasMedia = false, nowMs = 5_000L, lastRepostMs = 0L))
        // minIntervalMs (既定1秒) 以内の連続消去は再生中・一時停止中ともループ再表示を防止
        assertEquals(false, Logic.shouldRepostDismissedNotification(stopping = false, suppressed = false, playing = true, hasMedia = true, nowMs = 5_000L, lastRepostMs = 5_000L))
        assertEquals(false, Logic.shouldRepostDismissedNotification(stopping = false, suppressed = false, playing = true, hasMedia = true, nowMs = 5_999L, lastRepostMs = 5_000L))
        assertEquals(false, Logic.shouldRepostDismissedNotification(stopping = false, suppressed = false, playing = false, hasMedia = true, nowMs = 5_999L, lastRepostMs = 5_000L))
        assertEquals(true, Logic.shouldRepostDismissedNotification(stopping = false, suppressed = false, playing = true, hasMedia = true, nowMs = 6_000L, lastRepostMs = 5_000L))
        assertEquals(true, Logic.shouldRepostDismissedNotification(stopping = false, suppressed = false, playing = false, hasMedia = true, nowMs = 6_000L, lastRepostMs = 5_000L))
        // カスタム minIntervalMs 境界
        assertEquals(false, Logic.shouldRepostDismissedNotification(stopping = false, suppressed = false, playing = true, hasMedia = true, nowMs = 7_499L, lastRepostMs = 5_000L, minIntervalMs = 2_500L))
        assertEquals(true, Logic.shouldRepostDismissedNotification(stopping = false, suppressed = false, playing = true, hasMedia = true, nowMs = 7_500L, lastRepostMs = 5_000L, minIntervalMs = 2_500L))
        // 初回（lastRepostMs=0）は nowMs が小さくても再表示可
        assertEquals(true, Logic.shouldRepostDismissedNotification(stopping = false, suppressed = false, playing = false, hasMedia = true, nowMs = 50L, lastRepostMs = 0L))
        // 時計巻き戻り時は固着せず再表示できる
        assertEquals(true, Logic.shouldRepostDismissedNotification(stopping = false, suppressed = false, playing = true, hasMedia = true, nowMs = 100L, lastRepostMs = 5_000L))
        // 遅延時間定数が仕様範囲（150〜300ms）内
        assertEquals(true, Logic.DISMISS_REPOST_DELAY_MS in 150L..300L)
    }
    @Test fun dismissBroadcastReceiverGuard() {
        assertEquals(true, Logic.shouldAllowDismissBroadcast(running = true, stopping = false, suppressed = false))
        assertEquals(false, Logic.shouldAllowDismissBroadcast(running = false, stopping = false, suppressed = false))
        assertEquals(false, Logic.shouldAllowDismissBroadcast(running = true, stopping = true, suppressed = false))
        assertEquals(false, Logic.shouldAllowDismissBroadcast(running = true, stopping = false, suppressed = true))
        assertEquals(false, Logic.shouldAllowDismissBroadcast(running = true, stopping = true, suppressed = true))
    }
}
