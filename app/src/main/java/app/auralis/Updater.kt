package app.auralis

import android.app.PendingIntent
import android.content.*
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import org.json.JSONArray
import rikka.shizuku.Shizuku
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** 更新元はGitHub Releasesだけ */
object Updater {
    class Found(val url: String, val sha256: String?, val tag: String, val name: String)

    class RateLimitException(message: String, val retryAtMs: Long) : IOException(message)

    private const val PREF_ETAG = "releasesEtag"
    private const val PREF_CACHE_URL = "releasesCacheUrl"
    private const val PREF_ATOM_ETAG = "releasesAtomEtag"
    private const val PREF_ATOM_URL = "releasesAtomUrl"
    private const val PREF_COOLDOWN_UNTIL = "updateCooldownUntil"
    private const val CACHE_FILE = "releases_cache.json"
    private const val ATOM_CACHE_FILE = "releases_atom_cache.xml"
    private const val MEM_CACHE_TTL_MS = 60_000L
    private const val DEFAULT_COOLDOWN_MS = 15L * 60_000L
    internal const val ATOM_MAX_ENTRIES = 10
    internal const val MAX_TEXT_BYTES = 4 * 1024 * 1024
    internal const val MAX_SUMS_BYTES = 256 * 1024
    internal const val MAX_APK_BYTES = 200L * 1024 * 1024
    private const val MAX_REDIRECTS = 5
    private val fetchLock = Any()
    @Volatile private var memCacheUrl: String? = null
    @Volatile private var memCacheBody: String? = null
    @Volatile private var memCacheAtMs: Long = 0L
    @Volatile private var atomCacheUrl: String? = null
    @Volatile private var atomCacheBody: String? = null
    @Volatile private var atomCacheAtMs: Long = 0L

    internal data class CachedFetchResult(
        val body: String,
        val etag: String?,
        val fromNotModified: Boolean
    )

    internal data class AtomCheckOutcome(
        val found: Found?,
        val verified: Boolean,
        val failureReason: String? = null
    )

    internal fun readUtf8Limited(input: java.io.InputStream, maxBytes: Int): String {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16384)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw IOException("応答サイズが上限(${maxBytes / 1024}KB)を超えました")
            out.write(buf, 0, n)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    internal fun requireValidSha256(sha256: String?): String {
        val norm = sha256?.trim()?.lowercase()
        if (norm.isNullOrBlank() || !Regex("""^[0-9a-f]{64}$""").matches(norm)) {
            throw IOException("SHA-256検証値が取得できないため安全のため更新を中止しました")
        }
        return norm
    }

    internal fun checkCooldown(cooldownUntilMs: Long, nowMs: Long) {
        if (Logic.isUpdateCooldownActive(cooldownUntilMs, nowMs)) {
            throw RateLimitException(Logic.httpErrorMessage(429, null, cooldownUntilMs, nowMs), cooldownUntilMs)
        }
    }

    private fun userAgent(ctx: Context?): String {
        val ver = ctx?.let {
            runCatching { it.packageManager.getPackageInfo(it.packageName, 0).versionName }.getOrNull()
        }?.takeIf { it.isNotBlank() }
        return if (ver != null) "Auralis/$ver" else "Auralis"
    }

