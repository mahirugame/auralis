package app.auralis

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class Check(val label: String) { VERIFIED("検証済み"), PARTIAL("一部検証済み"), UNVERIFIED("未検証"), PROBLEM("問題あり") }

/** 検証状況の唯一の定義。READMEの表もここから作る */
object Safety {
    const val DISCLAIMER = "Auralisには、すべての端末・機器・使用環境での安全性および正常動作が完全には確認されていない機能が含まれる場合があります。未検証または検証が不十分な機能については、予期しない動作や機器との互換性の問題が発生する可能性があります。利用前に各機能の検証状況と注意事項を必ず確認してください。開発者は、合理的に予見できない環境依存の問題や、未検証機能の利用に伴う問題について、すべての責任を負えるものではありません。ただし、適用される法律上認められない範囲まで責任を免除するものではありません。"
    val features = listOf(
        Triple("通常出力での再生", Check.PARTIAL, "開発版で利用者の端末1台とUSB DACの再生を確認。0.1 Betaは未確認"),
        Triple("USB直接出力（DoP・ネイティブDSD含む）", Check.PROBLEM, "大音量ノイズの報告があり無効化中"),
        Triple("Bluetooth再生・操作", Check.PROBLEM, "再生開始や停止の不具合報告があり、修正は未確認"),
        Triple("外部メディアボタン", Check.UNVERIFIED, "実機確認なし"),
        Triple("端末管理者", Check.PARTIAL, "開発版で一覧に表示されることを利用者が確認"),
        Triple("バックグラウンド・画面消灯中の再生", Check.UNVERIFIED, "長時間の確認なし"),
        Triple("再生キューの復元・再起動後の動作", Check.UNVERIFIED, "実機確認なし"),
        Triple("スリープタイマー", Check.UNVERIFIED, "実機確認なし"),
        Triple("音量上限・急な音量上昇の停止", Check.UNVERIFIED, "安全装置として頼らず、小さい音量から始めてください"),
        Triple("通知の操作", Check.UNVERIFIED, "実機確認なし"),
        Triple("DSD・APEなどの変換再生、MIDI", Check.UNVERIFIED, "実機確認なし"),
        Triple("ファイルブラウズ", Check.UNVERIFIED, "0.1 Betaで追加"),
        Triple("自動更新・フィードバック送信", Check.UNVERIFIED, "公開前のため通信未確認"),
        Triple("Shizuku連携", Check.UNVERIFIED, "実機確認なし"),
        Triple("Android 9〜16の互換性", Check.UNVERIFIED, "版ごとの確認なし"))
}

@Composable
fun SafetyPanel() {
    Text(Safety.DISCLAIMER, style = MaterialTheme.typography.bodySmall)
    Safety.features.forEach { (name, check, note) ->
        Column(Modifier.padding(top = 6.dp)) {
            Text("【${check.label}】$name", color = when (check) { Check.PROBLEM -> StatusColors.error; Check.VERIFIED -> StatusColors.success; else -> StatusColors.warning })
            Text(note, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
fun Caution(text: String) = Text("注意: $text", color = StatusColors.warning, style = MaterialTheme.typography.bodySmall)

/**
 * 旧バージョンから更新して初めて開いたときに、その版の更新内容を一度だけ表示する。
 * 表示した版を SharedPreferences に保存するので、閉じれば再表示しない。
 * 新規インストール（保存済みの版が無い）では表示しない。
 * 本文は GitHub Release（インストール中の版に対応するタグ）の本文を取得して表示する。
 * 取得が終わるまでは何も表示しない（ダイアログ自体を描画しない）。
 * オフライン等で取得できないときは予備文面（Logic.updateNoticeFallback）を表示するが、
 * その場合は表示済みとして記録しない（次回オンライン時に正しい本文を表示し直す）。
 */
@Composable
fun UpdateNotice(firstRunShowing: Boolean = false) {
    val ctx = LocalContext.current
    val p = remember { ctx.getSharedPreferences("state", Context.MODE_PRIVATE) }
    val version = remember { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "" }
    val seen = remember { p.getString("notifiedVersion", null) }
    // 0.2以前から更新した場合は notifiedVersion がまだ無いため、初回確認で保存された版で判定する。
    // 新規インストール（どちらも無い／現在の版）では表示しない。
    val prevSeen = remember { p.getString("safetyAccepted", null) }
    val shouldShow = Logic.shouldShowUpdateNotice(version, seen, prevSeen, firstRunShowing)
    // 表示状態: 取得中（Loading）は何も表示しない。取得完了後に Ready / Failed へ遷移する
    var state by remember { mutableStateOf<Logic.NoticeState>(Logic.NoticeState.Loading) }
    var dismissed by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(shouldShow) {
        if (shouldShow) {
            val body = withContext(Dispatchers.IO) {
                runCatching { Updater.installedReleaseBody(ctx) }.getOrNull()
            }
            // 取得が完了（成功・失敗・タイムアウトを含む）して初めて状態を確定させる
            state = Logic.noticeStateOf(body)
        }
    }
    if (shouldShow && !dismissed && Logic.noticeShouldShow(state)) AlertDialog({}, title = { Text("Auralis $version に更新しました") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("更新内容")
            val s = state
            if (s is Logic.NoticeState.Ready) {
                Text(Logic.noticeBodyText(s.body), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
            } else {
                // 取得失敗が確定したときだけ表示する予備文面。定義は Logic.updateNoticeFallback
                Text(Logic.updateNoticeFallback, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
            }
        } },
        confirmButton = { IconLabelButton({
            // 本文が取れたときだけ表示済みとして記録する。予備文面では記録せず、
            // 次回オンラインで開いたときに正しい本文を表示し直せるようにする
            if (Logic.noticeShouldRecord(state)) p.edit().putString("notifiedVersion", version).apply()
            dismissed = true
        }, IconCheck, "閉じる") })
}

/** 版ごとに一度、利用前に注意事項を確認してもらう */
@Composable
fun FirstRunNotice(onAccepted: () -> Unit = {}) {
    val ctx = LocalContext.current
    val p = remember { ctx.getSharedPreferences("state", Context.MODE_PRIVATE) }
    val version = remember { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "" }
    var show by remember { mutableStateOf(p.getString("safetyAccepted", "") != version) }
    if (show) AlertDialog({}, title = { Text("ご利用の前に") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { SafetyPanel() } },
        confirmButton = { IconLabelButton({ p.edit().putString("safetyAccepted", version).apply(); show = false; onAccepted() }, IconCheck, "確認しました") })
}
