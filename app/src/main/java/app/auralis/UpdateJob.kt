package app.auralis

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 更新のダウンロード＋検証＋インストールの共有状態。
 *
 * 以前は設定画面（UpdatePanel）の rememberCoroutineScope で実行していたため、
 * 別画面へ移動すると表示が消え、処理も止まりやすかった。
 * この object に状態を持たせ、実際の処理は UpdateService（Foreground Service）で
 * 画面のライフサイクルと切り離して行う。画面はここを読むだけ。
 */
object UpdateJob {
    enum class Phase { IDLE, CHECKING, DOWNLOADING, VERIFYING, INSTALLING, DONE, FAILED }

    var phase by mutableStateOf(Phase.IDLE)
        private set
    var message by mutableStateOf("")
        private set
    /** 見つかった新しい版（確認画面でボタンを出すために保持する） */
    var found by mutableStateOf<Updater.Found?>(null)
        private set
    val busy: Boolean
        get() = phase == Phase.CHECKING || phase == Phase.DOWNLOADING || phase == Phase.VERIFYING || phase == Phase.INSTALLING

    @Synchronized
    fun beginChecking(): Boolean {
        if (busy) return false
        phase = Phase.CHECKING
        message = "確認中…"
        return true
    }

    @Synchronized
    fun checked(f: Updater.Found?, text: String) {
        found = f
        message = text
        phase = if (f != null) Phase.IDLE else Phase.DONE
    }

    @Synchronized
    fun checkFailed(text: String) {
        found = null
        message = text
        phase = Phase.FAILED
    }

    /** ダウンロード開始。既に実行中なら false（多重起動しない） */
    @Synchronized
    fun beginDownload(f: Updater.Found): Boolean {
        if (busy) return false
        found = f
        phase = Phase.DOWNLOADING
        message = "ダウンロードと検証中…"
        return true
    }

    @Synchronized
    fun setPhase(p: Phase, text: String) {
        phase = p
        message = text
    }

    @Synchronized
    fun finish(text: String, success: Boolean) {
        message = text
        phase = if (success) Phase.DONE else Phase.FAILED
        if (!success) found = null
    }

    /** 完了・失敗の表示を消して通常状態へ戻す（次回の確認を可能にする） */
    @Synchronized
    fun reset() {
        if (busy) return
        phase = Phase.IDLE
        message = ""
        found = null
    }
}
