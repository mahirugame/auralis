package app.auralis

import android.content.Context
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import androidx.media3.common.Player
/** 音源→処理→出力 を設定変更に追従して読む。取得できない値は「-」 */
@Composable
private fun signal(): Triple<String, String, String> {
    val ctx = LocalContext.current
    val p = remember { ctx.getSharedPreferences("state", Context.MODE_PRIVATE) }
    fun read(): Triple<String, String, String> {
        val dsp = listOf("eqOn" to "GEQ", "peqOn" to "PEQ", "rg" to "ReplayGain").filter { p.getBoolean(it.first, false) }
            .joinToString(" + ") { it.second }
        val usb = p.getBoolean("usb", false) && p.getBoolean("usbActive", false)
        val applied = if (usb) listOfNotNull("EQなし", "ReplayGain".takeIf { p.getBoolean("rg", false) },
            "アプリ音量${p.getInt("usbDb", -30)}dB").joinToString("・") else ""
        return Triple(p.getString("src", "-").orEmpty().removePrefix("audio/"),
            if (usb) applied else if (p.getBoolean("direct", false)) "EQなし" else dsp.ifEmpty { "DSPなし" },
            if (usb) p.getString("usbState", "-").orEmpty() else p.getString("backendNow", "-").orEmpty())
    }
    var value by remember { mutableStateOf(read()) }
    DisposableEffect(p) {
        val watch = setOf("src", "eqOn", "peqOn", "rg", "usb", "usbActive", "usbDb", "direct", "usbState", "backendNow")
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, k ->
            if (k == null || k in watch) value = read()
        }
        value = read()
        p.registerOnSharedPreferenceChangeListener(listener)
        onDispose { p.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return value
}

@Composable
fun TopHeader(ext: String = "") {
    val s = signal()
    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Auralis", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
        if (ext.isNotEmpty()) Text(ext, Modifier.padding(end = 6.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.secondary)
        Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Text(s.first, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
fun SignalPath() {
    val s = signal()
    val ctx = LocalContext.current
    val p = remember { ctx.getSharedPreferences("state", Context.MODE_PRIVATE) }
    var tick by remember { mutableIntStateOf(0) }
    DisposableEffect(ctx, p) {
        val am = ctx.getSystemService(android.media.AudioManager::class.java)
        val watch = setOf("usb", "usbActive", "usbName", "srcRate", "srcBits", "usbRate", "usbBits", "outRate", "outBits")
        val spListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, k ->
            if (k == null || k in watch) tick++
        }
        val devCb = object : android.media.AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out android.media.AudioDeviceInfo>) { tick++ }
            override fun onAudioDevicesRemoved(removed: Array<out android.media.AudioDeviceInfo>) { tick++ }
        }
        p.registerOnSharedPreferenceChangeListener(spListener)
        am.registerAudioDeviceCallback(devCb, android.os.Handler(android.os.Looper.getMainLooper()))
        onDispose {
            p.unregisterOnSharedPreferenceChangeListener(spListener)
            am.unregisterAudioDeviceCallback(devCb)
        }
    }
    val usb = remember(tick) { p.getBoolean("usb", false) && p.getBoolean("usbActive", false) }
    val device = remember(tick) { if (usb) p.getString("usbName", null) ?: "USB DAC（名称取得不可）" else routedDevice(ctx) }
    Panel {
        Text(if (usb) "USB直接出力" else "通常出力（Android経由）", color = if (usb) StatusColors.success else MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.titleSmall)
        Text(device, style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            listOf(Triple("音源", p.getInt("srcRate", 0), p.getInt("srcBits", 0)),
                Triple(if (usb) "DACへの設定" else "Androidへの要求", p.getInt(if (usb) "usbRate" else "outRate", 0), p.getInt(if (usb) "usbBits" else "outBits", 0))
            ).forEach { (label, rate, bits) ->
                Column(Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(Logic.hz(rate), style = MaterialTheme.typography.titleLarge)
                    Text(Logic.bits(bits) + if (usb && label != "音源") "枠" else "")
                }
            }
        }
        Text("${s.first} / ${s.second}", style = MaterialTheme.typography.bodySmall)
    }
}

/** Android 13以降はシステムが返す出力先。それ以前は推測しない */
private fun routedDevice(ctx: Context): String {
    if (android.os.Build.VERSION.SDK_INT < 33) return "出力先: 取得不可（Android 13以降で表示）"
    val am = ctx.getSystemService(android.media.AudioManager::class.java)
    val types = am.getAudioDevicesForAttributes(android.media.AudioAttributes.Builder()
        .setUsage(android.media.AudioAttributes.USAGE_MEDIA).build()).map { it.type }
    val names = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).filter { it.type in types }.map { d ->
        val kind = when (d.type) {
            android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "本体スピーカー"
            android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET,
            android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "有線"
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            android.media.AudioDeviceInfo.TYPE_BLE_HEADSET,
            android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER -> "Bluetooth"
            android.media.AudioDeviceInfo.TYPE_USB_DEVICE,
            android.media.AudioDeviceInfo.TYPE_USB_ACCESSORY,
            android.media.AudioDeviceInfo.TYPE_USB_HEADSET -> "USB"
            else -> "その他"
        }
        "$kind: ${d.productName}"
    }.distinct()
    return names.joinToString().ifEmpty { "出力先: 取得不可" }
}

