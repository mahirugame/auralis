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
fun ArtworkImage(id: String?, stamp: String, size: Dp, thumbnail: Boolean = false) {
    val ctx = LocalContext.current.applicationContext
    val px = with(LocalDensity.current) { size.roundToPx() }
    val key = "$id|$stamp|$px"
    var bitmap by remember(key, thumbnail) { mutableStateOf(ArtworkRepository.cached(key, thumbnail)) }
    LaunchedEffect(key, thumbnail) {
        if (bitmap == null && id != null) mediaItem(id).localConfiguration?.let { bitmap = ArtworkRepository.load(ctx, it.uri, key, px, thumbnail = thumbnail) }
    }
    Box(Modifier.size(size).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant), Alignment.Center) {
        Crossfade(bitmap, label = "art") {
            if (it == null) Box(Modifier.fillMaxSize(), Alignment.Center) { Glyph(IconMusicNote, "曲", tint = MaterialTheme.colorScheme.onSurfaceVariant, size = 28.dp) }
            else Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

/** サービスが保存した終了時刻を変化時のみ監視し、作動中だけ1秒ごとに更新する */
@Composable
fun SleepStatus() {
    val ctx = LocalContext.current
    val p = remember { ctx.getSharedPreferences("state", Context.MODE_PRIVATE) }
    fun label() = Logic.sleepLabel(p.getLong("sleepWall", 0) - System.currentTimeMillis(), p.getBoolean("slept", false))
    var text by remember { mutableStateOf(label()) }
    var sleepWall by remember { mutableLongStateOf(p.getLong("sleepWall", 0)) }
    DisposableEffect(p) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, k ->
            if (k == null || k == "sleepWall" || k == "slept") {
                sleepWall = p.getLong("sleepWall", 0)
                text = label()
            }
        }
        sleepWall = p.getLong("sleepWall", 0)
        text = label()
        p.registerOnSharedPreferenceChangeListener(listener)
        onDispose { p.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    LaunchedEffect(sleepWall) {
        while (sleepWall > System.currentTimeMillis()) {
            text = label()
            delay(1000)
        }
        text = label()
    }
    Text(text, color = if ("作動中" in text) StatusColors.info else MaterialTheme.colorScheme.onSurfaceVariant)
}

/** ミニ再生欄と再生画面で共用 */
@Composable
fun SeekBar(player: MediaController?) {
    var pos by remember { mutableFloatStateOf(0f) }
    var len by remember { mutableFloatStateOf(1f) }
    var drag by remember { mutableStateOf(false) }
    var active by remember(player) { mutableStateOf(player?.isPlaying == true) }
    DisposableEffect(player) {
        fun sync() {
            player?.let {
                active = it.isPlaying
                len = it.duration.coerceAtLeast(1).toFloat()
                if (!drag) pos = it.currentPosition.toFloat()
            }
        }
        sync()
        val listener = object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) { sync() }
        }
        player?.addListener(listener)
        onDispose { player?.removeListener(listener) }
    }
    LaunchedEffect(player, active, drag) {
        while (active && !drag && player != null) {
            len = player.duration.coerceAtLeast(1).toFloat()
            pos = player.currentPosition.toFloat()
            delay(500)
        }
    }
    fun time(ms: Float) = "%d:%02d".format(ms.toInt() / 60000, ms.toInt() / 1000 % 60)
    // 大きなタッチ領域(48dp)のシークバー。見た目の線は細く、経過/残り時間を表示
    Slider(pos.coerceIn(0f, len), { drag = true; pos = it }, valueRange = 0f..len,
        onValueChangeFinished = { player?.seekTo(pos.toLong()); drag = false },
        colors = SliderDefaults.colors(thumbColor = MaterialTheme.colorScheme.primary,
            activeTrackColor = MaterialTheme.colorScheme.primary,
            inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            activeTickColor = MaterialTheme.colorScheme.primary,
            inactiveTickColor = MaterialTheme.colorScheme.surfaceContainerHighest),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp))
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { Text(time(pos)); Text(time(len)) }
}

