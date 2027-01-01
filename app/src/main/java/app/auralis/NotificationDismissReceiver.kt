package app.auralis

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 通知スワイプ消去（deleteIntent）を受け取る軽量レシーバー。
 * Android 14〜16 の getService / FGS 制約を避け、完全停止中・抑止中は即座に無視して
 * 稼働中の PlaybackService へ遅延再表示を依頼する。
 */
class NotificationDismissReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != PlaybackNotification.DISMISSED) return
        if (!Logic.shouldAllowDismissBroadcast(
                running = PlaybackService.running,
                stopping = PlaybackService.stoppingFlag,
                suppressed = PlaybackService.suppressedFlag
            )
        ) {
            return
        }
        PlaybackService.onDismissBroadcastReceived()
    }
}
