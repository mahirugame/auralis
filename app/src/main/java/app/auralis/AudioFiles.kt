package app.auralis

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns

/** ファイル選択で開いたURIが再生できる音声ファイルかどうかを、再生前に判定する */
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

    /**
     * 保存済みキューから再生できない項目を除く。ファイルが消えている・読めない・
     * 音声でない項目が残っていると、再起動のたびに同じ曲で落ちてしまうため、
     * 復元前にここで落とす。ライブラリの曲ID（数字・v付き）はそのまま残す。
     */
    fun playableIds(ctx: Context, ids: List<String>): List<String> = ids.filter { id ->
        when {
            id.startsWith("content:") -> runCatching { Uri.parse(id) }.getOrNull()?.let { isAudioUri(ctx, it) } ?: false
            id.startsWith("file:") -> Logic.isAudioExtension(id.substringAfterLast('.', "").substringBefore('?'))
            else -> true
        }
    }
}