@Composable
fun PlayerScreen(vm: MainViewModel, embedded: Boolean = false, paneWidthDp: Int = 0) {
    val pl = vm.player
    var rev by remember { mutableIntStateOf(0) }
    var queue by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val screen = LocalConfiguration.current
    val compact = embedded && screen.screenHeightDp < 480
    val effectivePaneWidth = if (paneWidthDp > 0) paneWidthDp else screen.screenWidthDp
    val compactControls = embedded && effectivePaneWidth < 340
    DisposableEffect(pl) {
        val l = object : Player.Listener { override fun onEvents(player: Player, events: Player.Events) { rev++ } }
        pl?.addListener(l)
        onDispose { pl?.removeListener(l) }
    }
    BackHandler(enabled = !embedded || queue) { if (queue) queue = false else vm.showPlayer = false }
    val rootMod = if (embedded) Modifier.fillMaxSize().padding(if (compact) 4.dp else 8.dp)
    else Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)
    Column(rootMod) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
        Column(Modifier.fillMaxSize()) {
        if (queue) Queue(vm, rev)
        else if (!embedded && Logic.isWide(screen.screenWidthDp, screen.screenHeightDp)) Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Cover(vm, rev, Logic.artSize(screen.screenWidthDp, screen.screenHeightDp).dp, allowSwipeClose = true)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { Panel { Controls(vm, rev, compactControls = false) } }
        } else Column(Modifier.widthIn(max = 640.dp).align(Alignment.CenterHorizontally).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            val artDp = if (embedded) Logic.embeddedPlayerArtSize(effectivePaneWidth, screen.screenHeightDp).dp
            else Logic.artSize(screen.screenWidthDp, screen.screenHeightDp).dp
            Cover(vm, rev, artDp, allowSwipeClose = !embedded)
            Panel { Controls(vm, rev, compactControls = compactControls) }
        }
        }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            if (embedded) {
                IconButton({ vm.showPlayer = true }, Modifier.weight(1f).height(48.dp)) { Glyph(IconOpen, "全画面で開く", size = if (compactControls) 24.dp else 28.dp) }
            } else {
                IconButton({ vm.showPlayer = false }, Modifier.weight(1f).height(48.dp)) { Glyph(IconClose, "閉じる", size = 28.dp) }
            }
            IconButton({ vm.showEq = true }, Modifier.weight(1f).height(48.dp)) { Glyph(IconEq, "イコライザー", size = if (compactControls) 24.dp else 28.dp) }
            IconButton({ queue = !queue }, Modifier.weight(1f).height(48.dp)) {
                Glyph(IconQueue, if (queue) "再生画面" else "キュー", size = if (compactControls) 24.dp else 28.dp,
                    tint = if (queue) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton({ vm.tab = "設定"; if (!embedded) vm.showPlayer = false }, Modifier.weight(1f).height(48.dp)) { Glyph(IconSettings, "設定", size = if (compactControls) 24.dp else 28.dp) }
            IconButton({ vm.tab = "就寝"; if (!embedded) vm.showPlayer = false }, Modifier.weight(1f).height(48.dp)) { Glyph(IconMoon, "就寝", size = if (compactControls) 24.dp else 28.dp) }
        }
    }
}

@Composable
private fun Cover(vm: MainViewModel, rev: Int, size: Dp, allowSwipeClose: Boolean = true) {
    val id = remember(rev, vm.player) { vm.player?.currentMediaItem?.mediaId }
    var dragged by remember { mutableFloatStateOf(0f) }
    val swipeClose = if (allowSwipeClose) Modifier.swipeDownToClose { vm.showPlayer = false } else Modifier
    Box(swipeClose.pointerInput(vm.player) {
        detectHorizontalDragGestures(onDragStart = { dragged = 0f }, onDragEnd = {
            if (dragged < -120) vm.player?.seekToNext() else if (dragged > 120) vm.player?.seekToPrevious()
        }) { _, d -> dragged += d }
    }) { ArtworkImage(id, vm.songs.firstOrNull { it.id == id }?.stamp ?: "", size) }
}

