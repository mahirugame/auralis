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
    @Test fun effectiveGainStaysInRange() {
        assertEquals(0f, Logic.effectiveGain(1f, 1f, 0f), 0f)
        assertEquals(0f, Logic.effectiveGain(1f, 0f, 1f), 0f)
        assertEquals(1f, Logic.effectiveGain(1f, 1f, 1f), 0f)
        // どれか1つが >1 でも上限1.0を超えない（音量1で爆音にならない）
        assertEquals(1f, Logic.effectiveGain(2f, 2f, 2f), 0f)
        assertEquals(0.5f, Logic.effectiveGain(1f, 1f, 0.5f), 0f)
        // 負値・NaNは0に潰す
        assertEquals(0f, Logic.effectiveGain(-1f, 1f, 1f), 0f)
        assertEquals(0f, Logic.effectiveGain(Float.NaN, 1f, 1f), 0f)
        assertEquals(0f, Logic.effectiveGain(1f, Float.NaN, 1f), 0f)
    }
    @Test fun dbToGainNeverAmplifies() {
        assertEquals(1f, Logic.dbToGain(0), 0f)
        assertEquals(1f, Logic.dbToGain(6), 0f) // 正のdBも1.0（増幅しない）
        assertEquals(0.001f, Logic.dbToGain(-60), 0.0001f)
        assertEquals(0.0316f, Logic.dbToGain(-30), 0.001f)
    }
    @Test fun volumeStepRespectsCap() {
        assertEquals(7, Logic.volumeStep(6, 1, 15, 50)) // cap50% = 7 が上限
        assertEquals(7, Logic.volumeStep(7, 1, 15, 50)) // 上限を超えない
        assertEquals(0, Logic.volumeStep(0, -1, 15, 100)) // 下限0
        assertEquals(15, Logic.volumeStep(14, 1, 15, 100))
        assertEquals(0, Logic.volumeStep(5, -1, 15, 0)) // cap0%は常に0
    }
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
    @Test fun updateNoticeMatchesChangelog() {
        // 公開時にGitHub Release本文へ入れる内容（RELEASE_NOTES.md）が
        // CHANGELOG.md の最新版項目と対応していること。
        // 更新内容ダイアログはGitHub本文を表示するため、本文の更新し忘れをここで縛る。
        // テスト実行時の作業ディレクトリはモジュール直下（app/）想定だが、
        // リポジトリ直下から実行される場合にも対応するため両方探す。
        fun readAny(candidates: List<String>): String = candidates.firstNotNullOfOrNull { p ->
            val f = java.io.File(p)
            if (f.exists()) f.readText() else null
        } ?: throw AssertionError("ファイルが見つかりません: $candidates")
        val changelog = readAny(listOf("CHANGELOG.md", "../CHANGELOG.md", "app/CHANGELOG.md"))
        val notes = readAny(listOf("RELEASE_NOTES.md", "../RELEASE_NOTES.md", "app/RELEASE_NOTES.md"))
        val noteItems = notes.lines().filter { it.startsWith("- ") }.map { it.removePrefix("- ") }
        // RELEASE_NOTES は最新版の項目（先頭の数項目）から始まる前提で、先頭側と対応を見る。
        // 全項目数がCHANGELOG最新版より多い（過去項目を含む）場合は先頭分だけ切り出す。
        val latest = Logic.latestChangelogItems(changelog)
        val headItems = noteItems.take(latest.size)
        assertEquals(true, Logic.updateNoticeMatches(changelog, headItems))
        // 予備文面は取得失敗の案内であり、版の変更項目ではないこと
        assertEquals(true, Logic.updateNoticeFallback.contains("取得できませんでした"))
        assertEquals(true, Logic.updateNoticeFallback.contains("再取得"))
    }
    @Test fun updateNoticeGuardRejectsStaleText() {
        // 別版の内容（旧項目のまま）なら対応チェックが落ちること。
        // ガード自体が壊れて常時通過しないための反証テスト。
        val items = listOf("DAC direct出力時のノイズの一部要因を直しました", "本体の音量ボタンからも音量を変更できるようにしました")
        val changelog = "# 更新履歴\n## 0.4.2-beta (versionCode 8)\n" +
            items.joinToString("\n") { "- $it" } + "\n## 0.4.1-beta\n- 旧項目\n"
        assertEquals(true, Logic.updateNoticeMatches(changelog, items))
        val stale = listOf(
            "マイリスト（自分で作るリスト）をCSVで書き出し／取り込みできるようになりました。マイリストの「リスト」タブから使えます。項目は リスト名・曲名・アーティスト・アルバム・ファイル名・場所・曲ID です。取り込みでは既存のリストを上書きせず、新しい曲だけ末尾に追加します",
            "タブを横にスワイプしたあと、画面が再読み込みされるようなアニメーションが出ないようにしました（指に追従する横移動はそのままです）"
        )
        assertEquals(false, Logic.updateNoticeMatches(changelog, stale))
        assertEquals(false, Logic.updateNoticeMatches(changelog, items.dropLast(1)))
        assertEquals(emptyList<String>(), Logic.latestChangelogItems("項目なし"))
    }
    @Test fun releaseBodyForMatchesInstalledTag() {
        val releases = listOf(
            "v0.4.1-beta" to "## Auralis 0.4.1-beta\n- 旧項目",
            "v0.4.2-beta" to "## Auralis 0.4.2-beta\n- 新項目",
            "v0.4.3-beta" to null
        )
        // インストール中の版に対応する本文を選ぶ（プレリリース含む）
        assertEquals(true, Logic.releaseBodyFor("0.4.2-beta", releases)!!.contains("新項目"))
        assertEquals(true, Logic.releaseBodyFor("0.4.1-beta", releases)!!.contains("旧項目"))
        // "v" の有無・大文字小文字は無視する
        assertEquals(true, Logic.releaseBodyFor("V0.4.2-BETA", releases)!!.contains("新項目"))
        // 本文なし・該当タグなし・空の版名では null（予備文面にフォールバック）
        assertEquals(null, Logic.releaseBodyFor("0.4.3-beta", releases))
        assertEquals(null, Logic.releaseBodyFor("9.9.9-beta", releases))
        assertEquals(null, Logic.releaseBodyFor("", releases))
        assertEquals(null, Logic.releaseBodyFor("0.4.2-beta", listOf("v0.4.2-beta" to "  ")))
    }
    @Test fun noticeBodyTextStripsMarkdown() {
        val body = "## Auralis 0.4.2-beta\n\n- 修正: **太字** と `code` と [リンク](https://example.com) です\n![画像](https://example.com/x.png)\n\n\n次の行"
        val out = Logic.noticeBodyText(body)
        assertEquals(false, out.contains("##"))
        assertEquals(false, out.contains("**"))
        assertEquals(false, out.contains("`"))
        assertEquals(false, out.contains("!["))
        assertEquals(false, out.contains("https://example.com)"))
        assertEquals(true, out.contains("リンク"))
        assertEquals(true, out.contains("Auralis 0.4.2-beta"))
        assertEquals(false, out.contains("\n\n\n"))
        // 長すぎる本文は省略表示で切る
        val long = Logic.noticeBodyText("あ".repeat(5000))
        assertEquals(true, long.length <= 4100)
        assertEquals(true, long.contains("続きはGitHub"))
    }
    @Test fun noticeRecordsOnlyWhenFetched() {
        // 取得中は何も表示しない。取得が終わるまでダイアログを描画しない。
        assertEquals(false, Logic.noticeShouldShow(Logic.NoticeState.Loading))
        // 取得成功（本文あり）で初めて表示し、表示済みとして記録する
        val ready = Logic.noticeStateOf("## Auralis 0.4.2-beta\n- 項目")
        assertEquals(true, ready is Logic.NoticeState.Ready)
        assertEquals(true, Logic.noticeShouldShow(ready))
        assertEquals(true, Logic.noticeShouldRecord(ready))
        // 取得失敗（null・空・空白）では失敗案内を表示するが、表示済みにはしない（次回取り直す）
        for (bad in listOf<String?>(null, "", "   ")) {
            val failed = Logic.noticeStateOf(bad)
            assertEquals(true, failed is Logic.NoticeState.Failed)
            assertEquals(true, Logic.noticeShouldShow(failed))
            assertEquals(false, Logic.noticeShouldRecord(failed))
        }
        // 取得中（Loading）は表示も記録もしない。途中で終了しても記録されない
        assertEquals(false, Logic.noticeShouldRecord(Logic.NoticeState.Loading))
    }
    @Test fun dailyCheckSameDaySkips() {
        // 同じ日付で確認済みなら二度確認しない（起動・再開・日付変更のどの経路でも）
        assertEquals(true, Logic.updateCheckedOn("2026-12-31", "2026-12-31"))
        assertEquals(false, Logic.shouldDailyUpdateCheck(true, "2026-12-31", "2026-12-31"))
        // 記録なし・空は未確認として確認する
        assertEquals(false, Logic.updateCheckedOn(null, "2026-12-31"))
        assertEquals(false, Logic.updateCheckedOn("", "2026-12-31"))
        assertEquals(true, Logic.shouldDailyUpdateCheck(true, null, "2026-12-31"))
    }
    @Test fun dailyCheckNextDayRechecks() {
        // 前日23時台に確認済みでも、日付が変われば改めて確認する（24時間スロットルとは別）
        assertEquals(false, Logic.updateCheckedOn("2026-12-31", "2027-01-01"))
        assertEquals(true, Logic.shouldDailyUpdateCheck(true, "2026-12-31", "2027-01-01"))
        // 1週間前でも未確認日として確認する
        assertEquals(true, Logic.shouldDailyUpdateCheck(true, "2026-12-24", "2026-12-31"))
    }
    @Test fun dailyCheckRespectsOffSetting() {
        // 設定で自動確認が OFF のときは、日付変更時も含めて確認しない
        assertEquals(false, Logic.shouldDailyUpdateCheck(false, null, "2026-12-31"))
        assertEquals(false, Logic.shouldDailyUpdateCheck(false, "2026-12-30", "2026-12-31"))
    }
    @Test fun dailyCheckFailureRetriesSameDay() {
        // 失敗した日は「確認済み」として記録しない設計を縛る：
        // 記録が残らなければ（null のまま）同日中でも shouldDailyUpdateCheck は true のまま。
        // つまり次回起動・再開・日付変更ブロードキャストで再試行できる。
        val today = "2026-12-31"
        assertEquals(true, Logic.shouldDailyUpdateCheck(true, null, today))
        // 成功したときだけ記録される（記録後は同日中はもう確認しない）
        assertEquals(false, Logic.shouldDailyUpdateCheck(true, today, today))
    }
    @Test fun localDateKeyUsesZone() {
        // 2026-12-31T15:00:00Z は Tokyo では 2027-01-01 00:00ちょうど、UTC では 2026-12-31
        val epoch = java.time.Instant.parse("2026-12-31T15:00:00Z").toEpochMilli()
        assertEquals("2027-01-01", Logic.localDateKey(epoch, "Asia/Tokyo"))
        assertEquals("2026-12-31", Logic.localDateKey(epoch, "UTC"))
        // 1ミリ秒前は Tokyo ではまだ前日
        assertEquals("2026-12-31", Logic.localDateKey(epoch - 1, "Asia/Tokyo"))
        // 不正な zoneId でも例外にならず、システム既定へフォールバックする
        val fallback = Logic.localDateKey(epoch, "Not/AZone")
        assertEquals(true, fallback.matches(Regex("\\d{4}-\\d{2}-\\d{2}")))
        // null でも例外にならない
        assertEquals(true, Logic.localDateKey(epoch, null).matches(Regex("\\d{4}-\\d{2}-\\d{2}")))
    }
    @Test fun localDateKeyMidnightBoundary() {
        // 深夜0時ちょうどは新しい日付。0時直前は前日のまま。
        val tokyoMidnight = java.time.Instant.parse("2026-12-31T15:00:00Z").toEpochMilli() // 2027-01-01 00:00 Tokyo
        assertEquals("2026-12-31", Logic.localDateKey(tokyoMidnight - 1, "Asia/Tokyo"))
        assertEquals("2027-01-01", Logic.localDateKey(tokyoMidnight, "Asia/Tokyo"))
        assertEquals("2027-01-01", Logic.localDateKey(tokyoMidnight + 1, "Asia/Tokyo"))
        // 前日確認済み（2026-12-31）でも 0時を過ぎれば再確認対象になる
        val today = Logic.localDateKey(tokyoMidnight, "Asia/Tokyo")
        assertEquals(true, Logic.shouldDailyUpdateCheck(true, "2026-12-31", today))
    }
    @Test fun floatAndPeqFollowDirectAndUsbSafety() {
        // usb=OFF のときは direct=ON でも float 出力を有効化しない（標準出力の爆音・ノイズ防止）
        assertEquals(false, Logic.enableFloatOutput(floatPref = false, directPref = true, usbPref = false))
        assertEquals(true, Logic.enableFloatOutput(floatPref = false, directPref = true, usbPref = true))
        assertEquals(true, Logic.enableFloatOutput(floatPref = true, directPref = false, usbPref = false))
        assertEquals(false, Logic.enableFloatOutput(floatPref = false, directPref = false, usbPref = false))
        // PEQ は direct=ON または float 出力有効時にバイパスする
        assertEquals(true, Logic.bypassPeq(floatPref = false, directPref = true, usbPref = false))
        assertEquals(true, Logic.bypassPeq(floatPref = true, directPref = false, usbPref = false))
        assertEquals(true, Logic.bypassPeq(floatPref = false, directPref = true, usbPref = true))
        assertEquals(false, Logic.bypassPeq(floatPref = false, directPref = false, usbPref = false))
    }
    @Test fun dsdCodecAndArgsUseValidEncoder() {
        assertEquals("pcm_s32le", Logic.DSD_PCM_CODEC)
        assertEquals(listOf("-y", "-i", "in.dsf", "-vn", "-c:a", "pcm_s32le", "out.wav"),
            Logic.dsdConvertArgs("in.dsf", "out.wav", dst = false))
        assertEquals(listOf("-y", "-i", "in.dff", "-vn", "-c:a", "pcm_s32le", "-ar", "176400", "out.wav"),
            Logic.dsdConvertArgs("in.dff", "out.wav", dst = true))
    }
    @Test fun staleDsdTempCleanup() {
        assertEquals(true, Logic.isStaleDsdTemp("pcm32_tmp_1.wav", 3_600_001L))
        assertEquals(true, Logic.isStaleDsdTemp("pcm32_in_abc.dsf", 4_000_000L))
        assertEquals(false, Logic.isStaleDsdTemp("pcm32_tmp_1.wav", 3_600_000L))
        assertEquals(false, Logic.isStaleDsdTemp("other_file.wav", 9_999_999L))
    }
    @Test fun pendingUpdateRespectsNotifiedAndSnooze() {
        val now = 1_000_000L
        assertEquals(true, Logic.shouldRecordPendingUpdate("v0.5.0", "", "", 0L, now))
        assertEquals(false, Logic.shouldRecordPendingUpdate(null, "", "", 0L, now))
        assertEquals(false, Logic.shouldRecordPendingUpdate("", "", "", 0L, now))
        assertEquals(false, Logic.shouldRecordPendingUpdate("v0.5.0", "v0.5.0", "", 0L, now))
        assertEquals(false, Logic.shouldRecordPendingUpdate("v0.5.0", "", "v0.5.0", now + 1000L, now))
        assertEquals(true, Logic.shouldRecordPendingUpdate("v0.5.0", "", "v0.5.0", now - 1L, now))
    }
    @Test fun cleanPlaylistKeysHandlesDoublePrefix() {
        val keys = listOf("fav", "pl:pl:Rock", "pl:Jazz", "pl:Keep")
        assertEquals(listOf("pl:pl:Rock", "pl:Jazz"), Logic.cleanPlaylistKeys(keys, setOf("Rock", "Jazz")))
    }
    @Test fun trimProbeCacheCapsSizeAndKeepsNewKey() {
        val base = (1..505).map { "k$it|1" }.toSet()
        val trimmed = Logic.trimProbeCache(base, "new|9", maxSize = 500)
        assertEquals(500, trimmed.size)
        assertEquals(true, "new|9" in trimmed)
        assertEquals(emptySet<String>(), Logic.trimProbeCache(base, "x|1", maxSize = 0))
        val unchanged = setOf("a|1", "b|1")
        assertEquals(unchanged, Logic.trimProbeCache(unchanged, "a|1", maxSize = 500))
    }
    @Test fun audioExtensionAndMediaStoreIdParsing() {
        assertEquals("flac", Logic.audioExtensionOf("file:///a/b.FLAC?x=1#frag"))
        assertEquals("mp3", Logic.audioExtensionOf("/sdcard/song.mp3"))
        assertEquals("", Logic.audioExtensionOf("file:///a/b/noext"))
        assertEquals(1234L, Logic.parseMediaStoreId("1234"))
        assertEquals(5678L, Logic.parseMediaStoreId("v5678"))
        assertEquals(null, Logic.parseMediaStoreId("content://x/1"))
        assertEquals(null, Logic.parseMediaStoreId(""))
    }
    @Test fun updateNoticeAvoidsFirstRunOverlap() {
        assertEquals(false, Logic.shouldShowUpdateNotice("0.4.5-beta", "0.4.4-beta", "0.4.4-beta", firstRunShowing = true))
        assertEquals(true, Logic.shouldShowUpdateNotice("0.4.5-beta", "0.4.4-beta", "0.4.4-beta", firstRunShowing = false))
        assertEquals(false, Logic.shouldShowUpdateNotice("0.4.5-beta", "0.4.5-beta", "0.4.4-beta", firstRunShowing = false))
        assertEquals(true, Logic.shouldShowUpdateNotice("0.4.5-beta", null, "0.4.4-beta", firstRunShowing = false))
        assertEquals(false, Logic.shouldShowUpdateNotice("0.4.5-beta", null, null, firstRunShowing = false))
    }
    @Test fun usbMuteFlushAndDbStepRespectCap() {
        assertEquals(true, Logic.shouldFlushOnMute(isDsd = false, usbDb = -60, alreadyMuted = false))
        assertEquals(false, Logic.shouldFlushOnMute(isDsd = false, usbDb = -60, alreadyMuted = true))
        assertEquals(false, Logic.shouldFlushOnMute(isDsd = true, usbDb = -60, alreadyMuted = false))
        assertEquals(false, Logic.shouldFlushOnMute(isDsd = false, usbDb = -57, alreadyMuted = false))
        assertEquals(0, Logic.usbDbStep(-2, 1, 100))
        assertEquals(-60, Logic.usbDbStep(-59, -1, 100))
        assertEquals(-60, Logic.usbDbStep(-10, 1, 0))
        // cap 50% -> ceilingDb 約 -6dB。これを超えて上げられない
        assertEquals(-6, Logic.usbDbStep(-6, 1, 50))
        assertEquals(-6, Logic.usbDbStep(-7, 1, 50))
        // usbDbCap / clampUsbDb 境界値検証（0/50/100、負値・超過値含む）
        assertEquals(-60, Logic.usbDbCap(-10))
        assertEquals(-60, Logic.usbDbCap(0))
        assertEquals(-40, Logic.usbDbCap(1))
        assertEquals(-20, Logic.usbDbCap(10))
        assertEquals(-6, Logic.usbDbCap(50))
        assertEquals(0, Logic.usbDbCap(100))
        assertEquals(0, Logic.usbDbCap(150))
        assertEquals(-60, Logic.clampUsbDb(0, -10))
        assertEquals(-60, Logic.clampUsbDb(-30, 0))
        assertEquals(-6, Logic.clampUsbDb(0, 50))
        assertEquals(-6, Logic.clampUsbDb(-3, 50))
        assertEquals(-30, Logic.clampUsbDb(-30, 50))
        assertEquals(-60, Logic.clampUsbDb(-70, 50))
        assertEquals(0, Logic.clampUsbDb(5, 100))
        assertEquals(0, Logic.clampUsbDb(10, 150))
        assertEquals(-60, Logic.clampUsbDb(-65, 100))
    }
    @Test fun pickApkAssetPrefersMatchingAbiAndFallsBackToUniversal() {
        val assets = listOf(
            "Auralis-0.4.8-beta-arm64-v8a.apk",
            "Auralis-0.4.8-beta-armeabi-v7a.apk",
            "Auralis-0.4.8-beta-x86.apk",
            "Auralis-0.4.8-beta-x86_64.apk",
            "Auralis-0.4.8-beta.apk",
            "Auralis-0.4.8-beta-source.zip",
            "SHA256SUMS.txt",
        )
        assertEquals("Auralis-0.4.8-beta-arm64-v8a.apk", Logic.pickApkAssetName(listOf("arm64-v8a", "armeabi-v7a"), assets))
        assertEquals("Auralis-0.4.8-beta-armeabi-v7a.apk", Logic.pickApkAssetName(listOf("armeabi-v7a", "armeabi"), assets))
        assertEquals("Auralis-0.4.8-beta-x86_64.apk", Logic.pickApkAssetName(listOf("x86_64", "x86"), assets))
        assertEquals("Auralis-0.4.8-beta-x86.apk", Logic.pickApkAssetName(listOf("x86"), assets))
        assertEquals("Auralis-0.4.8-beta.apk", Logic.pickApkAssetName(listOf("riscv64"), assets))
        // 非対応 ABI 専用 APK しかない場合は null（誤ダウンロード防止）
        assertEquals(null, Logic.pickApkAssetName(listOf("armeabi-v7a"), listOf("Auralis-0.4.8-beta-arm64-v8a.apk")))
        // ユニバーサル単独配布（0.5-beta）
        assertEquals("Auralis-0.5-beta.apk", Logic.pickApkAssetName(listOf("arm64-v8a"), listOf("Auralis-0.5-beta.apk")))
    }
    @Test fun audioFocusAndPcmBufferFollowBgCoexistenceSettings() {
        // 既定（ignoreFocus=false）では AudioFocus を扱う（従来どおり）。ON のときだけ無視する。
        assertEquals(true, Logic.handleAudioFocus(ignoreFocus = false))
        assertEquals(false, Logic.handleAudioFocus(ignoreFocus = true))
        // PCMバッファ長：既定はBG音切れ対策で 500–1,500ms、bigBuf 時は 2,000ms
        assertEquals(500_000 to 1_500_000, Logic.pcmBufferUs(bigBuf = false))
        assertEquals(2_000_000 to 2_000_000, Logic.pcmBufferUs(bigBuf = true))
        // 0.5-beta は 0.4.6-beta / 0.4.7-beta より新しい版と判定されること
        assertEquals(true, Logic.isNewer("0.5-beta", "0.4.6-beta"))
        assertEquals(true, Logic.isNewer("0.5-beta", "0.4.7-beta"))
        assertEquals(true, Logic.isNewer("0.5.1-beta", "0.5-beta"))
        assertEquals("Auralis-0.5.1-beta.apk", Logic.pickApkAssetName(listOf("arm64-v8a"), listOf("Auralis-0.5.1-beta.apk")))
    }
    @Test fun sidePaneLayoutAndEmbeddedArtSize() {
        // 狭い縦画面ではワイド表示にならず、表示縮小や横向きでは右ペインに拡大再生画面を常設表示する
        assertEquals(false, Logic.showSidePlayer(412, 915))
        assertEquals(true, Logic.showSidePlayer(600, 915))
        assertEquals(true, Logic.showSidePlayer(915, 412))
        assertEquals(280, Logic.sidePaneWidthDp(600))
        assertEquals(366, Logic.sidePaneWidthDp(915))
        assertEquals(420, Logic.sidePaneWidthDp(1400))
        // 最小幅(600dp等)でも右ペイン内側幅からトランスポート5ボタン合計幅が溢れないこと
        for (w in listOf(560, 600, 640, 650, 720, 840, 915, 1024, 1400)) {
            val pane = Logic.sidePaneWidthDp(w)
            val compact = pane < 340
            val needed = Logic.transportRowWidthDp(compact)
            assertEquals("overflow normal w=$w pane=$pane need=$needed", true, needed <= Logic.sidePaneInnerWidthDp(pane, compactHeight = false))
            assertEquals("overflow short w=$w pane=$pane need=$needed", true, needed <= Logic.sidePaneInnerWidthDp(pane, compactHeight = true))
        }
        // ジャケットサイズは右ペイン幅(-32dp)と画面高さ(38%)の小さい方を [120, 320] に収める
        assertEquals(228, Logic.embeddedPlayerArtSize(260, 915))
        assertEquals(156, Logic.embeddedPlayerArtSize(366, 412))
        assertEquals(120, Logic.embeddedPlayerArtSize(100, 200))
        assertEquals(320, Logic.embeddedPlayerArtSize(420, 1200))
    }
    @Test fun notifPlayingMatchesPlayWhenReadyAndEndedState() {
        assertEquals(true, Logic.notifPlaying(playWhenReady = true, playbackState = 3)) // STATE_READY
        assertEquals(true, Logic.notifPlaying(playWhenReady = true, playbackState = 2)) // STATE_BUFFERING
        assertEquals(false, Logic.notifPlaying(playWhenReady = false, playbackState = 3))
        assertEquals(false, Logic.notifPlaying(playWhenReady = true, playbackState = 4)) // STATE_ENDED
        assertEquals(false, Logic.notifPlaying(playWhenReady = false, playbackState = 1)) // STATE_IDLE
    }
    @Test fun updateRateLimitDetectionCooldownAndMessages() {
        val now = 1_700_000_000_000L
        assertEquals(true, Logic.isRateLimitResponse(429, null, null))
        assertEquals(true, Logic.isRateLimitResponse(403, "0", null))
        assertEquals(true, Logic.isRateLimitResponse(403, "50", "120"))
        assertEquals(true, Logic.isRateLimitResponse(403, null, null, "API rate limit exceeded"))
        assertEquals(false, Logic.isRateLimitResponse(403, "50", null, "Forbidden"))
        assertEquals(false, Logic.isRateLimitResponse(500, "0", null))

        // Retry-After 優先、上限2時間
        assertEquals(now + 120_000L, Logic.rateLimitResetEpochMs(now, "9999999999", "120"))
        assertEquals(now + 2L * 3_600_000L, Logic.rateLimitResetEpochMs(now, null, "999999"))
        val resetSec = ((now + 600_000L) / 1000L).toString()
        assertEquals(now + 600_000L, Logic.rateLimitResetEpochMs(now, resetSec, null))
        assertEquals(null, Logic.rateLimitResetEpochMs(now, ((now - 60_000L) / 1000L).toString(), null))

        assertEquals("公開されたリリースがありません", Logic.httpErrorMessage(404, null, null, now))
        assertEquals("GitHubのアクセス制限中です（約10分後に再試行できます）", Logic.httpErrorMessage(403, "0", now + 600_000L, now))
        assertEquals("GitHubのアクセス制限中です（しばらく待ってから再試行してください）", Logic.httpErrorMessage(429, null, null, now))
        assertEquals("GitHubに接続できませんでした（HTTP 403）", Logic.httpErrorMessage(403, "55", null, now))
        assertEquals("HTTP 502", Logic.httpErrorMessage(502, null, null, now))

        assertEquals(true, Logic.isUpdateCooldownActive(now + 1, now))
        assertEquals(false, Logic.isUpdateCooldownActive(now, now))
        assertEquals(false, Logic.isUpdateCooldownActive(now - 1, now))
    }
    @Test fun atomFeedAndSha256SumsParsingAndSafetyGuards() {
        val sampleAtom = """
            <feed>
              <entry>
                <link rel="alternate" type="text/html" href="https://github.com/mahirugame/auralis/releases/tag/v0.5.1-beta"/>
                <content type="html">&lt;h2&gt;Auralis 0.5.1-beta&lt;/h2&gt;&lt;ul&gt;&lt;li&gt;修正: 音量バー &amp;amp; 通知&lt;/li&gt;&lt;/ul&gt;</content>
              </entry>
              <entry>
                <link rel="alternate" type="text/html" href="https://github.com/mahirugame/auralis/releases/tag/v0.5.0"/>
                <content type="html">&lt;p&gt;安定版&lt;/p&gt;</content>
              </entry>
              <entry>
                <link rel="alternate" type="text/html" href="https://github.com/mahirugame/auralis/releases/tag/../bad"/>
                <content type="html">&lt;p&gt;危険&lt;/p&gt;</content>
              </entry>
            </feed>
        """.trimIndent()
        assertEquals(listOf("v0.5.1-beta", "v0.5.0"), Logic.atomReleaseTags(sampleAtom))
        assertEquals(true, Logic.isPrereleaseTag("v0.5.1-beta"))
        assertEquals(true, Logic.isPrereleaseTag("v1.0-rc.1"))
        assertEquals(false, Logic.isPrereleaseTag("v0.5.0"))
        assertEquals(false, Logic.isSafeReleaseTag("../evil"))
        assertEquals(true, Logic.isSafeApkAssetName("Auralis-0.5.1-beta.apk"))
        assertEquals(false, Logic.isSafeApkAssetName("../Auralis.apk"))
        assertEquals(false, Logic.isSafeApkAssetName("sub/Auralis.apk"))

        val body = Logic.atomReleaseBodyFor("0.5.1-beta", sampleAtom)!!
        assertEquals(true, body.contains("Auralis 0.5.1-beta"))
        assertEquals(true, body.contains("修正: 音量バー & 通知"))
        assertEquals(null, Logic.atomReleaseBodyFor("9.9.9", sampleAtom))

        val sums = """
            9db4862b4750fdecb2dfcd11846d157b0dec67ae81e9efc8656c67b39a8de52c  Auralis-0.5-beta.apk
            0c10184a4c96341dcb36e1157d9dba2843c8d2e2f115743f442b6b4698c64173  Auralis-0.5-beta-source.zip
            AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA *./Auralis-0.5.1-beta-arm64-v8a.apk
            BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB  ../bad.apk
        """.trimIndent()
        val parsed = Logic.parseSha256SumsApks(sums)
        assertEquals(2, parsed.size)
        assertEquals("Auralis-0.5-beta.apk" to "9db4862b4750fdecb2dfcd11846d157b0dec67ae81e9efc8656c67b39a8de52c", parsed[0])
        assertEquals("Auralis-0.5.1-beta-arm64-v8a.apk" to "a".repeat(64), parsed[1])

        // beta=true なら v0.5.1-beta を選び SHA-256 を取得できる
        val (foundBeta, okBeta) = Updater.checkViaAtom(
            installed = "0.5-beta", beta = true, supportedAbis = listOf("arm64-v8a"),
            atomXml = sampleAtom, webBase = "https://github.com/mahirugame/auralis"
        ) { url ->
            if (url.endsWith("v0.5.1-beta/SHA256SUMS.txt"))
                "1111111111111111111111111111111111111111111111111111111111111111  Auralis-0.5.1-beta.apk\n"
            else null
        }
        assertEquals(true, okBeta)
        assertEquals("v0.5.1-beta", foundBeta?.tag)
        assertEquals("Auralis-0.5.1-beta.apk", foundBeta?.name)
        assertEquals("https://github.com/mahirugame/auralis/releases/download/v0.5.1-beta/Auralis-0.5.1-beta.apk", foundBeta?.url)
        assertEquals("1".repeat(64), foundBeta?.sha256)

        // beta=false なら prerelease タグを飛ばし、安定版が古ければ null (verified=true)
        val (foundStable, okStable) = Updater.checkViaAtom(
            installed = "0.5.0", beta = false, supportedAbis = listOf("arm64-v8a"),
            atomXml = sampleAtom, webBase = "https://github.com/mahirugame/auralis"
        ) { _ -> throw AssertionError("安定版候補が無いのに SHA256SUMS.txt を叩いてはいけない") }
        assertEquals(true, okStable)
        assertEquals(null, foundStable)

        // 新タグの SHA256SUMS.txt が取得できないときは verified=false（API 副経路へフォールバック）
        val (_, okMissing) = Updater.checkViaAtom(
            installed = "0.5-beta", beta = true, supportedAbis = listOf("arm64-v8a"),
            atomXml = sampleAtom, webBase = "https://github.com/mahirugame/auralis"
        ) { _ -> null }
        assertEquals(false, okMissing)
    }
    @Test fun updaterEtag304And403429OverLocalHttp() {
        val seenIfNoneMatch = java.util.concurrent.CopyOnWriteArrayList<String?>()
        val seenAccept = java.util.concurrent.CopyOnWriteArrayList<String?>()
        val seenUa = java.util.concurrent.CopyOnWriteArrayList<String?>()
        val mode = java.util.concurrent.atomic.AtomicReference("200")
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        val server = java.net.ServerSocket(0, 16, java.net.InetAddress.getByName("127.0.0.1"))
        val thread = Thread {
            while (running.get()) {
                val sock = try { server.accept() } catch (_: Exception) { break }
                sock.use { s ->
                    val reader = s.getInputStream().bufferedReader(Charsets.US_ASCII)
                    reader.readLine() ?: return@use
                    val headers = HashMap<String, String>()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        val idx = line.indexOf(':')
                        if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                    }
                    seenIfNoneMatch.add(headers["if-none-match"])
                    seenAccept.add(headers["accept"])
                    seenUa.add(headers["user-agent"])
                    val out = s.getOutputStream()
                    fun send(status: String, extraHeaders: List<String>, body: ByteArray = ByteArray(0)) {
                        val sb = StringBuilder("HTTP/1.1 $status\r\n")
                        extraHeaders.forEach { sb.append(it).append("\r\n") }
                        if (body.isNotEmpty()) sb.append("Content-Length: ${body.size}\r\n")
                        sb.append("Connection: close\r\n\r\n")
                        out.write(sb.toString().toByteArray(Charsets.US_ASCII))
                        if (body.isNotEmpty()) out.write(body)
                        out.flush()
                    }
                    when (mode.get()) {
                        "200" -> send("200 OK", listOf("ETag: \"etag-1\""), "[]".toByteArray())
                        "304" -> send("304 Not Modified", listOf("ETag: \"etag-1\""))
                        "403-limit" -> send(
                            "403 Forbidden",
                            listOf(
                                "X-RateLimit-Remaining: 0",
                                "X-RateLimit-Reset: ${(System.currentTimeMillis() + 600_000L) / 1000L}"
                            ),
                            "{\"message\":\"API rate limit exceeded\"}".toByteArray()
                        )
                        "429" -> send("429 Too Many Requests", listOf("Retry-After: 180"), "too many".toByteArray())
                        "redirect-evil" -> send("302 Found", listOf("Location: https://evil.example.com/payload.apk"))
                        "redirect-loop" -> send("302 Found", listOf("Location: http://127.0.0.1:${server.localPort}/loop"))
                        "redirect-ok" -> send("302 Found", listOf("Location: /final"))
                        "oversize" -> send("200 OK", listOf("Content-Length: 99999999"), ByteArray(0))
                        else -> send("404 Not Found", emptyList())
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        try {
            val url = "http://127.0.0.1:${server.localPort}/releases"
            // 1) 200 OK で ETag とヘッダー取得
            val r1 = Updater.fetchJsonWithEtag(url, "Auralis/0.5.1-beta", null, null, allowLocalHttp = true)
            assertEquals("[]", r1.body)
            assertEquals("\"etag-1\"", r1.etag)
            assertEquals(false, r1.fromNotModified)
            assertEquals("application/vnd.github+json", seenAccept.last())
            assertEquals("Auralis/0.5.1-beta", seenUa.last())
            // 2) 304 Not Modified で If-None-Match 送信 & キャッシュ本文返却
            mode.set("304")
            val r2 = Updater.fetchJsonWithEtag(url, "Auralis/0.5.1-beta", r1.etag, r1.body, allowLocalHttp = true)
            assertEquals("\"etag-1\"", seenIfNoneMatch.last())
            assertEquals(true, r2.fromNotModified)
            assertEquals("[]", r2.body)
            // 3) 403 レート制限は RateLimitException と日本語メッセージ
            mode.set("403-limit")
            val e403 = org.junit.Assert.assertThrows(Updater.RateLimitException::class.java) {
                Updater.fetchJsonWithEtag(url, "Auralis/0.5.1-beta", null, null, allowLocalHttp = true)
            }
            assertEquals(true, e403.message!!.contains("アクセス制限中"))
            assertEquals(true, e403.retryAtMs > System.currentTimeMillis())
            // 4) 429 Retry-After も RateLimitException と日本語メッセージ
            mode.set("429")
            val e429 = org.junit.Assert.assertThrows(Updater.RateLimitException::class.java) {
                Updater.fetchJsonWithEtag(url, "Auralis/0.5.1-beta", null, null, allowLocalHttp = true)
            }
            assertEquals(true, e429.message!!.contains("約3分後"))
            // 5) 404 は明確な案内
            mode.set("404")
            val e404 = org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                Updater.fetchJsonWithEtag(url, "Auralis/0.5.1-beta", null, null, allowLocalHttp = true)
            }
            assertEquals("公開されたリリースがありません", e404.message)
            // 6) allowLocalHttp=false では localhost HTTP を拒否する
            val eBlocked = org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                Updater.fetchJsonWithEtag(url, "Auralis/0.5.1-beta", null, null, allowLocalHttp = false)
            }
            assertEquals(true, eBlocked.message!!.contains("許可されていない接続先"))
            // 7) 許可外ホストへのリダイレクトを拒否する
            mode.set("redirect-evil")
            val eRedir = org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                Updater.fetchJsonWithEtag(url, "Auralis/0.5.1-beta", null, null, allowLocalHttp = true)
            }
            assertEquals(true, eRedir.message!!.contains("許可されていないリダイレクト先"))
            // 8) リダイレクトループを上限回数で止める
            mode.set("redirect-loop")
            val eLoop = org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                Updater.fetchJsonWithEtag(url, "Auralis/0.5.1-beta", null, null, allowLocalHttp = true)
            }
            assertEquals(true, eLoop.message!!.contains("リダイレクト回数が上限"))
            // 9) Content-Length 超過を拒否する
            mode.set("oversize")
            val eSize = org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                Updater.fetchJsonWithEtag(url, "Auralis/0.5.1-beta", null, null, allowLocalHttp = true, maxBytes = 1024)
            }
            assertEquals(true, eSize.message!!.contains("上限"))
        } finally {
            running.set(false)
            runCatching { server.close() }
            thread.join(2000)
        }
    }
    @Test fun artworkTrimActionLevels() {
        assertEquals(0, Logic.artworkTrimAction(0))
        assertEquals(1, Logic.artworkTrimAction(5))  // TRIM_MEMORY_RUNNING_MODERATE
        assertEquals(1, Logic.artworkTrimAction(20)) // TRIM_MEMORY_UI_HIDDEN
        assertEquals(2, Logic.artworkTrimAction(10)) // TRIM_MEMORY_RUNNING_LOW
        assertEquals(2, Logic.artworkTrimAction(15)) // TRIM_MEMORY_RUNNING_CRITICAL
        assertEquals(2, Logic.artworkTrimAction(40)) // TRIM_MEMORY_BACKGROUND
        assertEquals(2, Logic.artworkTrimAction(60)) // TRIM_MEMORY_MODERATE
        assertEquals(2, Logic.artworkTrimAction(80)) // TRIM_MEMORY_COMPLETE
    }
    @Test fun prefetchNextTriggersWithin12sWindowOnce() {
        assertEquals(false, Logic.shouldPrefetchNext(10_000L, 60_000L, "2", null))
        assertEquals(true, Logic.shouldPrefetchNext(48_000L, 60_000L, "2", null))
        assertEquals(true, Logic.shouldPrefetchNext(55_000L, 60_000L, "2", "1"))
        assertEquals(false, Logic.shouldPrefetchNext(55_000L, 60_000L, "2", "2"))
        assertEquals(false, Logic.shouldPrefetchNext(5_000L, 8_000L, "2", null))
        assertEquals(false, Logic.shouldPrefetchNext(55_000L, 60_000L, null, null))
        assertEquals(false, Logic.shouldPrefetchNext(61_000L, 60_000L, "2", null))
        // 低メモリ抑制中は残り12秒以内でもプリフェッチしない
        assertEquals(false, Logic.shouldPrefetchNext(55_000L, 60_000L, "2", null, lowMemorySuppressed = true))
        assertEquals(true, Logic.isPrefetchSuppressedByMemory(lowMemoryFlag = true, nowMs = 1_000L, suppressUntilMs = 0L))
        assertEquals(true, Logic.isPrefetchSuppressedByMemory(lowMemoryFlag = false, nowMs = 1_000L, suppressUntilMs = 61_000L))
        assertEquals(false, Logic.isPrefetchSuppressedByMemory(lowMemoryFlag = false, nowMs = 61_000L, suppressUntilMs = 61_000L))
        assertEquals(false, Logic.isPrefetchSuppressedByMemory(lowMemoryFlag = false, nowMs = 1_000L, suppressUntilMs = 0L))
    }
    @Test fun deferredDailyUpdateCheckLogic() {
        assertEquals(true, Logic.shouldRunDeferredOrDailyUpdateCheck(autoEnabled = true, deferred = true, lastCheckedDate = "2027-01-01", today = "2027-01-02"))
        assertEquals(false, Logic.shouldRunDeferredOrDailyUpdateCheck(autoEnabled = true, deferred = true, lastCheckedDate = "2027-01-02", today = "2027-01-02"))
        assertEquals(false, Logic.shouldRunDeferredOrDailyUpdateCheck(autoEnabled = false, deferred = true, lastCheckedDate = "2027-01-01", today = "2027-01-02"))
        assertEquals(true, Logic.shouldRunDeferredOrDailyUpdateCheck(autoEnabled = true, deferred = false, lastCheckedDate = "2027-01-01", today = "2027-01-02"))
        assertEquals(true, Logic.shouldClearDeferredUpdateFlag(autoEnabled = false, deferred = true, lastCheckedDate = "2027-01-01", today = "2027-01-02"))
        assertEquals(true, Logic.shouldClearDeferredUpdateFlag(autoEnabled = true, deferred = true, lastCheckedDate = "2027-01-02", today = "2027-01-02"))
        assertEquals(false, Logic.shouldClearDeferredUpdateFlag(autoEnabled = true, deferred = true, lastCheckedDate = "2027-01-01", today = "2027-01-02"))
        assertEquals(false, Logic.shouldClearDeferredUpdateFlag(autoEnabled = true, deferred = false, lastCheckedDate = "2027-01-02", today = "2027-01-02"))
    }
    @Test fun cacheTrimRespectsCountAndTotalBytes() {
        val entries = listOf(
            Triple("old.wav", 100L, 100L),
            Triple("mid.wav", 200L, 200L),
            Triple("new.wav", 300L, 250L),
            Triple("newest.wav", 400L, 300L)
        )
        assertEquals(listOf("mid.wav", "old.wav"), Logic.selectCacheFilesToDelete(entries, 2, 10_000L))
        assertEquals(listOf("mid.wav", "old.wav"), Logic.selectCacheFilesToDelete(entries, 10, 550L))
        assertEquals(listOf("new.wav", "mid.wav", "old.wav"), Logic.selectCacheFilesToDelete(entries, 10, 549L))
    }
    @Test fun oneLineErrorAndGameDiagLine() {
        assertEquals("不明なエラー", Logic.oneLineError(null))
        assertEquals("不明なエラー", Logic.oneLineError("  \n\t "))
        assertEquals("line1 line2", Logic.oneLineError("line1\n  line2\r\n"))
        val truncated = Logic.oneLineError("a".repeat(20), maxLen = 10)
        assertEquals(10, truncated.length)
        assertEquals(true, truncated.endsWith("…"))
        val diag = Logic.formatGameDiagLine("Android AudioTrack", 500, 1500, true, 2L, 3L, 1, "ERR\nTIMEOUT", usbUnderrunsRecent = 1L, atUnderrunsRecent = 0L)
        assertEquals(false, diag.contains('\n'))
        assertEquals(true, diag.contains("出力=Android AudioTrack"))
        assertEquals(true, diag.contains("buf=500-1500ms"))
        assertEquals(true, diag.contains("focus=無視"))
        assertEquals(true, diag.contains("ur直近(usb=1,at=0)"))
        assertEquals(true, diag.contains("ur累計(usb=2,at=3,切替・シーク含)"))
        assertEquals(true, diag.contains("reconnect=1"))
        assertEquals(true, diag.contains("err=ERR TIMEOUT"))
    }
    @Test fun atomTenEntryFallbackNewestFirstCooldownAndShaGuards() {
        // 10件すべてプレリリースの Atom: beta=false では API 副経路へフォールバック (verified=false + 失敗理由)
        val tenPrereleases = (10 downTo 1).joinToString("\n") { i ->
            """<entry><link rel="alternate" href="https://github.com/mahirugame/auralis/releases/tag/v0.6.$i-beta"/></entry>"""
        }
        val atom10 = "<feed>$tenPrereleases</feed>"
        var fetchedUrls = 0
        val out10 = Updater.checkViaAtomDetailed(
            installed = "0.5.0",
            beta = false,
            supportedAbis = listOf("arm64-v8a"),
            atomXml = atom10,
            webBase = "https://github.com/mahirugame/auralis"
        ) { _ ->
            fetchedUrls++
            null
        }
        assertEquals(0, fetchedUrls)
        assertEquals(null, out10.found)
        assertEquals(false, out10.verified)
        assertEquals(true, out10.failureReason!!.contains("10件"))

        // 9件以下なら安定版候補なしを verified=true として確定できる（APIを無駄に叩かない）
        val ninePrereleases = (9 downTo 1).joinToString("\n") { i ->
            """<entry><link rel="alternate" href="https://github.com/mahirugame/auralis/releases/tag/v0.6.$i-beta"/></entry>"""
        }
        val out9 = Updater.checkViaAtomDetailed(
            installed = "0.5.0",
            beta = false,
            supportedAbis = listOf("arm64-v8a"),
            atomXml = "<feed>$ninePrereleases</feed>",
            webBase = "https://github.com/mahirugame/auralis"
        ) { _ -> throw AssertionError("9件以下ならSHA256SUMSを叩かない") }
        assertEquals(true, out9.verified)
        assertEquals(null, out9.found)

        // 複数の新着があっても新しい順の先頭1件だけ SHA256SUMS.txt を取得して打ち切る & 失敗理由を保持
        val multiNew = """
            <feed>
              <entry><link rel="alternate" href="https://github.com/mahirugame/auralis/releases/tag/v0.5.2-beta"/></entry>
              <entry><link rel="alternate" href="https://github.com/mahirugame/auralis/releases/tag/v0.5.4-beta"/></entry>
              <entry><link rel="alternate" href="https://github.com/mahirugame/auralis/releases/tag/v0.5.3-beta"/></entry>
            </feed>
        """.trimIndent()
        val requested = mutableListOf<String>()
        val failOut = Updater.checkViaAtomDetailed(
            installed = "0.5.1-beta",
            beta = true,
            supportedAbis = listOf("arm64-v8a"),
            atomXml = multiNew,
            webBase = "https://github.com/mahirugame/auralis"
        ) { url ->
            requested.add(url)
            null
        }
        assertEquals(1, requested.size)
        assertEquals(true, requested[0].endsWith("/v0.5.4-beta/SHA256SUMS.txt"))
        assertEquals(false, failOut.verified)
        assertEquals(true, failOut.failureReason!!.contains("v0.5.4-beta"))

        // クールダウン中は RateLimitException を即座に投げる
        val now = 1_700_000_000_000L
        org.junit.Assert.assertThrows(Updater.RateLimitException::class.java) {
            Updater.checkCooldown(now + 60_000L, now)
        }
        Updater.checkCooldown(now - 1L, now) // 期限切れは通過

        // requireValidSha256 は null / 空 / 桁不足 / 非hex を拒否する
        assertEquals("a".repeat(64), Updater.requireValidSha256("A".repeat(64)))
        for (bad in listOf<String?>(null, "", "abc", "z".repeat(64))) {
            org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                Updater.requireValidSha256(bad)
            }
        }

        // readUtf8Limited は上限超過を拒否する
        assertEquals("hello", Updater.readUtf8Limited("hello".byteInputStream(), 5))
        org.junit.Assert.assertThrows(java.io.IOException::class.java) {
            Updater.readUtf8Limited("hello!".byteInputStream(), 5)
        }
    }
    @Test fun updateUrlAllowlistAndCacheHash() {
        assertEquals(true, Logic.isAllowedUpdateUrl("https://github.com/mahirugame/auralis/releases.atom"))
        assertEquals(true, Logic.isAllowedUpdateUrl("https://api.github.com/repos/mahirugame/auralis/releases"))
        assertEquals(true, Logic.isAllowedUpdateUrl("https://objects.githubusercontent.com/abc/file.apk"))
        assertEquals(true, Logic.isAllowedUpdateUrl("https://release-assets.githubusercontent.com/abc/file.apk"))
        assertEquals(false, Logic.isAllowedUpdateUrl("http://github.com/mahirugame/auralis/releases.atom"))
        assertEquals(false, Logic.isAllowedUpdateUrl("https://evil.com/github.com/auralis.apk"))
        assertEquals(false, Logic.isAllowedUpdateUrl("http://127.0.0.1:8080/releases", allowLocalHttp = false))
        assertEquals(true, Logic.isAllowedUpdateUrl("http://127.0.0.1:8080/releases", allowLocalHttp = true))

        val h1 = Logic.cacheHash("content://media/external/audio/media/1")
        val h2 = Logic.cacheHash("content://media/external/audio/media/2")
        assertEquals(24, h1.length)
        assertEquals(true, h1.matches(Regex("^[0-9a-f]{24}$")))
        assertEquals(false, h1 == h2)
    }
    @Test fun atomBodyHandlesNumericRefsNbspCdataAndPreservesEscapedAngles() {
        val atom = """
            <feed>
              <entry>
                <link rel="alternate" href="https://github.com/mahirugame/auralis/releases/tag/v0.5.2-beta"/>
                <content type="html">&lt;p&gt;A&amp;nbsp;B &amp;#12354; &amp;#x1F3B5; &amp;lt;tag&amp;gt; &amp;amp; end&lt;/p&gt;</content>
              </entry>
              <entry>
                <link rel="alternate" href="https://github.com/mahirugame/auralis/releases/tag/v0.5.3-beta"/>
                <content type="html"><![CDATA[<p>CDATA&nbsp;&lt;keep&gt;&amp; &#x41; &#66;</p>]]></content>
              </entry>
            </feed>
        """.trimIndent()
        val body2 = Logic.atomReleaseBodyFor("0.5.2-beta", atom)!!
        assertEquals("A B あ \uD83C\uDFB5 <tag> & end", body2)
        val body3 = Logic.atomReleaseBodyFor("0.5.3-beta", atom)!!
        assertEquals("CDATA <keep>& A B", body3)
    }
}
