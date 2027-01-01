package app.auralis

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import android.util.LruCache
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.*

/** 埋め込み画像の取得。メモリ+ディスクキャッシュ。再生処理とは独立 */
object ArtworkRepository {
    private val memory = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8192).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount / 1024
    }
    private val missing = LruCache<String, Boolean>(4000)
    private val locks = Array(16) { Mutex() } // 固定数なので増えない
    private val gate = Semaphore(3)
    private val writesSinceTrim = java.util.concurrent.atomic.AtomicInteger(0)
    private const val TRIM_INTERVAL = 32
    @Volatile var uiVisible = true

    private fun cacheKey(key: String, thumbnail: Boolean) = "$key:${if (thumbnail) "565" else "8888"}"

    fun trimMemory(level: Int) {
        when (Logic.artworkTrimAction(level)) {
            1 -> memory.trimToSize(memory.maxSize() / 2)
            2 -> {
                memory.evictAll()
                missing.evictAll()
            }
        }
    }

    fun cached(key: String, thumbnail: Boolean = false): Bitmap? = memory.get(cacheKey(key, thumbnail))

    suspend fun load(
        ctx: Context,
        uri: Uri,
        key: String,
        px: Int,
        thumbnail: Boolean = false,
        forNotification: Boolean = false
    ): Bitmap? {
        val ck = cacheKey(key, thumbnail)
        // アプリ非表示中は通知用1枚以外の新規デコードを停止する
        if (!uiVisible && !forNotification) return memory.get(ck)
        return locks[(ck.hashCode() and Int.MAX_VALUE) % locks.size].withLock {
            memory.get(ck) ?: if (missing.get(key) == true) null else gate.withPermit {
                withContext(Dispatchers.IO) {
                    if (!uiVisible && !forNotification) return@withContext null
                    runCatching { fetch(ctx, uri, key, px, thumbnail) }
                        // 一時的な IO/OOM/デコード失敗を永続 missing にすると復帰後も表示されなくなるため記録しない
                        .onFailure { Log.w("Artwork", "取得失敗 $uri", it) }.getOrNull()
                        ?.also { memory.put(ck, it) }
                }
            }
        }
    }

    private fun fetch(ctx: Context, uri: Uri, key: String, px: Int, thumbnail: Boolean): Bitmap? {
        val dir = File(ctx.cacheDir, "art").apply { mkdirs() }
        val file = File(dir, Logic.fileName(key))
        val config = if (thumbnail) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        if (file.exists()) {
            if (file.length() == 0L) { missing.put(key, true); return null }
            val opts = BitmapFactory.Options().apply { inPreferredConfig = config }
            BitmapFactory.decodeFile(file.path, opts)?.let { return it }
        }
        val r = MediaMetadataRetriever()
        val raw = try { r.setDataSource(ctx, uri); r.embeddedPicture } finally { r.release() }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        if (raw != null) BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        val bitmap = raw?.let {
            BitmapFactory.decodeByteArray(it, 0, it.size,
                BitmapFactory.Options().apply {
                    inSampleSize = Logic.sampleSize(bounds.outWidth, bounds.outHeight, px)
                    inPreferredConfig = config
                })
        }
        if (raw != null && bitmap == null) error("画像が壊れている")
        file.outputStream().use { bitmap?.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        // 毎キャッシュミスでの全ファイル走査を避け、初回と32回書き込みごとに整理する
        if (writesSinceTrim.getAndIncrement() % TRIM_INTERVAL == 0) trim(dir)
        if (bitmap == null) missing.put(key, true)
        return bitmap
    }

    private fun trim(dir: File) {
        val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        var total = 0L
        files.forEachIndexed { i, f -> total += f.length(); if (total > 50_000_000 || i >= 4000) f.delete() }
    }
}