/** 常に出ている再生バー。曲名をタップで再生画面 */
@Composable
fun MiniPlayer(vm: MainViewModel, expand: () -> Unit) {
    val song = vm.songs.firstOrNull { it.id == vm.playingId }
    var playing by remember(vm.player) { mutableStateOf(vm.player?.let { it.playWhenReady && it.playbackState != 4 } == true) }
    var progress by remember(vm.player) { mutableFloatStateOf(vm.player?.let { if (it.duration > 0) (it.currentPosition.toFloat() / it.duration).coerceIn(0f, 1f) else 0f } ?: 0f) }
    val p = LocalContext.current.getSharedPreferences("state", Context.MODE_PRIVATE)
    var lift by remember { mutableFloatStateOf(p.getFloat("miniY", 0f)) }
    var shuffleOn by remember(vm.player) { mutableStateOf(vm.player?.shuffleModeEnabled == true) }
    var repeatMode by remember(vm.player) { mutableIntStateOf(vm.player?.repeatMode ?: Player.REPEAT_MODE_OFF) }
    DisposableEffect(vm.player) {
        val pl = vm.player
        fun sync() {
            if (pl == null) return
            playing = pl.playWhenReady && pl.playbackState != 4
            shuffleOn = pl.shuffleModeEnabled
            repeatMode = pl.repeatMode
            progress = if (pl.duration > 0) (pl.currentPosition.toFloat() / pl.duration).coerceIn(0f, 1f) else 0f
        }
        sync()
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) { sync() }
        }
        pl?.addListener(listener)
        onDispose { pl?.removeListener(listener) }
    }
    LaunchedEffect(vm.player, playing) {
        val pl = vm.player ?: return@LaunchedEffect
        while (playing) {
            progress = if (pl.duration > 0) (pl.currentPosition.toFloat() / pl.duration).coerceIn(0f, 1f) else 0f
            delay(500)
        }
    }
    Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(0, lift.toInt()) }
        .swipe(up = { vm.showPlayer = true }, down = { lift = 0f; p.edit().remove("miniY").apply() },
            left = { vm.player?.seekToNext() }, right = { vm.player?.seekToPrevious() })
        .pointerInput(Unit) { detectDragGesturesAfterLongPress(onDragEnd = { p.edit().putFloat("miniY", lift).apply() }) { change, dragAmount ->
            change.consume(); lift = (lift + dragAmount.y).coerceIn(-420.dp.toPx(), 0f) } }) {
    Panel {
        // 大きな再生バー: アートワーク(72dp) + 曲名/アーティスト + 右側に再生・次へ。全体タップで再生画面
        Row(Modifier.fillMaxWidth().heightIn(min = 88.dp).clickable { vm.showPlayer = true }.padding(horizontal = 8.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            ArtworkImage(vm.playingId, song?.stamp ?: "", 72.dp)
            Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                Text(song?.title ?: vm.playingTitle ?: "再生中の曲はありません", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                Text(song?.artist ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val shuffleSource = rememberPressSource()
            IconButton({ vm.player?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled; shuffleOn = it.shuffleModeEnabled } }, Modifier.size(48.dp).pressScale(shuffleSource), interactionSource = shuffleSource) {
                Glyph(IconShuffle, "シャッフル" + if (shuffleOn) "オン" else "オフ", size = 28.dp,
                    tint = if (shuffleOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val prevSource = rememberPressSource()
            IconButton({ vm.player?.seekToPrevious() }, Modifier.size(48.dp).pressScale(prevSource), interactionSource = prevSource) { Glyph(IconPrev, "前へ", size = 28.dp) }
            val playSource = rememberPressSource()
            IconButton({ vm.player?.toggle() }, Modifier.size(56.dp).pressScale(playSource, 0.94f), interactionSource = playSource) { MorphIcon(if (playing) IconPause else IconPlay, if (playing) "一時停止" else "再生", size = 36.dp) }
            val nextSource = rememberPressSource()
            IconButton({ vm.player?.seekToNext() }, Modifier.size(48.dp).pressScale(nextSource), interactionSource = nextSource) { Glyph(IconNext, "次へ", size = 28.dp) }
            val repeatSource = rememberPressSource()
            IconButton({ vm.player?.let { it.repeatMode = (it.repeatMode + 1) % 3; repeatMode = it.repeatMode } }, Modifier.size(48.dp).pressScale(repeatSource), interactionSource = repeatSource) {
                Glyph(if (repeatMode == Player.REPEAT_MODE_ONE) IconRepeatOne else IconRepeat,
                    "リピート:" + listOf("オフ", "1曲", "全曲")[repeatMode], size = 28.dp,
                    tint = if (repeatMode != Player.REPEAT_MODE_OFF) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val expandSource = rememberPressSource()
            IconButton(expand, Modifier.size(48.dp).pressScale(expandSource), interactionSource = expandSource) { Glyph(IconExpandLess, "詳細", size = 28.dp) }
        }
        // バーの下端に沿う細いプログレス(全面幅)
        LinearProgressIndicator({ progress }, Modifier.fillMaxWidth().height(3.dp))
    }
    }
}