    private fun <T> withConnection(
        url: String,
        ua: String = "Auralis",
        githubApi: Boolean = false,
        etag: String? = null,
        maxContentBytes: Long = MAX_TEXT_BYTES.toLong(),
        allowLocalHttp: Boolean = false,
        block: (HttpURLConnection, java.io.InputStream) -> T
    ): T {
        var currentUrl = url
        var hops = 0
        while (true) {
            if (!Logic.isAllowedUpdateUrl(currentUrl, allowLocalHttp = allowLocalHttp)) {
                throw IOException("許可されていない接続先です: $currentUrl")
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15000; readTimeout = 60000
                setRequestProperty("User-Agent", ua)
                if (githubApi) {
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                }
                if (hops == 0 && !etag.isNullOrBlank()) setRequestProperty("If-None-Match", etag)
            }
            try {
                val code = conn.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    val loc = conn.getHeaderField("Location")?.trim()
                    if (loc.isNullOrEmpty()) throw IOException("リダイレクト先が空です（HTTP $code）")
                    if (++hops > MAX_REDIRECTS) throw IOException("リダイレクト回数が上限を超えました")
                    val nextUrl = runCatching { java.net.URI(currentUrl).resolve(loc).toString() }
                        .getOrElse { throw IOException("リダイレクト先URLが不正です: $loc") }
                    if (!Logic.isAllowedUpdateUrl(nextUrl, allowLocalHttp = allowLocalHttp)) {
                        throw IOException("許可されていないリダイレクト先です: $nextUrl")
                    }
                    currentUrl = nextUrl
                    continue
                }
                if (code == HttpURLConnection.HTTP_NOT_MODIFIED) {
                    return block(conn, java.io.ByteArrayInputStream(ByteArray(0)))
                }
                if (code != 200) {
                    val errText = runCatching {
                        conn.errorStream?.use { readUtf8Limited(it, 8192) }
                    }.getOrNull().orEmpty().take(512)
                    val now = System.currentTimeMillis()
                    val remaining = conn.getHeaderField("X-RateLimit-Remaining")
                    val resetSec = conn.getHeaderField("X-RateLimit-Reset")
                    val retryAfter = conn.getHeaderField("Retry-After")
                    val resetMs = Logic.rateLimitResetEpochMs(now, resetSec, retryAfter)
                    val msg = Logic.httpErrorMessage(code, remaining, resetMs, now, retryAfter, errText)
                    if (Logic.isRateLimitResponse(code, remaining, retryAfter, errText)) {
                        throw RateLimitException(msg, resetMs ?: (now + DEFAULT_COOLDOWN_MS))
                    }
                    throw IOException(msg)
                }
                val declaredLen = conn.contentLengthLong
                if (declaredLen > maxContentBytes) {
                    throw IOException("応答サイズが上限(${maxContentBytes / 1024}KB)を超えました")
                }
                return conn.inputStream.use { block(conn, it) }
            } finally {
                conn.disconnect()
            }
        }
    }

    internal fun fetchJsonWithEtag(
        url: String,
        ua: String,
        cachedEtag: String?,
        cachedBody: String?,
        allowLocalHttp: Boolean = false,
        maxBytes: Int = MAX_TEXT_BYTES
    ): CachedFetchResult {
        return fetchWithEtag(url, ua, githubApi = true, cachedEtag = cachedEtag, cachedBody = cachedBody, allowLocalHttp = allowLocalHttp, maxBytes = maxBytes)
    }

    internal fun fetchWithEtag(
        url: String,
        ua: String,
        githubApi: Boolean,
        cachedEtag: String?,
        cachedBody: String?,
        allowLocalHttp: Boolean = false,
        maxBytes: Int = MAX_TEXT_BYTES
    ): CachedFetchResult {
        val sendEtag = if (!cachedBody.isNullOrBlank()) cachedEtag else null
        return withConnection(url, ua = ua, githubApi = githubApi, etag = sendEtag, maxContentBytes = maxBytes.toLong(), allowLocalHttp = allowLocalHttp) { conn, input ->
            if (conn.responseCode == HttpURLConnection.HTTP_NOT_MODIFIED) {
                if (!cachedBody.isNullOrBlank()) {
                    CachedFetchResult(cachedBody, conn.getHeaderField("ETag") ?: cachedEtag, true)
                } else {
                    throw IOException("キャッシュが空のため更新情報を読めませんでした")
                }
            } else {
                val body = readUtf8Limited(input, maxBytes)
                CachedFetchResult(body, conn.getHeaderField("ETag"), false)
            }
        }
    }

    internal fun filterDrafts(json: String): JSONArray {
        val all = JSONArray(json)
        val kept = JSONArray()
        for (i in 0 until all.length()) {
            val r = all.getJSONObject(i)
            if (!r.optBoolean("draft")) kept.put(r)
        }
        return kept
    }

    internal fun fetchAtomBody(atomUrl: String, version: String, ua: String = "Auralis"): String? = runCatching {
        val xml = withConnection(atomUrl, ua = ua, githubApi = false) { _, input ->
            readUtf8Limited(input, MAX_TEXT_BYTES)
        }
        Logic.atomReleaseBodyFor(version, xml)
    }.getOrNull()

    /** GitHub Releases の Atom フィードを取得（ETag + 60秒メモリ + ディスクキャッシュ）。api.github.com の回数制限を消費しない */
    internal fun fetchAtomFeed(ctx: Context? = null, atomUrl: String = Release.ATOM): String {
        val ua = userAgent(ctx)
        synchronized(fetchLock) {
            val now = System.currentTimeMillis()
            if (atomCacheUrl == atomUrl && !atomCacheBody.isNullOrBlank() && now - atomCacheAtMs in 0..MEM_CACHE_TTL_MS) {
                return atomCacheBody!!
            }
            val prefs = ctx?.getSharedPreferences("state", Context.MODE_PRIVATE)
            val cacheFile = ctx?.let { File(it.cacheDir, ATOM_CACHE_FILE) }
            val cachedUrl = prefs?.getString(PREF_ATOM_URL, null)
            val cachedBody = if (cacheFile != null && cacheFile.exists() && cachedUrl == atomUrl) {
                runCatching { cacheFile.readText() }.getOrNull()
            } else null
            val cachedEtag = if (cachedUrl == atomUrl) prefs?.getString(PREF_ATOM_ETAG, null) else null
            val res = fetchWithEtag(atomUrl, ua, githubApi = false, cachedEtag = cachedEtag, cachedBody = cachedBody)
            val doneNow = System.currentTimeMillis()
            atomCacheUrl = atomUrl
            atomCacheBody = res.body
            atomCacheAtMs = doneNow
            if (!res.fromNotModified && cacheFile != null) {
                runCatching { cacheFile.writeText(res.body) }
            }
            prefs?.edit()?.apply {
                putString(PREF_ATOM_URL, atomUrl)
                if (!res.etag.isNullOrBlank()) putString(PREF_ATOM_ETAG, res.etag)
            }?.apply()
            return res.body
        }
    }

    /**
     * api.github.com を使わずに releases.atom + releases/download/<tag>/SHA256SUMS.txt から更新候補を探す。
     * - 新しい順に並べて先頭1件だけ SHA256SUMS.txt を確認して打ち切る（不要な連続アクセス防止）
     * - beta=false かつ Atom が10件上限に達して安定版候補が0件なら API 副経路へフォールバック
     * - 失敗理由（failureReason）を保持する
     */
    internal fun checkViaAtomDetailed(
        installed: String,
        beta: Boolean,
        supportedAbis: List<String>,
        atomXml: String,
        webBase: String = Release.WEB,
        fetchSums: (String) -> String?
    ): AtomCheckOutcome {
        val tags = Logic.atomReleaseTags(atomXml)
        if (tags.isEmpty()) return AtomCheckOutcome(null, false, "Atom フィードに有効なリリースがありません")
        val candidates = tags
            .filter { tag -> (beta || !Logic.isPrereleaseTag(tag)) && Logic.isNewer(tag, installed) }
            .sortedWith { a, b -> Logic.compareVersion(b, a) }
        if (candidates.isEmpty()) {
            // GitHub Releases Atom は最新10件までのため、beta=false で10件内に安定版候補がなければAPIで確認する
            return if (!beta && tags.size >= ATOM_MAX_ENTRIES) {
                AtomCheckOutcome(null, false, "Atom最新${ATOM_MAX_ENTRIES}件内に安定版候補がないためAPIで確認します")
            } else {
                AtomCheckOutcome(null, true, null)
            }
        }
        val newest = candidates.first()
        val sumsUrl = "$webBase/releases/download/$newest/SHA256SUMS.txt"
        val sumsText = fetchSums(sumsUrl)
        if (sumsText.isNullOrBlank()) {
            return AtomCheckOutcome(null, false, "$newest の SHA256SUMS.txt を取得できませんでした")
        }
        val entries = Logic.parseSha256SumsApks(sumsText)
        val pickedName = Logic.pickApkAssetName(supportedAbis, entries.map { it.first })
        val picked = pickedName?.let { n -> entries.firstOrNull { it.first == n } }
        if (picked == null) {
            return AtomCheckOutcome(null, false, "$newest の SHA256SUMS.txt に対応 APK が見つかりませんでした")
        }
        val dlUrl = "$webBase/releases/download/$newest/${picked.first}"
        if (!dlUrl.startsWith("$webBase/releases/download/")) {
            return AtomCheckOutcome(null, false, "$newest のダウンロード URL が不正です")
        }
        return AtomCheckOutcome(Found(dlUrl, picked.second, newest, picked.first), true, null)
    }

    internal fun checkViaAtom(
        installed: String,
        beta: Boolean,
        supportedAbis: List<String>,
        atomXml: String,
        webBase: String = Release.WEB,
        fetchSums: (String) -> String?
    ): Pair<Found?, Boolean> {
        val out = checkViaAtomDetailed(installed, beta, supportedAbis, atomXml, webBase, fetchSums)
        return out.found to out.verified
    }

    fun check(ctx: Context, beta: Boolean): Found? {
        val installed = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
        val ua = userAgent(ctx)
        val prefs = ctx.getSharedPreferences("state", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val cooldownUntil = prefs.getLong(PREF_COOLDOWN_UNTIL, 0L)
        // 主経路: releases.atom + SHA256SUMS.txt（api.github.com の未認証回数制限を消費しない）
        var atomError: String? = null
        val atomOutcome = try {
            val xml = fetchAtomFeed(ctx)
            checkViaAtomDetailed(installed, beta, Build.SUPPORTED_ABIS.toList(), xml) { sumsUrl ->
                try {
                    withConnection(sumsUrl, ua = ua, githubApi = false, maxContentBytes = MAX_SUMS_BYTES.toLong()) { _, input ->
                        readUtf8Limited(input, MAX_SUMS_BYTES)
                    }
                } catch (e: Exception) {
                    atomError = Logic.oneLineError(e.message)
                    null
                }
            }
        } catch (e: Exception) {
            atomError = Logic.oneLineError(e.message)
            null
        }
        if (atomOutcome != null && atomOutcome.verified) return atomOutcome.found
        val fallbackReason = atomOutcome?.failureReason ?: atomError
        // API クールダウン中は api.github.com を叩かずに即座に理由付きで返す
        checkCooldown(cooldownUntil, now)
        // 副経路: api.github.com（ETag/304 キャッシュ併用・クールダウン付き）
        val releases = try {
            fetchReleases(ctx)
        } catch (e: IOException) {
            if (atomOutcome?.found != null) return atomOutcome.found
            val msg = if (!fallbackReason.isNullOrBlank()) "${e.message}（Atom: $fallbackReason）" else e.message
            throw if (e is RateLimitException) RateLimitException(msg ?: "アクセス制限中", e.retryAtMs) else IOException(msg, e)
        }
        var best: Found? = null
        for (i in 0 until releases.length()) {
            val r = releases.getJSONObject(i)
            if (r.optBoolean("draft") || r.optBoolean("prerelease") && !beta) continue
            val tag = r.getString("tag_name")
            if (!Logic.isNewer(tag, best?.tag ?: installed)) continue
            val assets = r.getJSONArray("assets")
            val candidates = mutableListOf<Triple<String, String, String?>>()
            var sumsAssetUrl: String? = null
            for (j in 0 until assets.length()) {
                val a = assets.getJSONObject(j)
                val name = a.getString("name")
                val url = a.getString("browser_download_url")
                if (name == "SHA256SUMS.txt" && url.startsWith("${Release.WEB}/releases/download/")) {
                    sumsAssetUrl = url
                }
                if (!name.endsWith(".apk") || !url.startsWith("${Release.WEB}/releases/download/")) continue
                val sha = a.optString("digest").removePrefix("sha256:").takeIf { it.length == 64 }
                candidates.add(Triple(name, url, sha))
            }
            val pickedName = Logic.pickApkAssetName(Build.SUPPORTED_ABIS.toList(), candidates.map { it.first })
            val picked = pickedName?.let { n -> candidates.firstOrNull { it.first == n } }
            if (picked != null) {
                val sha = picked.third ?: sumsAssetUrl?.let { sUrl ->
                    runCatching {
                        val txt = withConnection(sUrl, ua = ua, githubApi = false, maxContentBytes = MAX_SUMS_BYTES.toLong()) { _, input ->
                            readUtf8Limited(input, MAX_SUMS_BYTES)
                        }
                        Logic.parseSha256SumsApks(txt).firstOrNull { it.first == picked.first }?.second
                    }.getOrNull()
                }
                best = Found(picked.second, sha, tag, picked.first)
            }
        }
        return best
    }

    /** GitHub Releases一覧（プレリリース含む。draftは除く）。更新チェックと更新内容表示で共用する */
    fun fetchReleases(ctx: Context? = null): JSONArray {
        val url = Release.API
        val ua = userAgent(ctx)
        synchronized(fetchLock) {
            val now = System.currentTimeMillis()
            val prefs = ctx?.getSharedPreferences("state", Context.MODE_PRIVATE)
            val cooldownUntil = prefs?.getLong(PREF_COOLDOWN_UNTIL, 0L) ?: 0L
            checkCooldown(cooldownUntil, now)
            if (memCacheUrl == url && !memCacheBody.isNullOrBlank() && now - memCacheAtMs in 0..MEM_CACHE_TTL_MS) {
                return filterDrafts(memCacheBody!!)
            }
            val cacheFile = ctx?.let { File(it.cacheDir, CACHE_FILE) }
            val cachedUrl = prefs?.getString(PREF_CACHE_URL, null)
            val cachedBody = if (cacheFile != null && cacheFile.exists() && cachedUrl == url) {
                runCatching { cacheFile.readText() }.getOrNull()
            } else null
            val cachedEtag = if (cachedUrl == url) prefs?.getString(PREF_ETAG, null) else null
            val res = try {
                fetchJsonWithEtag(url, ua, cachedEtag, cachedBody)
            } catch (e: RateLimitException) {
                prefs?.edit()?.putLong(PREF_COOLDOWN_UNTIL, e.retryAtMs)?.apply()
                throw e
            }
            val doneNow = System.currentTimeMillis()
            memCacheUrl = url
            memCacheBody = res.body
            memCacheAtMs = doneNow
            if (!res.fromNotModified && cacheFile != null) {
                runCatching { cacheFile.writeText(res.body) }
            }
            prefs?.edit()?.apply {
                putString(PREF_CACHE_URL, url)
                if (!res.etag.isNullOrBlank()) putString(PREF_ETAG, res.etag)
                remove(PREF_COOLDOWN_UNTIL)
            }?.apply()
            return filterDrafts(res.body)
        }
    }

    /**
     * インストール中の版に対応するRelease本文を取得する。
     * 主経路は GitHub Releases Atom（api.github.com の回数制限を消費しない、ETagキャッシュ併用）。
     * 取得できなければ API（ETagキャッシュ併用）→ ローカルJSONキャッシュの順に試みる。
     * すべて取得できなければ null を返す（呼び出し側は予備文面にフォールバックし、表示済み記録はしない）。
     */
    fun installedReleaseBody(ctx: Context): String? = runCatching {
        val version = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: return@runCatching null
        val atomBody = runCatching { Logic.atomReleaseBodyFor(version, fetchAtomFeed(ctx)) }.getOrNull()
        if (!atomBody.isNullOrBlank()) return@runCatching atomBody
        val apiBody = runCatching { releaseBodyFromArray(version, fetchReleases(ctx)) }.getOrNull()
        if (!apiBody.isNullOrBlank()) return@runCatching apiBody
        runCatching {
            val prefs = ctx.getSharedPreferences("state", Context.MODE_PRIVATE)
            val file = File(ctx.cacheDir, CACHE_FILE)
            if (file.exists() && prefs.getString(PREF_CACHE_URL, null) == Release.API) {
                releaseBodyFromArray(version, filterDrafts(file.readText()))
            } else null
        }.getOrNull()
    }.getOrNull()

    internal fun releaseBodyFromArray(version: String, releases: JSONArray): String? {
        val pairs = (0 until releases.length()).map { i ->
            val r = releases.getJSONObject(i)
            r.optString("tag_name") to r.optString("body").ifBlank { null }
        }
        return Logic.releaseBodyFor(version, pairs)
    }

    /** 検証失敗や中断で残った一時更新 APK を削除する */
    fun cleanupTempApks(ctx: Context) {
        runCatching {
            ctx.cacheDir.listFiles { f -> f.isFile && (f.name == "update.apk" || (f.name.startsWith("update_") && f.name.endsWith(".apk"))) }
                ?.forEach { it.delete() }
        }
    }

    /** ハッシュ、applicationId、versionCode、署名がすべて合うAPKだけを返す */
    fun download(ctx: Context, found: Found): File {
        cleanupTempApks(ctx)
        val expectedSha = requireValidSha256(found.sha256)
        val file = File(ctx.cacheDir, "update.apk")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            withConnection(found.url, ua = userAgent(ctx), githubApi = false, maxContentBytes = MAX_APK_BYTES) { _, input -> file.outputStream().use { out ->
                val buffer = ByteArray(65536)
                var total = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > MAX_APK_BYTES) throw IOException("APKサイズが上限(${MAX_APK_BYTES / (1024 * 1024)}MB)を超えました")
                    digest.update(buffer, 0, n); out.write(buffer, 0, n)
                }
            } }
            if (!expectedSha.equals(digest.digest().joinToString("") { "%02x".format(it) }, true))
                throw IOException("SHA-256が一致しません")
            @Suppress("DEPRECATION") val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
            val new = ctx.packageManager.getPackageArchiveInfo(file.path, flags) ?: throw IOException("APKとして読めません")
            val old = ctx.packageManager.getPackageInfo(ctx.packageName, flags)
            if (new.packageName != ctx.packageName) throw IOException("別のアプリのAPKです")
            if (new.longVersionCode <= old.longVersionCode) throw IOException("versionCodeが新しくありません")
            if (signers(old).isEmpty() || signers(old) != signers(new)) throw IOException("署名が一致しません")
        } catch (e: Exception) { file.delete(); cleanupTempApks(ctx); throw e }
        return file
    }
    @Suppress("DEPRECATION")
    private fun signers(p: PackageInfo) = (p.signingInfo?.apkContentsSigners ?: p.signatures).orEmpty().map { it.toCharsString() }.toSet()

    /** Shizukuが許可済みなら使い、無ければ標準の確認画面を出す。署名が違えばAndroidが拒否する */
    fun install(ctx: Context, file: File): String = runCatching {
        if (runCatching { Shizuku.pingBinder() && Shizuku.checkSelfPermission() == 0 }.getOrDefault(false)) {
            val m = Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
            m.isAccessible = true
            val proc = m.invoke(null, arrayOf("pm", "install", "-r", "-S", "${file.length()}"), null, null) as Process
            val errBuf = StringBuilder()
            val errThread = Thread {
                runCatching { proc.errorStream.bufferedReader().use { errBuf.append(it.readText()) } }
            }.apply { start() }
            proc.outputStream.use { out -> file.inputStream().use { it.copyTo(out) } }
            val text = proc.inputStream.bufferedReader().use { it.readText() }.trim()
            val code = proc.waitFor()
            errThread.join(3000)
            val err = errBuf.toString().trim()
            val detail = listOf(text, err).filter { it.isNotEmpty() }.joinToString(" / ")
            "Shizuku: $detail (終了コード $code)"
        } else {
            val installer = ctx.packageManager.packageInstaller
            val id = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                .apply { setAppPackageName(ctx.packageName) })
            installer.openSession(id).use { s ->
                s.openWrite("base.apk", 0, file.length()).use { out -> file.inputStream().use { it.copyTo(out) }; s.fsync(out) }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                s.commit(PendingIntent.getBroadcast(ctx, id, Intent(ctx, InstallReceiver::class.java), flags).intentSender)
            }
            "インストールの確認画面を開きます"
        }
    }.getOrElse { "インストール失敗: ${Logic.oneLineError(it.message)}" }
}

class InstallReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(c: Context, i: Intent) {
        val status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION)
            i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)?.let { c.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        else Toast.makeText(c, if (status == 0) "更新しました" else "更新失敗: ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}", Toast.LENGTH_LONG).show()
    }
}
