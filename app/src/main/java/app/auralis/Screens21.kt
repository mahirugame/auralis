package app.auralis

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.arthenica.ffmpegkit.FFmpegKit
import kotlinx.coroutines.*

/** 縦スライダー型のグラフィックEQ。保存先は従来と同じ eqOn / eq0.. */
@Composable
fun EqScreen(vm: MainViewModel) {
    val ctx = LocalContext.current
    val p = remember { ctx.getSharedPreferences("state", Context.MODE_PRIVATE) }
    var n by remember { mutableIntStateOf(0) }
    val bands = p.getString("eqBands", null)?.split(",")?.mapNotNull { it.toIntOrNull() } ?: listOf(60, 230, 910, 3600, 14000)
    BackHandler { vm.showEq = false }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp)) {
        val on = remember(n) { p.getBoolean("eqOn", false) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("イコライザー", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            Switch(on, { p.edit().putBoolean("eqOn", it).apply(); n++ })
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("フラット", "低音", "高音", "ボーカル", "ロック").forEach { name ->
                AssistChip({
                    val e = p.edit().putBoolean("eqOn", true)
                    bands.forEachIndexed { i, hz -> e.putInt("eq$i", Logic.eqPreset(name, hz)) }
                    e.apply(); n++
                }, { Text(name) }, modifier = Modifier.heightIn(min = 40.dp))
            }
        }
        Row(Modifier.fillMaxWidth().weight(1f).padding(vertical = 8.dp)) {
            bands.forEachIndexed { i, hz ->
                var v by remember(n) { mutableFloatStateOf(p.getInt("eq$i", 0).toFloat()) }
                Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("%+d".format(v.toInt()))
                    Box(Modifier.weight(1f), Alignment.Center) {
                        Slider(v, { v = it; p.edit().putInt("eq$i", it.toInt()).apply() }, enabled = on, valueRange = -10f..10f,
                            modifier = Modifier.graphicsLayer { rotationZ = 270f; transformOrigin = TransformOrigin(0f, 0f) }
                                .layout { m, c ->
                                    val pl = m.measure(Constraints(c.minHeight, c.maxHeight, c.minWidth, c.maxWidth))
                                    layout(pl.height, pl.width) { pl.place(-pl.width, 0) }
                                })
                    }
                    Text(if (hz >= 1000) "${hz / 1000}k" else "$hz")
                }
            }
        }
        IconLabelButton({ vm.showEq = false }, IconClose, "閉じる", modifier = Modifier.align(Alignment.CenterHorizontally))
    }
}

/** 可逆の曲を再生中だけ出す確認ボタン */
@Composable
fun AuthenticityCheck(vm: MainViewModel, id: String) {
    val info = vm.formats[id]?.takeIf { it.lossless } ?: return
    if (info.bits == 1) return // DSDはこの方法の対象外
    val ctx = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var result by remember(id) { mutableStateOf("") }
    OutlinedButton({
        result = "解析中…"
        scope.launch {
            result = withContext(Dispatchers.IO) {
                runCatching {
                    val uri = mediaItem(id).localConfiguration!!.uri
                    val out = java.io.File(ctx.cacheDir, "check.raw")
                    var samples = IntArray(0)
                    for (skip in listOf("30", "0")) {
                        // content:// はキャッシュへコピーしてパスで渡す（FFmpegKitConfig初期化に依存しない）
                        var tmpIn: java.io.File? = null
                        val bytes = try {
                            val input = if (uri.scheme == "content") {
                                val f = java.io.File(ctx.cacheDir, "check_in_${System.nanoTime()}.bin")
                                tmpIn = f
                                ctx.contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
                                    ?: throw java.io.IOException("入力を開けません")
                                f.path
                            } else uri.path ?: throw java.io.IOException("入力パスがありません")
                            FFmpegKit.executeWithArguments(arrayOf("-y", "-ss", skip, "-t", "10", "-i", input, "-map", "0:a:0", "-ac", "1", "-f", "s32le", out.path))
                            if (out.exists()) out.readBytes() else ByteArray(0)
                        } finally {
                            out.delete()
                            tmpIn?.delete()
                        }
                        val b = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer()
                        samples = IntArray(b.remaining()).also { b.get(it) }
                        if (samples.size >= 4096) break
                    }
                    Authenticity.verdict(info.rate, info.bits, Authenticity.usedBits(samples), Authenticity.cutoff(samples, info.rate))
                }.getOrElse { "解析できません: ${it.message}" + (it.cause?.let { c -> "（原因: ${c.message ?: c.javaClass.simpleName}）" } ?: "") }
            }
        }
    }) { Icon(IconCheck, if (info.hiRes) "ハイレゾが本物か確認" else "ロスレスが本物か確認", Modifier.size(24.dp)); Text(if (info.hiRes) "ハイレゾが本物か確認" else "ロスレスが本物か確認", Modifier.padding(start = 8.dp)) }
    if (result.isNotEmpty()) Text(result)
}

/** 更新の確認とインストール(GitHub Releases) */
@Composable
fun UpdatePanel() {
    val ctx = LocalContext.current
    val p = remember { ctx.getSharedPreferences("state", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    var beta by remember { mutableStateOf(p.getBoolean("betaChannel", true)) }
    var auto by remember { mutableStateOf(p.getBoolean("autoUpdate", true)) }
    // 進捗・結果は画面ではなく共有状態(UpdateJob)に持たせる。
    // 別画面へ移動しても処理は続き、戻ってくれば同じ進捗が見える。
    val found = UpdateJob.found
    val message = UpdateJob.message
    val busy = UpdateJob.busy
    Text("更新元: ${Release.WEB}/releases", style = MaterialTheme.typography.bodySmall)
    Row(verticalAlignment = Alignment.CenterVertically) { Text("Beta版も受け取る", Modifier.weight(1f)); Switch(beta, { beta = it; if (!busy) UpdateJob.reset(); p.edit().putBoolean("betaChannel", it).apply() }) }
    Row(verticalAlignment = Alignment.CenterVertically) { Text("自動確認（起動時・日付変更時、1日1回）", Modifier.weight(1f)); Switch(auto, { auto = it; p.edit().putBoolean("autoUpdate", it).apply() }) }
    Button({
        if (UpdateJob.beginChecking()) scope.launch { withContext(Dispatchers.IO) {
            runCatching { val f = Updater.check(ctx, beta); UpdateJob.checked(f, f?.let { "新しい版 ${it.tag}" } ?: "新しい版はありません") }
                .onFailure { UpdateJob.checkFailed("確認できません: ${it.message}") } } }
    }) { Icon(IconRefresh, "更新を確認", Modifier.size(24.dp)); Text("更新を確認", Modifier.padding(start = 8.dp)) }
    found?.let { f -> Button({
        // ダウンロード＋検証＋インストールは UpdateService(Foreground Service)で実行する。
        // 画面を離れても終わるまで続き、通知でも進捗が見える。多重起動は UpdateJob で防ぐ。
        UpdateService.start(ctx, f)
    }) { Icon(IconSave, "ダウンロードしてインストール", Modifier.size(24.dp)); Text("ダウンロードしてインストール", Modifier.padding(start = 8.dp)) } }
    Text(message)
}
