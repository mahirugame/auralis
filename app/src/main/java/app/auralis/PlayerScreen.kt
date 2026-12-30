@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.auralis

import android.content.Context
import android.media.AudioManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.*
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import kotlinx.coroutines.delay

@Composable
fun ArtworkImage(id: String?, stamp: String, size: Dp) {
    val ctx = LocalContext.current.applicationContext
    val px = with(LocalDensity.current) { size.roundToPx() }
    val key = "$id|$stamp|$px"
    var bitmap by remember(key) { mutableStateOf(ArtworkRepository.cached(key)) }
    LaunchedEffect(key) {
        if (bitmap == null && id != null) mediaItem(id).localConfiguration?.let { bitmap = ArtworkRepository.load(ctx, it.uri, key, px) }
    }
    Box(Modifier.size(size).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant), Alignment.Center) {
        Crossfade(bitmap, label = "art") {
            if (it == null) Box(Modifier.fillMaxSize(), Alignment.Center) { Text("♪") }
            else Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

/** サービスが保存した終了時刻を毎秒読む */
@Composable
fun SleepStatus() {
    val ctx = LocalContext.current
    val p = remember { ctx.getSharedPreferences("state", Context.MODE_PRIVATE) }
    fun label() = Logic.sleepLabel(p.getLong("sleepWall", 0) - System.currentTimeMillis(), p.getBoolean("slept", false))
    var text by remember { mutableStateOf(label()) }
    LaunchedEffect(Unit) { while (true) { text = label(); delay(1000) } }
    Text(text, color = if ("作動中" in text) StatusColors.info else MaterialTheme.colorScheme.onSurfaceVariant)
}

/** ミニ再生欄と再生画面で共用 */
@Composable
fun SeekBar(player: MediaController?) {
    var pos by remember { mutableFloatStateOf(0f) }
    var len by remember { mutableFloatStateOf(1f) }
    var drag by remember { mutableStateOf(false) }
    LaunchedEffect(player) {
        while (true) {
            player?.let { len = it.duration.coerceAtLeast(1).toFloat(); if (!drag) pos = it.currentPosition.toFloat() }
            delay(500)
        }
    }
    fun time(ms: Float) = "%d:%02d".format(ms.toInt() / 60000, ms.toInt() / 1000 % 60)
    Slider(pos.coerceIn(0f, len), { drag = true; pos = it }, valueRange = 0f..len,
        onValueChangeFinished = { player?.seekTo(pos.toLong()); drag = false })
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { Text(time(pos)); Text(time(len)) }
}

@Composable
fun PlayerScreen(vm: MainViewModel) {
    val pl = vm.player
    var rev by remember { mutableIntStateOf(0) }
    var queue by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    DisposableEffect(pl) {
        val l = object : Player.Listener { override fun onEvents(player: Player, events: Player.Events) { rev++ } }
        pl?.addListener(l)
        onDispose { pl?.removeListener(l) }
    }
    BackHandler { if (queue) queue = false else vm.showPlayer = false }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
        Column(Modifier.fillMaxSize()) {
        if (queue) Queue(vm, rev)
        else if (Logic.isWide(LocalConfiguration.current.screenWidthDp, LocalConfiguration.current.screenHeightDp)) Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Cover(vm, rev, Logic.artSize(LocalConfiguration.current.screenWidthDp, LocalConfiguration.current.screenHeightDp).dp)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { Panel { Controls(vm, rev) } }
        } else Column(Modifier.widthIn(max = 640.dp).align(Alignment.CenterHorizontally).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            Cover(vm, rev, Logic.artSize(LocalConfiguration.current.screenWidthDp, LocalConfiguration.current.screenHeightDp).dp)
            Panel { Controls(vm, rev) }
        }
        }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            TextButton({ vm.showPlayer = false }) { Text("閉じる") }
            TextButton({ vm.showEq = true }) { Text("EQ") }
            TextButton({ queue = !queue }) { Text(if (queue) "再生画面" else "キュー") }
            TextButton({ vm.tab = "設定"; vm.showPlayer = false }) { Text("EQ・出力") }
            TextButton({ vm.tab = "就寝"; vm.showPlayer = false }) { Text("就寝") }
        }
    }
}

@Composable
private fun Cover(vm: MainViewModel, rev: Int, size: Dp) {
    val id = remember(rev, vm.player) { vm.player?.currentMediaItem?.mediaId }
    var dragged by remember { mutableFloatStateOf(0f) }
    Box(Modifier.swipeDownToClose { vm.showPlayer = false }.pointerInput(vm.player) {
        detectHorizontalDragGestures(onDragStart = { dragged = 0f }, onDragEnd = {
            if (dragged < -120) vm.player?.seekToNext() else if (dragged > 120) vm.player?.seekToPrevious()
        }) { _, d -> dragged += d }
    }) { ArtworkImage(id, vm.songs.firstOrNull { it.id == id }?.stamp ?: "", size) }
}

