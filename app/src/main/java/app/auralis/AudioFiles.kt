package app.auralis

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

/**
 * ファイル選択で開いたURIが再生できる音声ファイルかどうかを、再生前に判定する。
 * 拡張子偽装（中身は画像・テキスト等なのに .mp3 という名前）も弾くため、
 * 拡張子/MIMEに加えて実体プローブ（中身からdurationが読めるか）も行う。
 */
object AudioFiles {
    /**
     * MIMEタイプ（音声なら通す）と拡張子の両方を見て判定する。
     * どちらも取れない・読み取れない場合は再生せず弾く（安全側）。
     * 対応していないファイルを再生するとアプリが落ちるため、入口で止める。
     */
    fun isAudioUri(ctx: Context, uri: Uri): Boolean {
        val mime = runCatching { ctx.contentResolver.getType(uri) }.getOrNull()
        if (Logic.isAudioMime(mime)) return true
        val name = displayName(ctx, uri) ?: uri.lastPathSegment
        return Logic.isAudioExtension(name?.substringAfterLast('.', "") ?: "")
    }

    fun displayName(ctx: Context, uri: Uri): String? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    /** 拡張子（表示名優先、取れなければURI末尾）。プローブ判定に使う */
    fun extensionOf(ctx: Context, uri: Uri): String =
        (displayName(ctx, uri) ?: uri.lastPathSegment ?: "").substringAfterLast('.', "").lowercase()

    /** 実体プローブ済み記録（uri|更新時刻）の取得。保存は probeVerified 側で行う */
    private fun probeCache(ctx: Context): Set<String> =
        ctx.getSharedPreferences("state", Context.MODE_PRIVATE).getStringSet("probeOk", emptySet()).orEmpty()

    /**
     * 実体プローブ: MediaMetadataRetriever で duration が読めるかを確認する。
     * - 読める: 中身は音声。再生してよい
     * - 読めないが DSF/DFF・APE・WV・TTA・MIDI・WMA など FFmpegKit 経由で再生する形式:
     *   ここでは弾かず再生時の検証に委ねる（正当な形式を壊さないため）
     * - それ以外: 拡張子を偽装した非音声ファイル等。弾く
     * プローブ済みのURIは更新時刻つきで記録し、次回以降はプローブを省略する。
     */
    fun hasAudioBody(ctx: Context, uri: Uri): Boolean {
        val stamp = stampOf(ctx, uri)
        if (Logic.probeCached(probeCache(ctx), uri.toString(), stamp)) return true
        val ok = runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(ctx, uri)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.let { it > 0 } ?: false
            } finally {
                retriever.release()
            }
        }.getOrDefault(false)
        if (!Logic.probeAllows(extensionOf(ctx, uri), ok)) return false
        if (stamp > 0) {
            val prefs = ctx.getSharedPreferences("state", Context.MODE_PRIVATE)
            prefs.edit().putStringSet("probeOk", Logic.trimProbeCache(probeCache(ctx), Logic.probeKey(uri.toString(), stamp), 500)).apply()
        }
        return true
    }

    /** 更新時刻（プローブ済み記録のキー用）。取れない場合は0で、毎回プローブする */
    fun stampOf(ctx: Context, uri: Uri): Long {
        if (uri.scheme == "file") {
            val path = uri.path ?: return 0
            return runCatching { File(path).lastModified() }.getOrDefault(0)
        }
        // OpenableColumns には DATE_MODIFIED が無い（MediaStore.Files.FileColumns.DATE_MODIFIED の列名）。
        // SAF等のURIでは列が無くても例外にならないよう文字列で問い合わせ、取れなければ0（毎回プローブ）にする
        return runCatching {
            ctx.contentResolver.query(uri, arrayOf("date_modified"), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) * 1000 else 0
            } ?: 0
        }.getOrDefault(0)
    }

    /**
     * 保存済みキューから再生できない項目を除く。ファイルが消えている・読めない・
     * 音声でない項目が残っていると、再起動のたびに同じ曲で落ちてしまうため、
     * 復元前にここで落とす。ライブラリの曲ID（数字・v付き）はそのまま残す。
     * content:/file: の項目は実体プローブも行い、拡張子偽装ファイルも除く。
     */
    fun playableIds(ctx: Context, ids: List<String>): List<String> = ids.filter { id ->
        when {
            id.startsWith("content:") -> runCatching { Uri.parse(id) }.getOrNull()
                ?.let { isAudioUri(ctx, it) && hasAudioBody(ctx, it) } ?: false
            id.startsWith("file:") -> {
                val uri = runCatching { Uri.parse(id) }.getOrNull() ?: return@filter false
                Logic.isAudioExtension(Logic.audioExtensionOf(id)) && hasAudioBody(ctx, uri)
            }
            else -> true
        }
    }
}
