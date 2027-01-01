package app.auralis

/** Androidに依存しない判定。単体テストの対象 */
object Logic {
    fun sampleSize(w: Int, h: Int, target: Int): Int {
        var n = 1
        while (target > 0 && minOf(w, h) / (n * 2) >= target) n *= 2
        return n
    }
    fun fileName(key: String) = java.security.MessageDigest.getInstance("SHA-256")
        .digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
    /** 残りは分単位に切り上げる */
    fun sleepLabel(leftMs: Long, slept: Boolean) = when {
        leftMs > 60_000 -> "スリープタイマー作動中：あと${(leftMs + 59_999) / 60_000}分で停止"
        leftMs > 0 -> "スリープタイマー作動中：あと1分未満で停止"
        slept -> "スリープタイマーで再生を停止しました"
        else -> "スリープタイマー：OFF"
    }
    data class ResumeState(val ids: List<String>, val index: Int, val positionMs: Long)
    fun resumeState(queue: String?, index: Int, positionMs: Long): ResumeState? {
        val ids = queue.orEmpty().split(',').map(String::trim).filter(String::isNotEmpty)
        if (ids.isEmpty()) return null
        return ResumeState(ids, index.coerceIn(ids.indices), positionMs.coerceAtLeast(0))
    }
    /** ブラウザ経由で再生できる音声ファイルの拡張子。Browser.kt の extensions と同じ一覧 */
    val audioExtensions = setOf("mp3", "flac", "wav", "aif", "aiff", "m4a", "aac", "ogg", "opus", "webm", "mp4", "ape", "wv", "dsf", "dff", "mid", "midi", "tta", "wma")
    /** 拡張子から音声ファイルかどうか判定する。拡張子が取れない場合は false */
    fun isAudioExtension(ext: String?) = ext.orEmpty().lowercase() in audioExtensions
    /** MIMEタイプから音声ファイルかどうか判定する。application/ogg と video/mp4・webm は音声も含むため許す */
    fun isAudioMime(mime: String?): Boolean {
        val m = mime.orEmpty().substringBefore(';').trim().lowercase()
        return m.startsWith("audio/") || m == "application/ogg" || m == "video/mp4" || m == "video/webm"
    }
    /** 再生エラーになった曲をキューから外す。現在位置より前ならインデックスを1つ戻す */
    fun withoutFailed(queue: List<String>, index: Int, failedIndex: Int): ResumeState? {
        if (failedIndex !in queue.indices) return resumeState(queue.joinToString(","), index, 0)
        val ids = queue.filterIndexed { i, _ -> i != failedIndex }
        if (ids.isEmpty()) return null
        val nextIndex = if (failedIndex < index) index - 1 else index.coerceIn(ids.indices)
        return ResumeState(ids, nextIndex, 0)
    }
    /**
     * 実体プローブ（MediaMetadataRetrieverでdurationが読めるか）の結果から、
     * そのファイルを開いてよいかを判定する。
     * - ok=true: 中身は音声。再生してよい
     * - ok=false かつ ffmpegCapable=true: DSF/DFF・APE・WV・TTA・MIDIなど
     *   MediaMetadataRetriever が読めず FFmpegKit 経由で再生する形式。
     *   ここでは弾かず、再生時の検証に委ねる
     * - それ以外: 拡張子を偽装した非音声ファイル等。キューに入れない
     */
    fun probeAllows(ext: String?, ok: Boolean) =
        ok || ext.orEmpty().lowercase() in setOf("dsf", "dff", "ape", "wv", "tta", "mid", "midi", "wma")
    /** 実体プローブ済みとして記録するキー。ファイルの更新時刻が変われば別物として扱う */
    fun probeKey(uri: String, stamp: Long) = "$uri|$stamp"
    /** 実体プローブ済みかどうか。stamp が取れない（0以下）場合は毎回プローブする */
    fun probeCached(cached: Set<String>, uri: String, stamp: Long) = stamp > 0 && probeKey(uri, stamp) in cached
    /**
     * DAC direct出力（libusb経由の独自ドライバ）を許可するかどうか。
     * 設定値 usb が true のときだけ許可する。既定は false（OFF）で、その場合は
     * 0.4-beta以前と同じくAndroid標準のUSBオーディオ経由になる。
     */
    fun usbDirectAllowed(usbSetting: Boolean) = usbSetting
    /**
     * DefaultAudioSink へ setEnableFloatOutput を有効化するかどうか。
     * direct 設定が ON でも usb（独自ドライバ許可）が OFF のときは、意図せず
     * Android 標準出力へ float 出力をかけて爆音・ノイズを招くのを防ぐため無効化する。
     */
    fun enableFloatOutput(floatPref: Boolean, directPref: Boolean, usbPref: Boolean): Boolean =
        floatPref || (directPref && usbPref)
    /** ParametricEq（16bit PCM専用）をバイパスするか。direct有効時またはfloat出力時はバイパスする */
    fun bypassPeq(floatPref: Boolean, directPref: Boolean, usbPref: Boolean): Boolean =
        directPref || enableFloatOutput(floatPref, directPref, usbPref)
    /** DsdSource の FFmpeg PCM 変換エンコーダ（誤記 pcm32_s32le を修正した正しい名前） */
    const val DSD_PCM_CODEC = "pcm_s32le"
    /** DsdSource.convert の FFmpeg 引数リスト */
    fun dsdConvertArgs(input: String, output: String, dst: Boolean): List<String> =
        if (dst) listOf("-y", "-i", input, "-vn", "-c:a", DSD_PCM_CODEC, "-ar", "176400", output)
        else listOf("-y", "-i", input, "-vn", "-c:a", DSD_PCM_CODEC, output)
    /** DsdSource の一時ファイル（pcm32_tmp_ / pcm32_in_）が残骸として削除対象かどうか */
    fun isStaleDsdTemp(name: String, ageMs: Long, maxAgeMs: Long = 3_600_000L): Boolean =
        (name.startsWith("pcm32_tmp_") || name.startsWith("pcm32_in_")) && ageMs > maxAgeMs
    /** ACTION_DATE_CHANGED 経路で見つかった更新を保持・通知すべきか */
    fun shouldRecordPendingUpdate(
        foundTag: String?,
        alreadyNotifiedTag: String?,
        snoozedTag: String?,
        snoozedUntil: Long,
        now: Long
    ): Boolean = !foundTag.isNullOrEmpty() && foundTag != alreadyNotifiedTag && !(snoozedTag == foundTag && now < snoozedUntil)
    /** CSVインポート時に削除すべき既存プレイリストキー（pl:pl:二重プレフィックス含む） */
    fun cleanPlaylistKeys(existingKeys: Collection<String>, importedNames: Set<String>): List<String> =
        existingKeys.filter { LibraryOps.displayName(it) in importedNames }
    /** probeOk キャッシュを上限件数に収める */
    fun trimProbeCache(cache: Set<String>, newKey: String, maxSize: Int = 500): Set<String> {
        if (maxSize <= 0) return emptySet()
        if (newKey in cache && cache.size <= maxSize) return cache
        val others = cache.filter { it != newKey }
        val keep = if (others.size >= maxSize) others.sorted().drop(others.size - maxSize + 1) else others
        return keep.toSet() + newKey
    }
    /** file: URI などから拡張子を取り出す（?クエリ・#フラグメントを除去） */
    fun audioExtensionOf(pathOrUri: String): String =
        pathOrUri.substringBefore('#').substringBefore('?').substringAfterLast('.', "").lowercase()
    /** MediaStore ID（数字または v+数字）を安全に Long へ変換する */
    fun parseMediaStoreId(id: String): Long? = id.removePrefix("v").toLongOrNull()
    /** FirstRunNotice と UpdateNotice の重複表示を避け、UpdateNotice を出すか判定する */
    fun shouldShowUpdateNotice(version: String, seenVersion: String?, prevAcceptedVersion: String?, firstRunShowing: Boolean): Boolean =
        !firstRunShowing && version.isNotEmpty() && seenVersion != version &&
            ((seenVersion != null) || (!prevAcceptedVersion.isNullOrEmpty() && prevAcceptedVersion != version))
    /** USB PCM ミュート遷移時のみ flush するための判定 */
    fun shouldFlushOnMute(isDsd: Boolean, usbDb: Int, alreadyMuted: Boolean): Boolean =
        !isDsd && usbDb <= -60 && !alreadyMuted
    /**
     * GitHubから更新内容を取得できなかったときに表示する予備文面。
     * 版ごとの変更項目ではなく、取得失敗の案内にする（主表示はGitHub Release本文）。
     * この文面を表示したときは「表示済み」として記録しない（noticeShouldRecord 参照）。
     * 次回アプリを開いたときに再取得を試みる。
     */
    val updateNoticeFallback = "更新内容を取得できませんでした。次回アプリを開いたときに再取得します。"
    /** CHANGELOG.md の最新版（先頭の ## 見出し）項目だけを取り出す。検証テスト用 */
    fun latestChangelogItems(changelog: String): List<String> {
        val lines = changelog.lines()
        val start = lines.indexOfFirst { it.startsWith("## ") }
        if (start < 0) return emptyList()
        val end = lines.drop(start + 1).indexOfFirst { it.startsWith("## ") }
        val section = if (end < 0) lines.drop(start + 1) else lines.subList(start + 1, start + 1 + end)
        return section.filter { it.startsWith("- ") }.map { it.removePrefix("- ") }
    }
    /**
     * GitHub Release本文が CHANGELOG.md の最新版と対応しているか検証する。
     * 主表示がGitHub本文になったため、アプリ内文面の検証ではなく、
     * 「公開時に本文へ入れる内容（RELEASE_NOTES.md）が最新版と食い違っていないか」を縛る。
     * 対応の定義: 項目数が一致し、各項目について「CHANGELOG側の項目に
     * Release本文側の項目の先頭20文字が含まれる」またはその逆が成り立つ。
     */
    fun updateNoticeMatches(changelog: String, releaseItems: List<String>): Boolean {
        val items = latestChangelogItems(changelog)
        if (items.isEmpty() || items.size != releaseItems.size) return false
        return items.zip(releaseItems).all { (c, n) ->
            val head = n.take(20)
            c.contains(head) || n.contains(c.take(20))
        }
    }
    /**
     * インストール中の版に対応するRelease本文を選ぶ。タグ名（v0.4.2-beta 等）を
     * versionName（0.4.2-beta）と突き合わせる。先頭の "v" の有無と大文字小文字は
     * 無視する。見つからなければ null（予備文面にフォールバック）。
     * プレリリースも含めて探す前提（呼び出し側がプレリリース含む一覧を渡す）。
     */
    fun releaseBodyFor(versionName: String, releases: List<Pair<String, String?>>): String? {
        val want = versionName.trim().removePrefix("v").removePrefix("V").lowercase()
        if (want.isEmpty()) return null
        for ((tag, body) in releases) {
            val t = tag.trim().removePrefix("v").removePrefix("V").lowercase()
            if (t == want && !body.isNullOrBlank()) return body
        }
        return null
    }
    /**
     * GitHub Release本文（Markdown）をダイアログ表示用に整形する。
     * - 見出し記号（#）・強調記号（**）・コード記法（`）・リンク記法 [text](url) は除去し、
     *   リンクは表示テキストだけ残す
     * - 画像記法 ![alt](url) は行ごと除去する
     * - 連続する空行は1つに圧縮する
     * - 長すぎる本文は先頭から切り、末尾に省略を明示する（画面からはみ出させない）
     */
    fun noticeBodyText(body: String, maxChars: Int = 4000): String {
        val linkRe = Regex("""!?\[([^\]]*)\]\([^)]*\)""")
        val lines = body.lines().mapNotNull { raw ->
            val line = raw.trim()
            if (line.startsWith("![")) null else line
        }.map { line ->
            var s = linkRe.replace(line) { it.groupValues[1] }
            s = s.replace(Regex("""^#{1,6}\s*"""), "")
            s = s.replace("**", "").replace("`", "").trim()
            s
        }
        val sb = StringBuilder()
        var prevBlank = true
        for (l in lines) {
            if (l.isEmpty()) { if (!prevBlank && sb.isNotEmpty()) sb.append("\n"); prevBlank = true }
            else { sb.append(l).append("\n"); prevBlank = false }
        }
        var out = sb.toString().trim()
        if (out.length > maxChars) out = out.take(maxChars).trimEnd() + "\n…（続きはGitHubのReleaseページで確認できます）"
        return out
    }
    /**
     * 更新内容ダイアログの表示状態。取得が終わるまでは何も表示しない。
     * - Loading: 取得中。ダイアログ自体を描画しない（予備文面の先出しも禁止）
     * - Ready: GitHub本文が取れた。確定した本文を表示する
     * - Failed: 取得失敗（オフライン・タイムアウト・APIエラー・本文なし等）が
     *   確定した。失敗案内を表示する
     */
    sealed class NoticeState {
        object Loading : NoticeState()
        data class Ready(val body: String) : NoticeState()
        object Failed : NoticeState()
    }
    /** 取得結果（本文あり／なし）から表示状態を決める。null・空白は失敗として確定する */
    fun noticeStateOf(fetchedBody: String?): NoticeState =
        if (fetchedBody.isNullOrBlank()) NoticeState.Failed else NoticeState.Ready(fetchedBody)
    /** その状態でダイアログを描画してよいか。取得中（Loading）は描画しない */
    fun noticeShouldShow(state: NoticeState): Boolean = state !is NoticeState.Loading
    /**
     * 更新内容ダイアログで「表示済みとして記録してよいか」を判定する。
     * - GitHubから本文が取れたとき（Ready）だけ記録する（その版は二度と表示しない）
     * - 取得中（Loading）・取得失敗（Failed、予備文面を表示したとき）では記録しない。
     *   オフラインで初回表示を逃しても、次回オンラインで開いたときに
     *   正しい本文を表示し直せるようにする。取得中にアプリが終了しても記録しない。
     */
    fun noticeShouldRecord(state: NoticeState): Boolean = state is NoticeState.Ready && state.body.isNotBlank()
    /**
     * 日付単位の更新確認（0.4.3-beta）。確認した「端末ローカル日付」を覚えておき、
     * 同じ日付では二度確認しない。日付が変われば前日23時台に確認済みでも再確認する。
     * 従来の24時間スロットル（updateChecked）とは別に、日付単位で判定する。
     * 時刻ではなく日付文字列で比較するため、タイムゾーン変更や端末時刻の
     * 手動変更があっても壊れず、次に日付が一致しなくなれば再確認できる。
     */
    fun localDateKey(epochMillis: Long, zoneId: String?): String {
        val zone = try { java.time.ZoneId.of(zoneId ?: java.time.ZoneId.systemDefault().id) }
            catch (e: Exception) { java.time.ZoneId.systemDefault() }
        return java.time.Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate().toString()
    }
    /** その日付で確認済みなら true。記録なし（null・空）は未確認として再確認する */
    fun updateCheckedOn(lastCheckedDate: String?, today: String): Boolean =
        !lastCheckedDate.isNullOrEmpty() && lastCheckedDate == today
    /**
     * 日付単位の自動確認を行うかどうか。
     * - 設定で自動確認が OFF のときは行わない
     * - 今日すでに対象日付で確認済みなら行わない（起動・再開・日付変更のどの経路からでも）
     * - 確認に失敗した日は「確認済み」として記録しないので、その日中に
     *   再起動・再開・日付変更ブロードキャストで再試行できる
     */
    fun shouldDailyUpdateCheck(autoEnabled: Boolean, lastCheckedDate: String?, today: String): Boolean =
        autoEnabled && !updateCheckedOn(lastCheckedDate, today)
    /** レート制限クールダウン中かどうか */
    fun isUpdateCooldownActive(cooldownUntilMs: Long, nowMs: Long): Boolean = cooldownUntilMs > nowMs
    /** GitHub API の応答がレート制限（429、または 403 + 残量0 / Retry-After / 本文ヒント）かどうか */
    fun isRateLimitResponse(code: Int, remaining: String?, retryAfter: String?, bodyHint: String? = null): Boolean {
        if (code == 429) return true
        if (code != 403) return false
        if (remaining?.trim() == "0") return true
        if (!retryAfter.isNullOrBlank()) return true
        return bodyHint.orEmpty().contains("rate limit", ignoreCase = true)
    }
    /** Retry-After（秒）または X-RateLimit-Reset（Unix秒）から再試行可能時刻(ms)を計算する。最大2時間に制限 */
    fun rateLimitResetEpochMs(nowMs: Long, rateLimitResetSec: String?, retryAfter: String?): Long? {
        val maxWaitMs = 2L * 3_600_000L
        retryAfter?.trim()?.toLongOrNull()?.takeIf { it > 0 }?.let { sec ->
            return nowMs + (sec * 1000L).coerceAtMost(maxWaitMs)
        }
        rateLimitResetSec?.trim()?.toLongOrNull()?.takeIf { it > 0 }?.let { epochSec ->
            val target = epochSec * 1000L
            if (target > nowMs) return target.coerceAtMost(nowMs + maxWaitMs)
        }
        return null
    }
    /** 更新チェック時の HTTP エラーをユーザー向けの分かりやすい文言にする */
    fun httpErrorMessage(
        code: Int,
        remaining: String?,
        resetEpochMs: Long?,
        nowMs: Long,
        retryAfter: String? = null,
        bodyHint: String? = null
    ): String {
        if (code == 404) return "公開されたリリースがありません"
        if (isRateLimitResponse(code, remaining, retryAfter, bodyHint)) {
            val waitMin = resetEpochMs?.takeIf { it > nowMs }?.let { ((it - nowMs) + 59_999L) / 60_000L }
            return if (waitMin != null) "GitHubのアクセス制限中です（約${waitMin}分後に再試行できます）"
            else "GitHubのアクセス制限中です（しばらく待ってから再試行してください）"
        }
        if (code == 403) return "GitHubに接続できませんでした（HTTP 403）"
        return "HTTP $code"
    }
    /** GitHub Releases の Atom フィードからインストール中の版に対応する本文を取り出す（APIレート制限時の予備） */
    fun atomReleaseBodyFor(versionName: String, atomXml: String): String? {
        val want = versionName.trim().removePrefix("v").removePrefix("V").lowercase()
        if (want.isEmpty() || atomXml.isBlank()) return null
        val entryRe = Regex("""<entry>([\s\S]*?)</entry>""")
        val tagRe = Regex("""releases/tag/([^"<\s/?#]+)""")
        val contentRe = Regex("""<content[^>]*>([\s\S]*?)</content>""")
        for (m in entryRe.findAll(atomXml)) {
            val entry = m.groupValues[1]
            val tag = tagRe.find(entry)?.groupValues?.getOrNull(1)?.trim() ?: continue
            val norm = tag.removePrefix("v").removePrefix("V").lowercase()
            if (norm != want) continue
            val raw = contentRe.find(entry)?.groupValues?.getOrNull(1) ?: return null
            val cdataRe = Regex("""^\s*<!\[CDATA\[([\s\S]*?)\]\]>\s*$""")
            val xmlEntityRe = Regex("""&(lt|gt|quot|apos|amp|#\d+|#x[0-9a-fA-F]+);""")
            val htmlEntityRe = Regex("""&(lt|gt|quot|apos|amp|nbsp|#\d+|#x[0-9a-fA-F]+);""")
            fun decodeNumeric(ent: String): String? {
                val cp = when {
                    ent.startsWith("#x", ignoreCase = true) -> ent.substring(2).toIntOrNull(16)
                    ent.startsWith("#") -> ent.substring(1).toIntOrNull(10)
                    else -> null
                } ?: return null
                return if (cp in 1..0x10FFFF && cp !in 0xD800..0xDFFF) String(Character.toChars(cp)) else null
            }
            fun unescapeXml(s: String): String = xmlEntityRe.replace(s) { em ->
                when (val k = em.groupValues[1]) {
                    "lt" -> "<"
                    "gt" -> ">"
                    "quot" -> "\""
                    "apos" -> "'"
                    "amp" -> "&"
                    else -> decodeNumeric(k) ?: em.value
                }
            }
            fun unescapeHtml(s: String): String = htmlEntityRe.replace(s) { em ->
                when (val k = em.groupValues[1]) {
                    "lt" -> "<"
                    "gt" -> ">"
                    "quot" -> "\""
                    "apos" -> "'"
                    "amp" -> "&"
                    "nbsp" -> " "
                    else -> decodeNumeric(k) ?: em.value
                }
            }
            // CDATA の場合は XML アンエスケープをスキップし、HTML エスケープされた &lt;tag&gt; を保持する
            val cdata = cdataRe.matchEntire(raw)
            val html = cdata?.groupValues?.getOrNull(1) ?: unescapeXml(raw)
            // 実タグ除去は HTML デコード前の 1 回だけ行う（後のアンエスケープで現れる <tag> を消さない）
            val stripped = html
                .replace(Regex("""<li[^>]*>"""), "- ")
                .replace(Regex("""</(p|li|h[1-6]|ul|ol|div)>"""), "\n")
                .replace(Regex("""<br\s*/?>"""), "\n")
                .replace(Regex("""<[^>]+>"""), "")
            val text = unescapeHtml(stripped)
                .lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n")
            return text.ifBlank { null }
        }
        return null
    }
    /** 更新・ダウンロードURLが許可ホストかつ HTTPS か検証する（allowLocalHttp は単体テスト専用） */
    private val allowedUpdateHosts = setOf(
        "github.com",
        "api.github.com",
        "objects.githubusercontent.com",
        "github-releases.githubusercontent.com",
        "release-assets.githubusercontent.com"
    )
    fun isAllowedUpdateUrl(url: String, allowLocalHttp: Boolean = false): Boolean {
        val u = runCatching { java.net.URI(url) }.getOrNull() ?: return false
        val scheme = u.scheme?.lowercase() ?: return false
        val host = u.host?.lowercase() ?: return false
        if (scheme == "https") return host in allowedUpdateHosts
        if (allowLocalHttp && scheme == "http" && (host == "127.0.0.1" || host == "localhost")) return true
        return false
    }
    /** キャッシュファイル名用の衝突しにくい SHA-256 先頭24桁（96bit） */
    fun cacheHash(input: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(24)
        for (i in 0 until 12) sb.append("%02x".format(digest[i]))
        return sb.toString()
    }
    /** Release タグ名が URL パスに安全に使える形式か検証する */
    fun isSafeReleaseTag(tag: String): Boolean =
        tag.isNotEmpty() && !tag.contains("..") && Regex("""^[A-Za-z0-9][A-Za-z0-9._+-]*$""").matches(tag)
    /** Release アセットの APK ファイル名が安全か検証する */
    fun isSafeApkAssetName(name: String): Boolean =
        name.endsWith(".apk", ignoreCase = true) && !name.contains('/') && !name.contains('\\') && !name.contains("..") && name.isNotBlank()
    /** タグ名にプレリリース識別子（alpha/beta/rc）が含まれるか判定する */
    fun isPrereleaseTag(tag: String): Boolean =
        Regex("""(?i)(^|[._+-])(alpha|beta|rc)([._+-]?\d*)($|[._+-])""").containsMatchIn(tag)
    /** GitHub Releases Atom フィードから安全なタグ名一覧を抽出する（重複除去・出現順） */
    fun atomReleaseTags(atomXml: String): List<String> {
        if (atomXml.isBlank()) return emptyList()
        val entryRe = Regex("""<entry>([\s\S]*?)</entry>""")
        val tagRe = Regex("""releases/tag/([^"<\s/?#]+)""")
        val out = linkedSetOf<String>()
        for (m in entryRe.findAll(atomXml)) {
            val tag = tagRe.find(m.groupValues[1])?.groupValues?.getOrNull(1)?.trim() ?: continue
            if (isSafeReleaseTag(tag)) out.add(tag)
        }
        return out.toList()
    }
    /** SHA256SUMS.txt から安全な APK 名と SHA-256（小文字64桁）の組を取り出す */
    fun parseSha256SumsApks(text: String): List<Pair<String, String>> {
        val lineRe = Regex("""^\s*([0-9a-fA-F]{64})\s+\*?([^\r\n]+?)\s*$""")
        return text.lineSequence().mapNotNull { line ->
            val m = lineRe.matchEntire(line) ?: return@mapNotNull null
            val hash = m.groupValues[1].lowercase()
            val rawName = m.groupValues[2].trim().removePrefix("./")
            if (isSafeApkAssetName(rawName)) rawName to hash else null
        }.toList()
    }
    /**
     * 実効ゲイン。ReplayGain・スリープタイマーのフェード・アプリ内上限の積を
     * [0,1] にクランプする。どれか1つでも壊れた値（NaN・負・>1）が入っても
     * 上限1.0を超えず、音量0/1の境界で破裂しない。
     */
    fun effectiveGain(appGain: Float, fade: Float, replayGain: Float): Float {
        fun c(v: Float) = if (v.isNaN()) 0f else v.coerceIn(0f, 1f)
        return (c(appGain) * c(fade) * c(replayGain)).coerceIn(0f, 1f)
    }
    /** dBから線形ゲイン。上限は0dB=1.0。正のdBも1.0に潰す（増幅しない） */
    fun dbToGain(db: Int): Float = if (db >= 0) 1f else Math.pow(10.0, db / 20.0).toFloat().coerceIn(0f, 1f)
    /** ハードウェア音量キーの1段移動。cap%上限でクランプし、下限0・上限maxStepsを守る */
    fun volumeStep(current: Int, delta: Int, maxSteps: Int, capPercent: Int): Int {
        val ceiling = cap(maxSteps, capPercent)
        return (current + delta).coerceIn(0, ceiling)
    }
    /** cap% (0..100) を USB PCM 音量の上限 dB (-60..0) へ換算する（増幅しない） */
    fun usbDbCap(capPercent: Int): Int {
        val p = capPercent.coerceIn(0, 100)
        return if (p >= 100) 0 else if (p <= 0) -60 else (20.0 * Math.log10(p / 100.0)).toInt().coerceIn(-60, 0)
    }
    /** USB PCM 音量(dB)を [-60, usbDbCap(capPercent)] の範囲にクランプする（増幅しない） */
    fun clampUsbDb(db: Int, capPercent: Int): Int = db.coerceIn(-60, usbDbCap(capPercent))
    /** USB PCM 音量(dB)の1段移動。cap%上限を dB 上限へ換算してクランプする（増幅しない） */
    fun usbDbStep(currentDb: Int, delta: Int, capPercent: Int): Int =
        clampUsbDb(currentDb + delta * 3, capPercent)
    /** Avoid linking an Android 13 permission name into code paths for Android 9–12. */
    fun audioReadPermissionName(sdk: Int) = if (sdk >= 33) "android.permission.READ_MEDIA_AUDIO" else "android.permission.READ_EXTERNAL_STORAGE"
    /** ファイル選択で開いた曲は個別の権限、ライブラリの曲はメディア権限で判定 */
    fun canRead(id: String, libraryGranted: Boolean, persisted: Set<String>) =
        if (id.startsWith("content:")) id in persisted || persisted.any { id.startsWith("$it/document/") } else libraryGranted
    private val temporary = setOf("sleepWall", "sleepStart", "slept", "usbLost", "dsdRetry", "dsdBlock",
        "safetyAccepted", "shizuku", "backendNow", "usbState", "bitState", "mode", "src", "out", "driveKey")
    fun restorable(key: String) = key !in temporary
    fun restoredDb(current: Int, saved: Int) = minOf(current, saved)
    /** 解析(30xx)とデコード(40xx)の失敗はFFmpeg変換で再試行できる */
    fun canTranscode(errorCode: Int) = errorCode in 3001..3004 || errorCode in 4001..4005
    /** 600dp以上か横向きなら2列 */
    fun isWide(widthDp: Int, heightDp: Int) = widthDp >= 600 || widthDp > heightDp
    /** 右ペイン（2列表示時の再生側）の幅(dp) */
    fun sidePaneWidthDp(widthDp: Int) = (widthDp * 2 / 5).coerceIn(280, 420)
    /** 右ペイン内の Controls 実効幅(dp)。外側 padding(通常8*2 / 低高4*2) + Panel(8*2) を差し引く */
    fun sidePaneInnerWidthDp(paneWidthDp: Int, compactHeight: Boolean): Int =
        paneWidthDp - (if (compactHeight) 8 else 16) - 16
    /** トランスポート行の5ボタン合計幅(dp) */
    fun transportRowWidthDp(compactControls: Boolean): Int =
        if (compactControls) 48 + 48 + 48 + 48 + 48 else 48 + 56 + 72 + 56 + 48
    /** 再生バーが右側に移動するワイド表示では、右側に拡大された再生画面をそのまま表示する */
    fun showSidePlayer(widthDp: Int, heightDp: Int) = isWide(widthDp, heightDp)
    /** 右ペイン常設の再生画面におけるジャケットの大きさ(dp) */
    fun embeddedPlayerArtSize(paneWidthDp: Int, heightDp: Int): Int {
        val widthCap = (paneWidthDp - 32).coerceAtLeast(120)
        val heightCap = (heightDp * 38 / 100).coerceAtLeast(120)
        return minOf(widthCap, heightCap).coerceIn(120, 320)
    }
    /** 再生画面のジャケットの大きさ(dp) */
    fun artSize(widthDp: Int, heightDp: Int) =
        (if (isWide(widthDp, heightDp)) minOf(heightDp - 140, widthDp * 2 / 5) else minOf(widthDp - 32, heightDp * 45 / 100)).coerceIn(120, 480)
    /** Offloadは音声処理を通らないので、直接出力・DSPを使う時は無効 */
    fun offloadAllowed(wanted: Boolean, anyOfUsbDirectDsp: Boolean) = wanted && !anyOfUsbDirectDsp
    /** ゲーム併用（AudioFocus無視）が ON のときだけ false（既定 OFF では true を維持） */
    fun handleAudioFocus(ignoreFocus: Boolean): Boolean = !ignoreFocus
    /** PCMバッファ長(us)。既定はBG音切れ対策で 500–1,500ms、bigBuf時は 2,000ms */
    fun pcmBufferUs(bigBuf: Boolean): Pair<Int, Int> =
        if (bigBuf) 2_000_000 to 2_000_000 else 500_000 to 1_500_000
    /** 取得できない値(0以下)は推測しない */
    fun hz(v: Int) = if (v <= 0) "取得不可" else "${java.math.BigDecimal(v).movePointLeft(3).stripTrailingZeros().toPlainString()} kHz"
    fun bits(v: Int) = if (v <= 0) "取得不可" else "$v bit"
    /** rest(現在の曲の後の再生順)を、前の周と違う順に並べ直す */
    fun nextCycle(rest: List<Int>, seed: Long): List<Int> {
        val next = rest.shuffled(kotlin.random.Random(seed)).toMutableList()
        if (next.size > 1 && next == rest) next[0] = next[1].also { next[1] = next[0] }
        return next
    }
    fun eqPreset(name: String, hz: Int) = when (name) {
        "低音" -> if (hz < 250) 5 else if (hz < 1000) 2 else 0
        "高音" -> if (hz > 3000) 5 else if (hz > 1000) 2 else 0
        "ボーカル" -> if (hz in 500..4000) 4 else if (hz < 200) -2 else 0
        "ロック" -> if (hz < 250 || hz > 3000) 4 else -1
        else -> 0
    }
    fun folderLabel(path: String): String {
        val part = path.removePrefix("/storage/")
        return if (part.startsWith("emulated/0")) "内部ストレージ" + part.removePrefix("emulated/0")
            else "SDカード(" + part.substringBefore('/') + ")" + part.removePrefix(part.substringBefore('/'))
    }
    /** 通知の再生バー(0-1000)。長さ不明(0以下)は0 */
    fun permille(posMs: Long, lenMs: Long) = if (lenMs <= 0) 0 else (posMs * 1000 / lenMs).coerceIn(0, 1000).toInt()
    /** 通知の再生バーをparts個に分けた時、i番目を押した時の移動先(0-1000)。左端は曲の先頭 */
    fun seekPart(i: Int, parts: Int) = if (i <= 0) 0 else (i * 2 + 1) * 500 / parts
    /** 通知の「次の曲」。nextは再生順での次の曲名、無ければnull */
    fun nextText(repeatOne: Boolean, next: String?) = if (repeatOne) "この曲をもう一度" else next ?: "なし（この曲で終わり）"
    /** 通知の再生中表示判定。playWhenReady かつ STATE_ENDED(4) 以外なら再生中として扱う（アイコン・時計統一） */
    fun notifPlaying(playWhenReady: Boolean, playbackState: Int, stateEnded: Int = 4): Boolean =
        playWhenReady && playbackState != stateEnded
    /** 通知スワイプ消去後の遅延再表示時間（150〜300msの範囲） */
    const val DISMISS_REPOST_DELAY_MS = 200L
    /** onTrimMemory 低メモリ通知後に次曲プリフェッチを一時停止する時間 */
    const val PREFETCH_LOW_MEM_COOLDOWN_MS = 60_000L
    /** 軽量 BroadcastReceiver 時点でスワイプ再表示処理へ進めてよいか判定 */
    fun shouldAllowDismissBroadcast(running: Boolean, stopping: Boolean, suppressed: Boolean): Boolean =
        running && !stopping && !suppressed
    /** 通知がスワイプ消去(deleteIntent)された際、再表示すべきか判定（再生中・一時停止中とも × 完全停止まで維持、連打ループ防止） */
    fun shouldRepostDismissedNotification(
        stopping: Boolean,
        suppressed: Boolean,
        playing: Boolean,
        hasMedia: Boolean,
        nowMs: Long,
        lastRepostMs: Long,
        minIntervalMs: Long = 1_000L
    ): Boolean {
        if (stopping || suppressed || !hasMedia) return false
        if (lastRepostMs > 0L && nowMs - lastRepostMs in 0 until minIntervalMs) return false
        return true
    }
    fun isUpdate(pkg: String?, code: Long, myPkg: String, myCode: Long) = pkg == myPkg && code > myCode
    private const val KANA = "ぁあかさたなはまゃらゎ"
    fun section(title: String): String {
        var c = title.trim().firstOrNull() ?: return "他"
        if (c in 'ァ'..'ヶ') c -= 0x60
        return when {
            c.isDigit() -> "#"
            c.uppercaseChar() in 'A'..'Z' -> c.uppercaseChar().toString()
            c in 'ぁ'..'ん' -> "あかさたなはまやらわ"[(KANA.drop(1).indexOfLast { it <= c }).coerceAtLeast(0)].toString()
            else -> "他"
        }
    }
    private fun rank(t: String) = section(t).let { if (it == "#") 0 else if (it[0] in 'A'..'Z') it[0].code else if (it == "他") 99999 else it[0].code }
    val titleOrder: Comparator<String> = compareBy<String> { rank(it) }.thenBy(String.CASE_INSENSITIVE_ORDER) { it }
    fun sectionStarts(titles: List<String>) = titles.mapIndexed { i, t -> section(t) to i }.distinctBy { it.first }
    fun sectionAt(starts: List<Int>, index: Int) = starts.indexOfLast { it <= index }.coerceAtLeast(0)
    fun dragIndex(starts: List<Int>, total: Int, fraction: Float): Int {
        if (starts.isEmpty()) return 0
        val x = fraction.coerceIn(0f, 0.9999f) * starts.size
        val i = x.toInt()
        val end = starts.getOrNull(i + 1) ?: total
        return (starts[i] + ((x - i) * (end - starts[i])).toInt() + if (fraction >= 1f) 1 else 0).coerceIn(0, maxOf(0, total - 1))
    }
    /** 100%が1.3の大きさ。0は自動 */
    fun uiScale(saved: Int, widthDp: Int) = if (saved > 0) saved.coerceIn(60, 100) else if (widthDp < 360) 75 else if (widthDp < 600) 85 else 100
    fun isLight(mode: Int, systemDark: Boolean) = if (mode == 0) !systemDark else mode == 1
    /**
     * 版の比較キー。数値部分を先に比べ、次にプレリリース区分（beta < 正式版）、
     * 最後にプレリリース番号（beta.2 > beta.1）を比べる。
     * 例: 0.10 > 0.2、0.2-beta < 0.2、0.2-beta > 0.1-beta、0.2-beta.2 > 0.2-beta.1。
     * "v0.1-beta" と "0.1 Beta" は同じ版として扱う。
     */
    private fun versionKey(s: String): List<Int>? {
        val m = Regex("""(\d+)\.(\d+)(?:\.(\d+))?""").find(s) ?: return null
        val (a, b, c) = m.destructured
        val rest = s.substring(m.range.last + 1).lowercase()
        val betaNum = Regex("""beta[.-]?(\d+)""").find(s.lowercase())?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
        val alphaNum = Regex("""alpha[.-]?(\d+)""").find(s.lowercase())?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
        val rcNum = Regex("""rc[.-]?(\d+)""").find(s.lowercase())?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
        // 区分: alpha(0) < beta(1) < rc(2) < 正式版(3)。番号は区分内で比較する
        val stage = when {
            "alpha" in rest -> 0
            "beta" in rest -> 1
            "rc" in rest -> 2
            else -> 3
        }
        val stageNum = when (stage) { 0 -> alphaNum; 1 -> betaNum; 2 -> rcNum; else -> 0 }
        return listOf(a.toInt(), b.toInt(), c.toIntOrNull() ?: 0, stage, stageNum)
    }
    /** candidate が current より新しい版かどうか */
    fun isNewer(candidate: String, current: String): Boolean {
        val a = versionKey(candidate) ?: return false
        val b = versionKey(current) ?: return false
        return a.indices.firstOrNull { a[it] != b[it] }?.let { a[it] > b[it] } ?: false
    }
    /** 2つの版文字列の比較（新しい方が正） */
    fun compareVersion(x: String, y: String): Int {
        val a = versionKey(x) ?: return -1
        val b = versionKey(y) ?: return 1
        for (i in a.indices) { if (a[i] != b[i]) return if (a[i] > b[i]) 1 else -1 }
        return 0
    }
    fun cap(maxSteps: Int, percent: Int) = maxSteps * percent.coerceIn(0, 100) / 100
    fun dim(afterMin: Int, elapsedMs: Long): Float {
        val over = elapsedMs - afterMin * 60_000L
        return if (afterMin > 0 && over > 0) 1f - 0.5f * (over / 60_000f).coerceAtMost(1f) else 1f
    }
    fun dopMarker(frame: Int): Byte = if (frame % 2 == 0) 0x05 else 0xFA.toByte()
    fun backend(offload: Boolean, directCapable: Boolean?) = "Android AudioTrack / " + when {
        offload -> "Offload"
        directCapable == true -> "PCM（Direct対応形式。実経路は未確認）"
        directCapable == false -> "PCM（ミキサー経由）"
        else -> "PCM（経路は取得不可）"
    }
    /** 旧形式(6項目)はPEQなしとして読む */
    fun profile(s: String): Pair<List<String>, List<Float>>? {
        val v = s.split(",")
        if (v.size < 6) return null
        val peq = if (v.size >= 16) v.subList(7, 16).mapNotNull { it.toFloatOrNull() } else emptyList()
        return v.take(if (v.size >= 16) 7 else 6) to peq
    }
    /**
     * GitHub Releases の APK アセット一覧から、端末 ABI に最適な1件を選ぶ。
     * - 優先順1: supportedAbis の先頭から一致する `-{abi}.apk`（完全一致サフィックスで x86 / x86_64 誤認を防ぐ）
     * - 優先順2: ABI サフィックスを持たないユニバーサル APK（例: `Auralis-0.5-beta.apk`）または `-universal.apk`
     * - いずれも無ければ null（非対応 ABI 専用 APK は絶対に選ばない）
     */
    private val knownAbis = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
    fun pickApkAssetName(supportedAbis: List<String>, assetNames: List<String>): String? {
        val apks = assetNames.filter { it.endsWith(".apk", ignoreCase = true) }
        if (apks.isEmpty()) return null
        for (abi in supportedAbis) {
            val suffix = "-${abi.lowercase()}.apk"
            val hit = apks.firstOrNull { it.lowercase().endsWith(suffix) }
            if (hit != null) return hit
        }
        // ユニバーサル APK フォールバック（`-universal.apk` 明示または既知 ABI サフィックスなし）
        apks.firstOrNull { it.lowercase().endsWith("-universal.apk") }?.let { return it }
        return apks.firstOrNull { name ->
            val lower = name.lowercase()
            knownAbis.none { abi -> lower.endsWith("-$abi.apk") }
        }
    }
    /**
     * onTrimMemory レベルに応じたアートワークキャッシュ退避レベル。
     * 0=維持、1=半分解放（UI_HIDDEN/RUNNING_MODERATE）、2=全解放（RUNNING_LOW以上）。再生処理には触れない。
     */
    fun artworkTrimAction(level: Int): Int = when {
        level >= 40 || level == 10 || level == 15 -> 2 // BACKGROUND/MODERATE/COMPLETE/RUNNING_LOW/RUNNING_CRITICAL
        level == 20 || level == 5 -> 1 // UI_HIDDEN/RUNNING_MODERATE
        else -> 0
    }
    /** 低メモリ状態または onTrimMemory クールダウン中なら次曲プリフェッチを抑止する */
    fun isPrefetchSuppressedByMemory(lowMemoryFlag: Boolean, nowMs: Long, suppressUntilMs: Long): Boolean =
        lowMemoryFlag || (suppressUntilMs > 0L && nowMs < suppressUntilMs)
    /** 次曲プリフェッチを行うか（残り12秒以内で未先読みの次曲があり、低メモリ抑止中でないとき） */
    fun shouldPrefetchNext(
        posMs: Long,
        durMs: Long,
        nextId: String?,
        lastPrefetchedId: String?,
        lowMemorySuppressed: Boolean = false
    ): Boolean =
        !lowMemorySuppressed && !nextId.isNullOrEmpty() && nextId != lastPrefetchedId && durMs > 10_000L && (durMs - posMs) in 0L..12_000L
    /** 保留フラグ updateCheckDeferred があるときに、不要な残留フラグを片付けるべきか判定 */
    fun shouldClearDeferredUpdateFlag(autoEnabled: Boolean, deferred: Boolean, lastCheckedDate: String?, today: String): Boolean =
        deferred && (!autoEnabled || !shouldDailyUpdateCheck(autoEnabled, lastCheckedDate, today))
    /** BG再生中に保留された日次更新チェックをフォアグラウンド復帰時に実行してよいか判定 */
    fun shouldRunDeferredOrDailyUpdateCheck(autoEnabled: Boolean, deferred: Boolean, lastCheckedDate: String?, today: String): Boolean {
        if (!autoEnabled) return false
        return deferred && lastCheckedDate != today || shouldDailyUpdateCheck(autoEnabled, lastCheckedDate, today)
    }
    /** キャッシュ一覧 (name, lastModified, size) を新しい順に残し、件数・合計容量上限を超える削除対象名を返す */
    fun selectCacheFilesToDelete(entries: List<Triple<String, Long, Long>>, maxCount: Int, maxTotalBytes: Long): List<String> {
        val sorted = entries.sortedByDescending { it.second }
        var total = 0L
        val del = mutableListOf<String>()
        sorted.forEachIndexed { idx, (name, _, size) ->
            val safeSize = size.coerceAtLeast(0L)
            total += safeSize
            if (idx >= maxCount || total > maxTotalBytes) del.add(name)
        }
        return del
    }
    /** 例外・エラー文言を改行なし・上限文字数の1行へ整形する */
    fun oneLineError(msg: String?, maxLen: Int = 120): String {
        val collapsed = msg.orEmpty().replace(Regex("""\s+"""), " ").trim()
        if (collapsed.isEmpty()) return "不明なエラー"
        return if (collapsed.length <= maxLen) collapsed else collapsed.take((maxLen - 1).coerceAtLeast(1)) + "…"
    }
    /** 「ゲーム併用（BG安定）」時の簡易診断1行テキストを生成する */
    fun formatGameDiagLine(
        backend: String,
        bufMinMs: Int,
        bufMaxMs: Int,
        ignoreFocus: Boolean,
        usbUnderruns: Long,
        atUnderruns: Long,
        usbReconnects: Int,
        lastError: String,
        usbUnderrunsRecent: Long = 0L,
        atUnderrunsRecent: Long = 0L
    ): String {
        val err = lastError.replace(Regex("""\s+"""), " ").trim().ifEmpty { "なし" }
        return "Auralis診断 | 出力=$backend | buf=${bufMinMs}-${bufMaxMs}ms | focus=${if (ignoreFocus) "無視" else "通常"} | ur直近(usb=$usbUnderrunsRecent,at=$atUnderrunsRecent) | ur累計(usb=$usbUnderruns,at=$atUnderruns,切替・シーク含) | reconnect=$usbReconnects | err=$err"
    }
}
