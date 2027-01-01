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

    private fun <T> withConnection(url: String, block: (java.io.InputStream) -> T): T {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000; readTimeout = 60000
            setRequestProperty("User-Agent", "Auralis")
        }
        try {
            val code = conn.responseCode
            if (code != 200) {
                runCatching { conn.errorStream?.use { it.readBytes() } }
                throw IOException(if (code == 404) "公開されたリリースがありません" else "HTTP $code")
            }
            return conn.inputStream.use(block)
        } finally {
            conn.disconnect()
        }
    }

    fun check(ctx: Context, beta: Boolean): Found? {
        val releases = fetchReleases()
        val installed = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
        var best: Found? = null
        for (i in 0 until releases.length()) {
            val r = releases.getJSONObject(i)
            if (r.optBoolean("draft") || r.optBoolean("prerelease") && !beta) continue
            val tag = r.getString("tag_name")
            if (!Logic.isNewer(tag, best?.tag ?: installed)) continue
            val assets = r.getJSONArray("assets")
            val candidates = mutableListOf<Triple<String, String, String?>>()
            for (j in 0 until assets.length()) {
                val a = assets.getJSONObject(j)
                val name = a.getString("name")
                val url = a.getString("browser_download_url")
                if (!name.endsWith(".apk") || !url.startsWith("${Release.WEB}/releases/download/")) continue
                val sha = a.optString("digest").removePrefix("sha256:").takeIf { it.length == 64 }
                candidates.add(Triple(name, url, sha))
            }
            val pickedName = Logic.pickApkAssetName(Build.SUPPORTED_ABIS.toList(), candidates.map { it.first })
            val picked = pickedName?.let { n -> candidates.firstOrNull { it.first == n } }
            if (picked != null) {
                best = Found(picked.second, picked.third, tag, picked.first)
            }
        }
        return best
    }

    /** GitHub Releases一覧（プレリリース含む。draftは除く）。更新チェックと更新内容表示で共用する */
    fun fetchReleases(): JSONArray {
        val all = JSONArray(withConnection(Release.API) { it.bufferedReader().use { r -> r.readText() } })
        val kept = JSONArray()
        for (i in 0 until all.length()) {
            val r = all.getJSONObject(i)
            if (!r.optBoolean("draft")) kept.put(r)
        }
        return kept
    }

    /**
     * インストール中の版に対応するRelease本文を取得する。未認証APIの前提。
     * オフライン・APIエラー・該当タグなし・本文なしのときは null を返す
     * （呼び出し側は予備文面にフォールバックし、例外で起動を止めない）。
     */
    fun installedReleaseBody(ctx: Context): String? = runCatching {
        val version = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: return@runCatching null
        val releases = fetchReleases()
        val pairs = (0 until releases.length()).map { i ->
            val r = releases.getJSONObject(i)
            r.optString("tag_name") to r.optString("body").ifBlank { null }
        }
        Logic.releaseBodyFor(version, pairs)
    }.getOrNull()

    /** ハッシュ、applicationId、versionCode、署名がすべて合うAPKだけを返す */
    fun download(ctx: Context, found: Found): File {
        val file = File(ctx.cacheDir, "update.apk")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            withConnection(found.url) { input -> file.outputStream().use { out ->
                val buffer = ByteArray(65536)
                while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n); out.write(buffer, 0, n) }
            } }
            // digest 未提供の旧リリース互換のため sha256 が null の場合はスキップし、署名・packageName・versionCode 検証を必須とする
            if (found.sha256 != null && !found.sha256.equals(digest.digest().joinToString("") { "%02x".format(it) }, true))
                throw IOException("SHA-256が一致しません")
            @Suppress("DEPRECATION") val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
            val new = ctx.packageManager.getPackageArchiveInfo(file.path, flags) ?: throw IOException("APKとして読めません")
            val old = ctx.packageManager.getPackageInfo(ctx.packageName, flags)
            if (new.packageName != ctx.packageName) throw IOException("別のアプリのAPKです")
            if (new.longVersionCode <= old.longVersionCode) throw IOException("versionCodeが新しくありません")
            if (signers(old).isEmpty() || signers(old) != signers(new)) throw IOException("署名が一致しません")
        } catch (e: Exception) { file.delete(); throw e }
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
    }.getOrElse { "インストール失敗: ${it.message}" }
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