@Composable
private fun Controls(vm: MainViewModel, rev: Int, compactControls: Boolean = false) {
    val ctx = LocalContext.current
    val p = remember { ctx.getSharedPreferences("state", Context.MODE_PRIVATE) }
    var cap by remember { mutableIntStateOf(p.getInt("cap", 100)) }
    DisposableEffect(p) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, k ->
            if (k == null || k == "cap") cap = p.getInt("cap", 100)
        }
        cap = p.getInt("cap", 100)
        p.registerOnSharedPreferenceChangeListener(listener)
        onDispose { p.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val pl = vm.player
    val item = remember(rev, pl) { pl?.currentMediaItem }
    if (pl == null || item == null) {
        Text("再生中の曲はありません")
        Spacer(Modifier.height(8.dp))
        VolumeCapSlider(cap) { next -> cap = next; p.edit().putInt("cap", next).apply() }
        return
    }
    val song = vm.songs.firstOrNull { it.id == item.mediaId }
    val meta = pl.mediaMetadata
    var fav by remember(item.mediaId) { mutableStateOf(item.mediaId in p.getString("fav", "").orEmpty().split(",")) }
    Text(song?.title ?: meta.title?.toString() ?: "不明な曲", style = MaterialTheme.typography.headlineSmall)
    Text(song?.artist ?: meta.artist?.toString() ?: "")
    Text(song?.album ?: meta.albumTitle?.toString() ?: "")
    QualityBadge(vm.formats[item.mediaId])
    AuthenticityCheck(vm, item.mediaId)
    SeekBar(pl)
    SignalPath()
    val isPlaying = pl.playWhenReady && pl.playbackState != Player.STATE_ENDED
    // 大きなトランスポート行: シャッフル / 前へ / 再生(中央・大きく) / 次へ / リピート。選択中は色と図形の両方で示す
    val sideBtnW = if (compactControls) 44.dp else 48.dp
    val sideBtnH = 48.dp
    val sideIcon = if (compactControls) 22.dp else 28.dp
    val skipBtn = if (compactControls) 48.dp else 56.dp
    val skipIcon = if (compactControls) 28.dp else 36.dp
    val playBtn = if (compactControls) 52.dp else 72.dp
    val playIcon = if (compactControls) 30.dp else 44.dp
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        val shuffleSource = rememberPressSource()
        IconButton({ pl.shuffleModeEnabled = !pl.shuffleModeEnabled }, Modifier.size(width = sideBtnW, height = sideBtnH).pressScale(shuffleSource), interactionSource = shuffleSource) {
            Box(Modifier.popOn(pl.shuffleModeEnabled)) {
                Glyph(IconShuffle, "シャッフル" + if (pl.shuffleModeEnabled) "オン" else "オフ", size = sideIcon,
                    tint = if (pl.shuffleModeEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        val prevSource = rememberPressSource()
        IconButton({ pl.seekToPrevious() }, Modifier.size(skipBtn).pressScale(prevSource), interactionSource = prevSource) { Glyph(IconPrev, "前へ", size = skipIcon) }
        val playSource = rememberPressSource()
        Button({ pl.toggle() }, Modifier.size(playBtn).pressScale(playSource, 0.94f), contentPadding = PaddingValues(0.dp), interactionSource = playSource) { MorphIcon(if (isPlaying) IconPause else IconPlay, if (isPlaying) "一時停止" else "再生", tint = MaterialTheme.colorScheme.onPrimary, size = playIcon) }
        val nextSource = rememberPressSource()
        IconButton({ pl.seekToNext() }, Modifier.size(skipBtn).pressScale(nextSource), interactionSource = nextSource) { Glyph(IconNext, "次へ", size = skipIcon) }
        val repeatSource = rememberPressSource()
        IconButton({ pl.repeatMode = (pl.repeatMode + 1) % 3 }, Modifier.size(width = sideBtnW, height = sideBtnH).pressScale(repeatSource), interactionSource = repeatSource) {
            Box(Modifier.popOn(pl.repeatMode)) {
                MorphIcon(if (pl.repeatMode == Player.REPEAT_MODE_ONE) IconRepeatOne else IconRepeat,
                    "リピート:" + listOf("オフ", "1曲", "全曲")[pl.repeatMode], size = sideIcon,
                    tint = if (pl.repeatMode != Player.REPEAT_MODE_OFF) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    Row {
        IconButton({
            val ids = p.getString("fav", "").orEmpty().split(",").filter { it.isNotEmpty() && it != item.mediaId }
            fav = !fav
            p.edit().putString("fav", (if (fav) ids + item.mediaId else ids).joinToString(",")).apply()
        }, Modifier.size(48.dp)) { Box(Modifier.popOn(fav)) { MorphIcon(if (fav) IconStar else IconStarBorder, if (fav) "お気に入り" else "お気に入りに追加", tint = if (fav) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) } }
    }
    IconButton({ vm.tab = "設定"; vm.showPlayer = false }, Modifier.size(48.dp)) { Glyph(IconEq, "イコライザー設定", size = 28.dp) }
    SleepStatus()
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(0, 30, 60, 90, 480).forEach { m -> SleepChip({ vm.sleep(m) }, if (m == 0) "解除" else "${m}分") } }
    VolumeCapSlider(cap) { next -> cap = next; p.edit().putInt("cap", next).apply() }
    val out = ctx.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS)
    val dsp = listOf("eqOn" to "GEQ", "peqOn" to "PEQ", "rg" to "ReplayGain", "direct" to "Direct向け(DSP無効)")
        .filter { p.getBoolean(it.first, false) }.joinToString { it.second }
    Text("接続機器: ${out.map { it.productName.toString() }.distinct().joinToString()}")
    Text("再生方式: ${p.getString("backendNow", "-")}\nDSP設定: ${dsp.ifEmpty { "OFF" }}")
}

@Composable
private fun VolumeCapSlider(cap: Int, onChange: (Int) -> Unit) {
    Text("音量上限 $cap%")
    Slider(cap / 100f, { onChange((it * 100).toInt().coerceIn(0, 100)) },
        colors = SliderDefaults.colors(thumbColor = MaterialTheme.colorScheme.primary,
            activeTrackColor = MaterialTheme.colorScheme.primary,
            inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            activeTickColor = MaterialTheme.colorScheme.primary,
            inactiveTickColor = MaterialTheme.colorScheme.surfaceContainerHighest),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp))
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
        IconButton({
            val t = pl.currentTimeline
            val after = ArrayList<Int>()
            var i = t.getNextWindowIndex(pl.currentMediaItemIndex, Player.REPEAT_MODE_OFF, pl.shuffleModeEnabled)
            while (i != -1) { after.add(i); i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, pl.shuffleModeEnabled) }
            after.sortedDescending().forEach { pl.removeMediaItem(it) }
        }, Modifier.size(48.dp), enabled = pl.hasNextMediaItem() || pl.currentMediaItemIndex + 1 < pl.mediaItemCount) { Glyph(IconDelete, "この後を削除", size = 28.dp) }
        IconLabelButton({ confirm = true }, IconDelete, "すべて削除", enabled = items.isNotEmpty())
    }
    if (confirm) AlertDialog({ confirm = false }, title = { Text("キューをすべて削除しますか") },
        confirmButton = { IconLabelButton({ pl.clearMediaItems(); confirm = false }, IconDelete, "すべて削除") },
        dismissButton = { IconLabelButton({ confirm = false }, IconClose, "やめる") })
    LazyColumn {
        itemsIndexed(items) { i, m ->
            val s = songs[m.mediaId]
            Row(Modifier.fillMaxWidth().clickable { pl.seekTo(i, 0); pl.play() }, verticalAlignment = Alignment.CenterVertically) {
                if (i == pl.currentMediaItemIndex) Glyph(IconPlay, "再生中")
                Text(s?.title ?: "曲 ${i + 1}", Modifier.weight(1f))
                IconButton({ if (i > 0) pl.moveMediaItem(i, i - 1) }, Modifier.size(48.dp)) { Glyph(IconArrowUp, "上へ", size = 28.dp) }
                IconButton({ if (i < pl.mediaItemCount - 1) pl.moveMediaItem(i, i + 1) }, Modifier.size(48.dp)) { Glyph(IconArrowDown, "下へ", size = 28.dp) }
                IconButton({ pl.removeMediaItem(i) }, Modifier.size(48.dp)) { Glyph(IconDelete, "削除", size = 28.dp) }
            }
        }
    }
}

/** 上から下へのスワイプで再生画面を閉じる */
private fun Modifier.swipeDownToClose(close: () -> Unit) = pointerInput(Unit) {
    var y = 0f
    detectVerticalDragGestures(onDragStart = { y = 0f }, onDragEnd = { if (y > 150) close() }) { _, d -> y += d }
}
