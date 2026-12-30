package app.auralis

import android.content.*
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import android.view.KeyEvent

/**
 * Media3標準の受信部の代わり。再開できない状態でサービスを前面起動すると
 * 時間切れで落ちるため、起動前に確認する。
 */
class ResumeReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MEDIA_BUTTON) return
        Log.i("Auralis", "メディアキー受信")
        val key = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return
        if (PlaybackService.running && key.action == KeyEvent.ACTION_DOWN && key.keyCode in listOf(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS)) {
            runCatching { context.startService(Intent(intent).setClass(context, PlaybackService::class.java)) }
                .onSuccess { return }
        }
        if (key.action != KeyEvent.ACTION_DOWN || key.repeatCount != 0 || key.keyCode !in listOf(
                KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK)) return
        try {
            val p = context.getSharedPreferences("state", Context.MODE_PRIVATE)
            val resume = Logic.resumeState(p.getString("queue", ""), p.getInt("index", 0), p.getLong("pos", 0)) ?: return
            val current = resume.ids[resume.index]
            val need = if (Build.VERSION.SDK_INT >= 33 && current.startsWith("v")) android.Manifest.permission.READ_MEDIA_VIDEO
                else Logic.audioReadPermissionName(Build.VERSION.SDK_INT)
            val persisted = context.contentResolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri.toString() }.toSet()
            if (!Logic.canRead(current, context.checkSelfPermission(need) == PackageManager.PERMISSION_GRANTED, persisted)) return
            context.startForegroundService(Intent(intent).setClass(context, PlaybackService::class.java))
        } catch (e: RuntimeException) {
            Log.w("Auralis", "外部再生を開始できない", e)
        }
    }
}
