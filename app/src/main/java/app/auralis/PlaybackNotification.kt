@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.auralis

import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.*
import com.google.common.collect.ImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.security.MessageDigest

/**
 * 再生中の通知。時間、再生バー、ランダム/リピート、次の曲を自前のレイアウトで出す。
 * Android標準のメディアカードは残り時間や次の曲を出せないため。設定で標準へ戻せる(notifDetail)。
 * 時間はChronometerが自分で進むので、通知の更新が必要なのは再生バーだけ。
 */
class PlaybackNotification(private val ctx: Context, private val wanted: () -> Boolean) : MediaNotification.Provider {
    companion object {
        const val ID = DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID
        const val CHANNEL = "playback"
        const val SHUFFLE = "app.auralis.SHUFFLE"
        const val REPEAT = "app.auralis.REPEAT"
        const val PLAY_PAUSE = "app.auralis.PLAY_PAUSE"
        const val NEXT = "app.auralis.NEXT"
        const val PREV = "app.auralis.PREV"
        const val STOP = "app.auralis.STOP"
        const val SEEK = "app.auralis.SEEK"
        const val DISMISSED = "app.auralis.NOTIF_DISMISSED"
        private val SEEK_PARTS = intArrayOf(R.id.seek0, R.id.seek1, R.id.seek2, R.id.seek3, R.id.seek4, R.id.seek5, R.id.seek6, R.id.seek7, R.id.seek8, R.id.seek9,
            R.id.seek10, R.id.seek11, R.id.seek12, R.id.seek13, R.id.seek14, R.id.seek15, R.id.seek16, R.id.seek17, R.id.seek18, R.id.seek19)

        fun shuffleIcon(on: Boolean) = if (on) R.drawable.ic_shuffle_on else R.drawable.ic_shuffle_off
        fun repeatIcon(mode: Int) = when (mode) {
            Player.REPEAT_MODE_ONE -> R.drawable.ic_repeat_one_on
            Player.REPEAT_MODE_ALL -> R.drawable.ic_repeat_on
            else -> R.drawable.ic_repeat_off
        }
        fun shuffleName(on: Boolean) = "ランダム再生 " + if (on) "ON" else "OFF"
        fun repeatName(mode: Int) = "リピート " + listOf("OFF", "1曲", "全曲")[mode]

        /** Android標準カード（detailed == false 時）と車載機などに出すボタン。detailed == true の自前レイアウトは notif_small/notif_big で制御 */
        fun buttons(p: Player): List<CommandButton> = listOf(
            CommandButton.Builder().setSessionCommand(SessionCommand(SHUFFLE, Bundle.EMPTY)).setIconResId(shuffleIcon(p.shuffleModeEnabled))
                .setDisplayName(shuffleName(p.shuffleModeEnabled)).build(),
            CommandButton.Builder().setSessionCommand(SessionCommand(REPEAT, Bundle.EMPTY)).setIconResId(repeatIcon(p.repeatMode))
                .setDisplayName(repeatName(p.repeatMode)).build(),
            // Android 13–16 の標準 MediaStyle は右上固定の × 配置を許さないため、カスタム操作ボタンとして提供する
            CommandButton.Builder().setSessionCommand(SessionCommand(STOP, Bundle.EMPTY)).setIconResId(R.drawable.ic_notif_close)
                .setDisplayName("停止して閉じる").build())
    }

    private val nm = ctx.getSystemService(NotificationManager::class.java)
    private val standard = DefaultMediaNotificationProvider(ctx)
    private var session: MediaSession? = null
    private var actions: MediaNotification.ActionFactory? = null
    private var lastCustomLayout: ImmutableList<CommandButton> = ImmutableList.of()
    private var lastCallback: MediaNotification.Provider.Callback? = null
    private var art: Bitmap? = null
    private var artFrom: Any? = null
    private val artScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var base = 0L // 曲の先頭にあたる時刻
    private var channelReady = false
    @Volatile var suppressed = false