@Composable
private fun Controls(vm: MainViewModel, rev: Int) {
    val ctx = LocalContext.current
    val p = remember { ctx.getSharedPreferences("state", Context.MODE_PRIVATE) }
    val pl = vm.player
    val item = remember(rev, pl) { pl?.currentMediaItem }
    if (pl == null || item == null) { Text("再生中の曲はありません"); return }
    val song = vm.songs.firstOrNull { it.id == item.mediaId }
    val meta = pl.mediaMetadata
    var fav by remember(item.mediaId) { mutableStateOf(item.mediaId in p.getString("fav", "")!!.split(",")) }
    Text(song?.title ?: meta.title?.toString() ?: "不明な曲", style = MaterialTheme.typography.headlineSmall)
    Text(song?.artist ?: meta.artist?.toString() ?: "")
    Text(song?.album ?: meta.albumTitle?.toString() ?: "")
    QualityBadge(vm.formats[item.mediaId])
    AuthenticityCheck(vm, item.mediaId)
    SeekBar(pl)
    SignalPath()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button({ pl.seekToPrevious() }) { Text("前へ") }
        Button({ pl.toggle() }, Modifier.weight(1f).height(64.dp)) { Text(if (pl.playWhenReady && pl.playbackState != Player.STATE_ENDED) "一時停止" else "再生") }
        Button({ pl.seekToNext() }) { Text("次へ") }
    }
    Row {
        TextButton({ pl.shuffleModeEnabled = !pl.shuffleModeEnabled }) { Text("シャッフル " + if (pl.shuffleModeEnabled) "ON" else "OFF") }
        TextButton({ pl.repeatMode = (pl.repeatMode + 1) % 3 }) { Text("リピート " + listOf("OFF", "1曲", "全曲")[pl.repeatMode]) }
        TextButton({
            val ids = p.getString("fav", "")!!.split(",").filter { it.isNotEmpty() && it != item.mediaId }
            fav = !fav
            p.edit().putString("fav", (if (fav) ids + item.mediaId else ids).joinToString(",")).apply()
        }) { Text(if (fav) "★" else "☆") }
    }
    TextButton({ vm.tab = "設定"; vm.showPlayer = false }) { Text("GEQ・PEQ設定を開く") }
    SleepStatus()
    Text("スリープ（分）")
    Row { listOf(0, 30, 60, 90, 480).forEach { m -> TextButton({ vm.sleep(m) }) { Text(if (m == 0) "解除" else "$m") } } }
    val out = ctx.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS)
    val dsp = listOf("eqOn" to "GEQ", "peqOn" to "PEQ", "rg" to "ReplayGain", "direct" to "Direct向け(DSP無効)")
        .filter { p.getBoolean(it.first, false) }.joinToString { it.second }
    Text("接続機器: ${out.map { it.productName.toString() }.distinct().joinToString()}")
    Text("再生方式: ${p.getString("backendNow", "-")}\nDSP設定: ${dsp.ifEmpty { "OFF" }}")
}

fun Player.toggle() {
    if (playWhenReady && playbackState != Player.STATE_ENDED) pause()
    else {
        if (playbackState == Player.STATE_IDLE) prepare()
        if (playbackState == Player.STATE_ENDED) seekTo(0, 0)
        play()
    }
}

@Composable
private fun Queue(vm: MainViewModel, rev: Int) {
    val pl = vm.player ?: return
    val items = remember(rev) { (0 until pl.mediaItemCount).map { pl.getMediaItemAt(it) } }
    val songs = remember(vm.songs) { vm.songs.associateBy { it.id } }
    if (items.isEmpty()) Text("キューは空です")
    if (pl.shuffleModeEnabled) Text("シャッフル中：表示は登録順で、再生順とは異なります", color = StatusColors.warning)
    var confirm by remember { mutableStateOf(false) }
    Row {
        TextButton({
            val t = pl.currentTimeline
            val after = ArrayList<Int>()
            var i = t.getNextWindowIndex(pl.currentMediaItemIndex, Player.REPEAT_MODE_OFF, pl.shuffleModeEnabled)
            while (i != -1) { after.add(i); i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, pl.shuffleModeEnabled) }
            after.sortedDescending().forEach { pl.removeMediaItem(it) }
        }, enabled = pl.hasNextMediaItem() || pl.currentMediaItemIndex + 1 < pl.mediaItemCount) { Text("この後を削除") }
        TextButton({ confirm = true }, enabled = items.isNotEmpty()) { Text("すべて削除") }
    }
    if (confirm) AlertDialog({ confirm = false }, title = { Text("キューをすべて削除しますか") },
        confirmButton = { TextButton({ pl.clearMediaItems(); confirm = false }) { Text("削除") } },
        dismissButton = { TextButton({ confirm = false }) { Text("やめる") } })
    LazyColumn {
        itemsIndexed(items) { i, m ->
            val s = songs[m.mediaId]
            Row(Modifier.fillMaxWidth().clickable { pl.seekTo(i, 0); pl.play() }, verticalAlignment = Alignment.CenterVertically) {
                Text((if (i == pl.currentMediaItemIndex) "▶ " else "") + (s?.title ?: "曲 ${i + 1}"), Modifier.weight(1f))
                TextButton({ if (i > 0) pl.moveMediaItem(i, i - 1) }) { Text("↑") }
                TextButton({ if (i < pl.mediaItemCount - 1) pl.moveMediaItem(i, i + 1) }) { Text("↓") }
                TextButton({ pl.removeMediaItem(i) }) { Text("削除") }
            }
        }
    }
}

/** 上から下へのスワイプで再生画面を閉じる */
private fun Modifier.swipeDownToClose(close: () -> Unit) = pointerInput(Unit) {
    var y = 0f
    detectVerticalDragGestures(onDragStart = { y = 0f }, onDragEnd = { if (y > 150) close() }) { _, d -> y += d }
}
