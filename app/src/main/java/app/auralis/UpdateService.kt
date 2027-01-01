package app.auralis

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 更新APKのダウンロード＋検証＋インストールを画面から切り離して行う Foreground Service。
 *
 * - 開始直後（onStartCommand）に startForeground する。targetSdk 36 では
 *   サービス種別 dataSync をマニフェストに宣言し、権限 FOREGROUND_SERVICE_DATA_SYNC が必要。
 * - 通知チャンネルは IMPORTANCE_LOW。通知許可が無い端末でも前台サービスとして動作する
 *   （表示は省略されるが処理は続く）。
 * - 処理は Service 自身の CoroutineScope（SupervisorJob）で実行し、
 *   画面（Composable）の再生成・別画面移動ではキャンセルされない。
 * - 多重起動は UpdateJob.beginDownload のガードと、Service 内の実行中フラグで防ぐ。
 * - 完了／失敗時は共有状態 UpdateJob を更新し、通知を外して自分で終了する。
 */
class UpdateService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // 実行中フラグ。onStartCommand が連続で呼ばれてもダウンロードを二重に走らせないため、
    // 取得（compareAndSet）を原子的に行う。画面の再表示で Service が再起動されてもここで弾く。
    private val running = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var currentText = "更新を処理中…"

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val url = intent?.getStringExtra(EXTRA_URL)
        val sha = intent?.getStringExtra(EXTRA_SHA)
        val tag = intent?.getStringExtra(EXTRA_TAG)
        val name = intent?.getStringExtra(EXTRA_NAME)
        // 必須パラメータが欠けた場合は即終了（前台化もしない）
        if (url.isNullOrEmpty() || tag.isNullOrEmpty() || name.isNullOrEmpty()) {
            // 実行中の処理がある場合はそちらを優先し、状態を上書きしない
            if (!running.get()) UpdateJob.finish("中止しました: 更新情報が不足しています", false)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        // 開始直後に前台化する（Android の ANR／クラッシュ回避要件）
        val alreadyRunning = running.get()
        startForegroundCompat(buildNotification(if (alreadyRunning) currentText else "ダウンロードと検証中… $tag", ongoing = true))
        // 原子的に取得を試みる。既に実行中なら何もせず既存処理を継続する（二重起動しない）
        if (!running.compareAndSet(false, true)) return START_NOT_STICKY
        currentText = "ダウンロードと検証中… $tag"
        val found = Updater.Found(url, sha?.takeIf { it.length == 64 }, tag, name)
        scope.launch {
            try {
                UpdateJob.setPhase(UpdateJob.Phase.DOWNLOADING, "ダウンロードと検証中…")
                currentText = "ダウンロードと検証中… $tag"
                updateNotification(currentText, ongoing = true)
                val file = withContext(Dispatchers.IO) { Updater.download(applicationContext, found) }
                UpdateJob.setPhase(UpdateJob.Phase.VERIFYING, "ダウンロードと検証中…")
                UpdateJob.setPhase(UpdateJob.Phase.INSTALLING, "ダウンロードと検証中…")
                currentText = "インストールの準備中… $tag"
                updateNotification(currentText, ongoing = true)
                val text = withContext(Dispatchers.IO) { Updater.install(applicationContext, file) }
                if (text.startsWith("インストール失敗:")) runCatching { file.delete() }
                UpdateJob.finish(text, true)
                currentText = "更新の準備ができました $tag"
                updateNotification(currentText, ongoing = false)
            } catch (e: Exception) {
                UpdateJob.finish("中止しました: ${Logic.oneLineError(e.message)}", false)
                currentText = "更新に失敗しました $tag"
                updateNotification(currentText, ongoing = false)
            } finally {
                running.set(false)
                // 前台状態を解いて終了する。完了通知は通常通知として残す。
                stopForeground(STOP_FOREGROUND_DETACH)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // API 35+ dataSync 前台サービスの上限時間到達時にクラッシュさせず安全終了する
        scope.cancel()
        running.set(false)
        UpdateJob.finish("中止しました: 時間切れ", false)
        currentText = "更新が時間切れになりました"
        updateNotification(currentText, ongoing = false)
        stopForeground(STOP_FOREGROUND_DETACH)
        stopSelf(startId)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun buildNotification(text: String, ongoing: Boolean): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "アプリの更新", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) }
        )
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notif_note)
            .setContentTitle("Auralis の更新")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
    }

    private fun updateNotification(text: String, ongoing: Boolean) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text, ongoing))
    }

    companion object {
        const val CHANNEL = "update"
        const val NOTIF_ID = 2002
        const val EXTRA_URL = "url"
        const val EXTRA_SHA = "sha"
        const val EXTRA_TAG = "tag"
        const val EXTRA_NAME = "name"

        /** 画面から呼ぶ起動口。権限が無くても例外を投げず、失敗を共有状態に残す */
        fun start(ctx: Context, f: Updater.Found): Boolean {
            if (!UpdateJob.beginDownload(f)) return false
            return try {
                val i = Intent(ctx, UpdateService::class.java)
                    .putExtra(EXTRA_URL, f.url)
                    .putExtra(EXTRA_SHA, f.sha256)
                    .putExtra(EXTRA_TAG, f.tag)
                    .putExtra(EXTRA_NAME, f.name)
                ContextCompat.startForegroundService(ctx, i)
                true
            } catch (e: Exception) {
                UpdateJob.finish("中止しました: ${Logic.oneLineError(e.message)}", false)
                false
            }
        }
    }
}