    private val shuffle = service(1, Intent(SHUFFLE))
    private val repeat = service(2, Intent(REPEAT))
    // Android 14+ で FGS 解除後やサービス再起動直後でも再開系操作を落とさないよう getForegroundService を使う
    private val playPause = fgService(3, Intent(PLAY_PAUSE))
    private val nextAction = fgService(4, Intent(NEXT))
    private val prevAction = fgService(5, Intent(PREV))
    private val stopAction = service(6, Intent(STOP))
    // スワイプ消去検知用。Android 14〜16 の getService 制限を避けるため軽量 BroadcastReceiver を使う
    private val deleteAction = PendingIntent.getBroadcast(
        ctx,
        7,
        Intent(DISMISSED).setClass(ctx, NotificationDismissReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
    private val seeks = List(SEEK_PARTS.size) { i -> service(100 + i, Intent(SEEK).putExtra("at", Logic.seekPart(i, SEEK_PARTS.size))) }
    private fun service(code: Int, i: Intent) = PendingIntent.getService(ctx, code, i.setClass(ctx, PlaybackService::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    private fun fgService(code: Int, i: Intent): PendingIntent {
        val intent = i.setClass(ctx, PlaybackService::class.java)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        return PendingIntent.getForegroundService(ctx, code, intent, flags)
    }

    private fun ensureChannel() {
        if (channelReady) return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "再生中の曲", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        channelReady = true
    }

    /** 通知の許可がない時は、許可なしでも出せる標準のメディア通知にする */
    val detailed get() = wanted() && nm.areNotificationsEnabled()

    private fun enforceOngoingAndDelete(n: Notification): Notification {
        n.flags = n.flags or Notification.FLAG_ONGOING_EVENT
        n.deleteIntent = deleteAction
        return n
    }

    override fun createNotification(session: MediaSession, customLayout: ImmutableList<CommandButton>,
                                    actionFactory: MediaNotification.ActionFactory, callback: MediaNotification.Provider.Callback): MediaNotification {
        this.session = session; actions = actionFactory; lastCustomLayout = customLayout; lastCallback = callback
        if (!detailed) {
            val mn = standard.createNotification(session, customLayout, actionFactory, callback)
            return MediaNotification(mn.notificationId, enforceOngoingAndDelete(mn.notification))
        }
        loadArt(session)
        return MediaNotification(ID, build(session, actionFactory))
    }
    override fun handleCustomCommand(session: MediaSession, action: String, extras: Bundle) = false

    /** 表示中の通知を書き換える。immediate=true のときは操作直後なので activeNotifications IPC を省いて即座に更新する */
    fun refresh(immediate: Boolean = false) {
        if (suppressed) return
        val s = session ?: return
        val a = actions ?: return
        if (!detailed || s.player.mediaItemCount == 0) return
        if (!immediate && nm.activeNotifications.none { it.id == ID }) return
        loadArt(s)
        nm.notify(ID, build(s, a))
    }

    /** getForegroundService 起動時（5秒ルール）に通知を生成・返す */
    fun buildCurrent(s: MediaSession): Notification? {
        val a = actions ?: return null
        if (!detailed) {
            val cb = lastCallback ?: return null
            return enforceOngoingAndDelete(standard.createNotification(s, lastCustomLayout, a, cb).notification)
        }
        loadArt(s)
        return build(s, a)
    }

    private fun artKeyOf(meta: MediaMetadata, itemUri: android.net.Uri?): String? {
        val bytes = meta.artworkData
        if (bytes != null && bytes.isNotEmpty()) {
            val sha = MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }
            return "d:$sha"
        }
        meta.artworkUri?.toString()?.takeIf { it.isNotEmpty() }?.let { return "u:$it" }
        return itemUri?.toString()?.takeIf { it.isNotEmpty() }?.let { "m:$it" }
    }

    private fun loadArt(s: MediaSession) {
        val meta: MediaMetadata = s.player.mediaMetadata
        val curItem = s.player.currentMediaItem
        val curUri = curItem?.localConfiguration?.uri
        val key = artKeyOf(meta, curUri)
        if (key == artFrom) return
        artFrom = key; art = null
        val hasMetaArt = (meta.artworkData != null && meta.artworkData!!.isNotEmpty()) || meta.artworkUri != null
        val job = if (hasMetaArt) s.bitmapLoader.loadBitmapFromMetadata(meta) else null
        if (job != null) {
            job.addListener({
                val loaded = runCatching { job.get() }.getOrNull()
                if (loaded != null && artFrom == key) { art = rounded(loaded); refresh() }
            }, ContextCompat.getMainExecutor(ctx))
        } else if (curUri != null && key != null) {
            val px = (56 * ctx.resources.displayMetrics.density).toInt().coerceAtLeast(56)
            val cacheId = curItem.mediaId.ifEmpty { curUri.toString() }
            artScope.launch {
                val loaded = ArtworkRepository.load(ctx, curUri, "$cacheId|notif|$px", px, thumbnail = true, forNotification = true)
                if (loaded != null && artFrom == key) { art = rounded(loaded); refresh() }
            }
        }
    }
    private fun rounded(src: Bitmap): Bitmap {
        val d = ctx.resources.displayMetrics.density
        val px = (56 * d).toInt()
        val square = android.media.ThumbnailUtils.extractThumbnail(src, px, px)
        return Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888).also {
            Canvas(it).drawRoundRect(0f, 0f, px.toFloat(), px.toFloat(), 8 * d, 8 * d,
                Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = BitmapShader(square, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) })
        }
    }

    private fun title(p: Player, i: Int): String {
        if (i !in 0 until p.mediaItemCount) return "" // キューが空になった直後
        val item = p.getMediaItemAt(i)
        return item.mediaMetadata.title?.toString() ?: item.localConfiguration?.uri?.lastPathSegment ?: "曲 ${i + 1}"
    }

    private fun build(s: MediaSession, a: MediaNotification.ActionFactory): Notification {
        ensureChannel()
        val p = s.player
        val current = title(p, p.currentMediaItemIndex)
        // 再生順(ランダムを含む)での次の曲。実際に次へ進む時と同じ値
        val next = p.nextMediaItemIndex.let { if (it == C.INDEX_UNSET) null else title(p, it) }
        val nextText = Logic.nextText(p.repeatMode == Player.REPEAT_MODE_ONE, next)
        val playing = Logic.notifPlaying(p.playWhenReady, p.playbackState, Player.STATE_ENDED)
        val views = listOf(R.layout.notif_small, R.layout.notif_big).map { layout ->
            RemoteViews(ctx.packageName, layout).apply {
                setTextViewText(R.id.title, current)
                time(this, p, playing)
                setImageViewResource(R.id.play, if (playing) R.drawable.ic_notif_pause else R.drawable.ic_notif_play)
                setContentDescription(R.id.play, if (playing) "一時停止" else "再生")
                setOnClickPendingIntent(R.id.play, playPause)
                setOnClickPendingIntent(R.id.next, nextAction)
                if (layout == R.layout.notif_big) big(this, p, nextText)
            }
        }
        return NotificationCompat.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_notif_note)
            .setContentTitle(current).setContentText("次の曲: $nextText")
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(views[0]).setCustomBigContentView(views[1])
            .addAction(R.drawable.ic_notif_close, "停止して閉じる", stopAction)
            .setContentIntent(s.sessionActivity).setOngoing(true).setDeleteIntent(deleteAction)
            .setOnlyAlertOnce(true).setShowWhen(false)
            .setColor(ContextCompat.getColor(ctx, R.color.notif_on))
            .setPriority(NotificationCompat.PRIORITY_LOW).setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE).build()
    }

    private fun big(v: RemoteViews, p: Player, nextText: String) = v.run {
        val artist = p.mediaMetadata.artist?.toString().orEmpty()
        setTextViewText(R.id.artist, artist)
        setViewVisibility(R.id.artist, if (artist.isEmpty()) View.GONE else View.VISIBLE)
        art.let { if (it != null) setImageViewBitmap(R.id.art, it) else setImageViewResource(R.id.art, R.drawable.notif_no_art) }
        setTextViewText(R.id.next_label, if (p.shuffleModeEnabled) "次の曲（ランダム）" else "次の曲")
        setTextViewText(R.id.next_title, nextText)
        setOnClickPendingIntent(R.id.prev, prevAction)
        setOnClickPendingIntent(R.id.stop, stopAction)
        toggle(this, R.id.shuffle, shuffleIcon(p.shuffleModeEnabled), p.shuffleModeEnabled, shuffleName(p.shuffleModeEnabled), shuffle)
        toggle(this, R.id.repeat, repeatIcon(p.repeatMode), p.repeatMode != Player.REPEAT_MODE_OFF, repeatName(p.repeatMode), repeat)
        SEEK_PARTS.forEachIndexed { i, id -> setOnClickPendingIntent(id, seeks[i]) }
    }
    private fun toggle(v: RemoteViews, id: Int, icon: Int, on: Boolean, name: String, tap: PendingIntent) {
        v.setImageViewResource(id, icon)
        v.setInt(id, "setBackgroundResource", if (on) R.drawable.notif_toggle_on else R.drawable.notif_toggle_off)
        v.setContentDescription(id, name)
        v.setOnClickPendingIntent(id, tap)
    }

    private fun time(v: RemoteViews, p: Player, playing: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val pos = p.currentPosition.coerceAtLeast(0)
        val len = p.duration
        val known = len != C.TIME_UNSET && len > 0
        // 読み取りの揺れで秒が戻って見えないよう、小さい差は無視する
        if (!playing || Math.abs(now - pos - base) > 400) base = now - pos
        v.setChronometer(R.id.elapsed, base, null, playing)
        v.setViewVisibility(R.id.left, if (known) View.VISIBLE else View.GONE)
        v.setChronometerCountDown(R.id.left, true)
        v.setString(R.id.left, "setFormat", "残り %s") // 最初の1秒も「残り」が付くよう、時刻より先に入れる
        if (known) v.setChronometer(R.id.left, base + len, "残り %s", playing)
        if (!playing) { // 停止中の時計は、後から描き直されると今の時刻で計算してしまうので文字で固定する
            v.setTextViewText(R.id.elapsed, android.text.format.DateUtils.formatElapsedTime(pos / 1000))
            if (known) v.setTextViewText(R.id.left, "残り " + android.text.format.DateUtils.formatElapsedTime((len - pos).coerceAtLeast(0) / 1000))
        }
        v.setProgressBar(R.id.bar, 1000, Logic.permille(pos, if (known) len else 0), false)
    }
}
