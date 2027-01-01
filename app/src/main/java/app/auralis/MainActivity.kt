@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.auralis

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.ContentUris
import android.os.*
import android.provider.MediaStore.Audio.Media
import androidx.activity.*
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.*
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.*
import androidx.media3.session.*
import kotlinx.coroutines.*

data class Song(val id: String, val title: String, val artist: String, val album: String = "", val stamp: String = "", val file: String = "", val path: String = "") {
    val folder get() = path.substringBeforeLast('/', "")
    val ext get() = file.substringAfterLast('.', "").uppercase()
}

fun mediaItem(id: String) = if (id.startsWith("content:") || id.startsWith("file:")) MediaItem.Builder().setMediaId(id).setUri(id).build()
    else {
        val num = Logic.parseMediaStoreId(id)
        val uri = if (num == null) android.net.Uri.EMPTY else ContentUris.withAppendedId(
            if (id.startsWith("v")) android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI else Media.EXTERNAL_CONTENT_URI,
            num)
        MediaItem.Builder().setMediaId(id).setUri(uri).build()
    }

class MusicRepository(private val app: Application) {
    fun videos(): List<Song> = runCatching {
        app.contentResolver.query(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            arrayOf("_id", "title", "date_modified", "_size"), null, null, "title")?.use { c ->
            buildList { while (c.moveToNext()) add(Song("v" + c.getString(0), c.getString(1) ?: "?", "動画の音声", "動画", "${c.getLong(2)}-${c.getLong(3)}")) } }.orEmpty()
    }.getOrDefault(emptyList())

    fun songs(): List<Song> = runCatching { querySongs() }.getOrDefault(emptyList())

    private fun querySongs(): List<Song> = app.contentResolver.query(
        Media.EXTERNAL_CONTENT_URI, arrayOf(Media._ID, Media.TITLE, Media.ARTIST, Media.ALBUM, Media.DATE_MODIFIED, Media.SIZE, Media.DISPLAY_NAME, Media.DATA),
        "${Media.IS_MUSIC} != 0 OR mime_type LIKE '%midi%'", null, Media.TITLE
    )?.use { c -> buildList { while (c.moveToNext()) add(Song(c.getString(0), c.getString(1) ?: "?", c.getString(2) ?: "", c.getString(3) ?: "", "${c.getLong(4)}-${c.getLong(5)}", c.getString(6) ?: "", c.getString(7) ?: "")) } }.orEmpty().sortedWith(compareBy(Logic.titleOrder) { it.title })
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    var songs by mutableStateOf(emptyList<Song>()); private set
    var player by mutableStateOf<MediaController?>(null); private set
    var showPlayer by mutableStateOf(false)
    var browse by mutableStateOf(emptyList<Crumb>())
    var showEq by mutableStateOf(false)
    var playingTitle by mutableStateOf<String?>(null)
    private var pending: android.net.Uri? = null
    fun openExternal(uri: android.net.Uri) {
        viewModelScope.launch {
            // 拡張子偽装（中身が音声でない .mp3 等）も実体プローブで弾く（メインスレッドを止めない）
            val ok = withContext(Dispatchers.IO) {
                AudioFiles.isAudioUri(getApplication(), uri) && AudioFiles.hasAudioBody(getApplication(), uri)
            }
            if (!ok) {
                toast(getApplication(), "音声ファイルではないため再生できません")
                return@launch
            }
            if (player == null) { pending = uri; return@launch }
            play(listOf(Song(uri.toString(), uri.lastPathSegment ?: "外部ファイル", "")), 0); showPlayer = true
        }
    }
    var tab by mutableStateOf("曲")
    var playingId by mutableStateOf<String?>(null); private set
    var selected by mutableStateOf(emptySet<String>())
    fun playNext(ids: List<String>) {
        player?.sendCustomCommand(SessionCommand("next", Bundle.EMPTY), Bundle().apply { putStringArrayList("ids", ArrayList(ids)) })
    }
    private val future = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync()
    init { future.addListener({
        player = runCatching { future.get() }.getOrNull()
        playingId = player?.currentMediaItem?.mediaId
        pending?.let { pending = null; openExternal(it) }
        playingTitle = player?.mediaMetadata?.title?.toString()
        player?.addListener(object : Player.Listener {
            override fun onMediaMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) { playingTitle = mediaMetadata.title?.toString() }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { playingId = mediaItem?.mediaId }
        })
    }, app.mainExecutor) }
    private var loading: Job? = null
    var formats by mutableStateOf(emptyMap<String, AudioProbe.Info>()); private set
    var scanning by mutableStateOf("")
    private var scan: Job? = null
    private fun scanFormats(list: List<Song>) {
        scan?.cancel()
        scan = viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val cache = app.getSharedPreferences("probe", 0)
            val ed = cache.edit()
            var dirty = 0
            val found = HashMap<String, AudioProbe.Info>()
            list.forEachIndexed { i, s ->
                ensureActive()
                val key = s.id + "|" + s.stamp
                found[s.id] = AudioProbe.decode(cache.getString(key, null)) ?: runCatching {
                    android.os.ParcelFileDescriptor.AutoCloseInputStream(app.contentResolver.openFileDescriptor(mediaItem(s.id).localConfiguration!!.uri, "r")!!).use { f ->
                        AudioProbe.probe(s.ext, f.channel.size()) { at, n ->
                            val b = java.nio.ByteBuffer.allocate(n)
                            while (b.hasRemaining()) if (f.channel.read(b, at + b.position()) < 0) break
                            b.array()
                        }
                    }
                }.getOrDefault(AudioProbe.Info()).also { ed.putString(key, it.encode()); dirty++ }
                if (dirty >= 100) { ed.apply(); dirty = 0 }
                if (i % 100 == 99) { val part = HashMap(found); withContext(Dispatchers.Main) { formats = part; scanning = "解析中 ${i + 1}/${list.size}" } }
            }
            if (dirty > 0) ed.apply()
            withContext(Dispatchers.Main) { formats = found; scanning = "" }
        }
    }
    fun prepareExternal() { player?.sendCustomCommand(SessionCommand("ready", Bundle.EMPTY), Bundle.EMPTY) }
    fun load() { loading?.cancel(); loading = viewModelScope.launch { songs = withContext(Dispatchers.IO) { MusicRepository(getApplication()).run { songs() + videos() } } ; scanFormats(songs); prepareExternal() } }
    private var playJob: Job? = null
    private var playToken = 0L
    private fun mediaItemWithMeta(s: Song): MediaItem {
        val base = mediaItem(s.id)
        return if (s.title.isEmpty()) base
        else base.buildUpon().setMediaMetadata(
            androidx.media3.common.MediaMetadata.Builder().setTitle(s.title).setArtist(s.artist).setAlbumTitle(s.album).build()
        ).build()
    }
    fun play(list: List<Song>, i: Int) {
        val p = player ?: return
        if (list.isEmpty() || i !in list.indices) return
        playJob?.cancel()
        val token = ++playToken
        val target = mediaItemWithMeta(list[i])
        p.setMediaItem(target, 0)
        p.prepare()
        p.play()
        if (list.size <= 1) return
        val before = if (i > 0) list.subList(0, i).toList() else emptyList()
        val after = if (i + 1 < list.size) list.subList(i + 1, list.size).toList() else emptyList()
        playJob = viewModelScope.launch {
            val (beforeItems, afterItems) = withContext(Dispatchers.Default) {
                before.map { mediaItemWithMeta(it) } to after.map { mediaItemWithMeta(it) }
            }
            if (token != playToken || p.currentMediaItem?.mediaId != target.mediaId) return@launch
            if (beforeItems.isNotEmpty()) p.addMediaItems(0, beforeItems)
            if (afterItems.isNotEmpty()) p.addMediaItems(afterItems)
        }
    }
    fun sleep(min: Int) { player?.sendCustomCommand(SessionCommand("sleep", Bundle.EMPTY), Bundle().apply { putInt("min", min) }) }
    override fun onCleared() = MediaController.releaseFuture(future)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        // 本体の音量ボタンはSTREAM_MUSICを調整する（設定画面の上限%でクランプはサービス側）
        volumeControlStream = android.media.AudioManager.STREAM_MUSIC
        // 日付変更の受信は onCreate で1回だけ登録し、onDestroy で解除する（回転で二重登録しない）
        androidx.core.content.ContextCompat.registerReceiver(this, dateChangedReceiver,
            android.content.IntentFilter(android.content.Intent.ACTION_DATE_CHANGED),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        if (b == null) open(intent)
        setContent { val p = getSharedPreferences("state", MODE_PRIVATE)
            var mode by remember { mutableIntStateOf(p.getInt("themeMode", if (p.getBoolean("light", false)) 1 else 0)) }
            val light = Logic.isLight(mode, androidx.compose.foundation.isSystemInDarkTheme())
            androidx.compose.runtime.SideEffect {
                androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = light; isAppearanceLightNavigationBars = light }
            }
            AuralisTheme(light) { Surface(Modifier.fillMaxSize()) {
                Screen(toggleTheme = { mode = (mode + 1) % 3; p.edit().putInt("themeMode", mode).putBoolean("light", mode == 1).apply() })
                val currentVersion = remember { packageManager.getPackageInfo(packageName, 0).versionName ?: "" }
                var firstRunShowing by remember { mutableStateOf(p.getString("safetyAccepted", "") != currentVersion) }
                FirstRunNotice(onAccepted = { firstRunShowing = false })
                UpdateNotice(firstRunShowing = firstRunShowing)
            } } }
    }

    private var usbVolToast: android.widget.Toast? = null

    /**
     * ハードウェア音量キー対応。
     * - 通常出力（BT/スピーカー/標準USBオーディオ）: STREAM_MUSIC を cap% 上限で動かし FLAG_SHOW_UI で音量バーを表示する。
     * - USB直接出力(libusb)稼働中: STREAM_MUSIC が実音量に効かずバー表示と usbDb がずれるため、usbDb のみを cap% 上限で変更し実 dB を Toast 表示する。
     */
    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event.action == android.view.KeyEvent.ACTION_UP) return true
            if (event.action != android.view.KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)
            val delta = if (event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP) 1 else -1
            val prefs = getSharedPreferences("state", MODE_PRIVATE)
            val cap = prefs.getInt("cap", 100)
            if (prefs.getBoolean("usb", false) && prefs.getBoolean("usbActive", false)) {
                val db = Logic.usbDbStep(prefs.getInt("usbDb", -30), delta, cap)
                prefs.edit().putInt("usbDb", db).apply()
                usbVolToast?.cancel()
                usbVolToast = android.widget.Toast.makeText(this, "USB直接出力音量: ${db} dB（上限 ${cap}%）", android.widget.Toast.LENGTH_SHORT)
                usbVolToast?.show()
            } else {
                val am = getSystemService(android.media.AudioManager::class.java)
                val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
                val cur = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
                val next = Logic.volumeStep(cur, delta, max, cap)
                am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, next, android.media.AudioManager.FLAG_SHOW_UI)
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun attachBaseContext(base: android.content.Context) {
        val now = base.resources.configuration
        val scale = Logic.uiScale(base.getSharedPreferences("state", MODE_PRIVATE).getInt("uiScale", 0), now.smallestScreenWidthDp)
        val override = android.content.res.Configuration().apply {
            densityDpi = now.densityDpi * scale / 100
            screenWidthDp = now.screenWidthDp * 100 / scale; screenHeightDp = now.screenHeightDp * 100 / scale
            smallestScreenWidthDp = now.smallestScreenWidthDp * 100 / scale
        }
        super.attachBaseContext(if (scale == 100) base else base.createConfigurationContext(override))
    }

    private fun open(i: android.content.Intent?) {
        val data = i?.data
        if (i?.action == android.content.Intent.ACTION_VIEW && data != null)
            androidx.lifecycle.ViewModelProvider(this)[MainViewModel::class.java].openExternal(data)
        if (i?.getBooleanExtra("player", false) == true)
            androidx.lifecycle.ViewModelProvider(this)[MainViewModel::class.java].showPlayer = true
    }
    override fun onNewIntent(intent: android.content.Intent) { super.onNewIntent(intent); setIntent(intent); open(intent) }
    override fun onStart() {
        super.onStart()
        PlaybackService.uiVisible = true
        ArtworkRepository.uiVisible = true
    }
    override fun onStop() {
        PlaybackService.uiVisible = false
        ArtworkRepository.uiVisible = false
        super.onStop()
    }
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        ArtworkRepository.trimMemory(level)
        DsdSource.evictPcm32CacheOnTrim(applicationContext, level)
        if (Logic.artworkTrimAction(level) >= 2) {
            PlaybackService.prefetchSuppressUntilMs = android.os.SystemClock.elapsedRealtime() + Logic.PREFETCH_LOW_MEM_COOLDOWN_MS
        }
    }

    /**
     * 毎日日付が変わったときの自動確認（0.4.3-beta）。
     * 起動中・サービス稼働中に ACTION_DATE_CHANGED を受け取ったら、その日の確認を試みる。
     * 起動していない深夜に日付が変わった場合は、起動時・再開時の確認（Screen内）で補う。
     * 確認そのものは画面のダイアログを出さず、結果だけを記録する（見つかった場合は
     * 次回画面表示時に起動時確認で通知する。自動ダウンロード・自動インストールはしない）。
     * 登録は onCreate / onDestroy で1回だけ行い、回転や再構築で二重登録しない。
     */
    private val dateChangedReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
            if (intent.action != android.content.Intent.ACTION_DATE_CHANGED) return
            val app = context.applicationContext
            if (!PlaybackService.uiVisible) {
                app.getSharedPreferences("state", MODE_PRIVATE).edit().putBoolean("updateCheckDeferred", true).apply()
                return
            }
            if (!PlaybackService.dailyCheckRunning.compareAndSet(false, true)) return
            try {
                Thread {
                    try {
                        runCatching {
                            val prefs = app.getSharedPreferences("state", MODE_PRIVATE)
                            val nowMs = System.currentTimeMillis()
                            val today = Logic.localDateKey(nowMs, java.util.TimeZone.getDefault().id)
                            if (!Logic.isUpdateCooldownActive(prefs.getLong("updateCooldownUntil", 0L), nowMs) &&
                                Logic.shouldDailyUpdateCheck(prefs.getBoolean("autoUpdate", true), prefs.getString("updateCheckedDate", null), today)) {
                                val found = Updater.check(app, prefs.getBoolean("betaChannel", true))
                                val doneAt = System.currentTimeMillis()
                                val doneToday = Logic.localDateKey(doneAt, java.util.TimeZone.getDefault().id)
                                // 成功（新しい版の有無にかかわらず）したときだけその日を記録する。
                                // 失敗時は記録せず、その日中に次回起動・再開で再試行できる。
                                val ed = prefs.edit().putLong("updateChecked", doneAt).putString("updateCheckedDate", doneToday)
                                if (found != null && Logic.shouldRecordPendingUpdate(
                                        found.tag,
                                        prefs.getString("updateNotifiedTag", ""),
                                        prefs.getString("updateSnoozedTag", ""),
                                        prefs.getLong("updateSnoozedUntil", 0),
                                        doneAt
                                    )) {
                                    ed.putString("updatePendingTag", found.tag)
                                        .putString("updatePendingUrl", found.url)
                                        .putString("updatePendingSha", found.sha256)
                                        .putString("updatePendingName", found.name)
                                }
                                ed.apply()
                            }
                        }
                    } finally {
                        PlaybackService.dailyCheckRunning.set(false)
                    }
                }.start()
            } catch (_: Throwable) {
                PlaybackService.dailyCheckRunning.set(false)
            }
        }
    }
    override fun onDestroy() {
        runCatching { unregisterReceiver(dateChangedReceiver) }
        super.onDestroy()
    }

    @Composable
    private fun Screen(vm: MainViewModel = viewModel(), toggleTheme: () -> Unit) {
        val perms = if (Build.VERSION.SDK_INT >= 33)
            arrayOf(Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_MEDIA_VIDEO)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        val ask = rememberLauncherForActivityResult(RequestMultiplePermissions()) { if (it[perms[0]] == true) vm.load() }
        var asked by rememberSaveable { mutableStateOf(false) } // 回転のたびに聞き直さない
        var updateFound by remember { mutableStateOf<Updater.Found?>(null) }
        // 日付単位の自動確認（0.4.3-beta）。起動時・再開時・日付変更ブロードキャストの
        // どの経路からでも「確認済み日」で一元管理し、同じ日は二度確認しない。
        // 旧24時間スロットル（updateChecked の時刻差）は使わず、日付文字列で判定する。
        // 前日23時台に確認済みでも、日付が変われば改めて確認する。
        // 確認に失敗した日は記録せず、その日中に次回再開で再試行できる。
        // 設定で自動確認が OFF のときは確認しない。自動ダウンロード・自動インストールはしない。
        suspend fun runDailyCheck() {
            val prefs = getSharedPreferences("state", MODE_PRIVATE)
            val now = System.currentTimeMillis()
            // ACTION_DATE_CHANGED 経路で保存された未通知の更新があれば拾い上げる
            val pendingTag = prefs.getString("updatePendingTag", null)
            if (!pendingTag.isNullOrEmpty() && prefs.getBoolean("autoUpdate", true)) {
                val pendingUrl = prefs.getString("updatePendingUrl", null)
                val pendingSha = prefs.getString("updatePendingSha", null)
                val pendingName = prefs.getString("updatePendingName", null)
                if (!pendingUrl.isNullOrEmpty() && !pendingName.isNullOrEmpty() &&
                    Logic.shouldRecordPendingUpdate(
                        pendingTag,
                        prefs.getString("updateNotifiedTag", ""),
                        prefs.getString("updateSnoozedTag", ""),
                        prefs.getLong("updateSnoozedUntil", 0),
                        now
                    )) {
                    if (updateFound == null) updateFound = Updater.Found(pendingUrl, pendingSha, pendingTag, pendingName)
                } else {
                    prefs.edit().remove("updatePendingTag").remove("updatePendingUrl").remove("updatePendingSha").remove("updatePendingName").apply()
                }
            }
            val today = Logic.localDateKey(now, java.util.TimeZone.getDefault().id)
            val autoEnabled = prefs.getBoolean("autoUpdate", true)
            val checkedDate = prefs.getString("updateCheckedDate", null)
            val deferred = prefs.getBoolean("updateCheckDeferred", false)
            if (Logic.shouldClearDeferredUpdateFlag(autoEnabled, deferred, checkedDate, today)) {
                prefs.edit().remove("updateCheckDeferred").apply()
            }
            if (!Logic.shouldRunDeferredOrDailyUpdateCheck(autoEnabled, deferred, checkedDate, today)) return
            if (Logic.isUpdateCooldownActive(prefs.getLong("updateCooldownUntil", 0L), now)) return
            if (!PlaybackService.dailyCheckRunning.compareAndSet(false, true)) return
            try {
                val result = withContext(Dispatchers.IO) {
                    runCatching { Updater.check(applicationContext, prefs.getBoolean("betaChannel", true)) }
                }
                if (result.isFailure) return // 確認できなかった日は記録しない（その日中に再試行できる）
                val found = result.getOrNull()
                // 完了時点の日付で記録する（深夜を跨いだ場合は完了した日を記録し、
                // 同じ日に二度確認しない。開始日との差は最大でネットワーク待ち分のみ）
                val doneAt = System.currentTimeMillis()
                val doneToday = Logic.localDateKey(doneAt, java.util.TimeZone.getDefault().id)
                prefs.edit().putLong("updateChecked", doneAt).putString("updateCheckedDate", doneToday)
                    .remove("updateCheckDeferred")
                    .remove("updatePendingTag").remove("updatePendingUrl").remove("updatePendingSha").remove("updatePendingName").apply()
                if (found != null) {
                    val snoozedTag = prefs.getString("updateSnoozedTag", "") ?: ""
                    val snoozedUntil = prefs.getLong("updateSnoozedUntil", 0)
                    val alreadyNotified = prefs.getString("updateNotifiedTag", "") == found.tag
                    val snoozing = snoozedTag == found.tag && doneAt < snoozedUntil
                    if (!alreadyNotified && !snoozing) updateFound = found
                }
            } finally {
                PlaybackService.dailyCheckRunning.set(false)
            }
        }
        LaunchedEffect(Unit) { // 起動時の更新確認（日付単位で1日1回まで、失敗しても表示しない）
            val prefs = getSharedPreferences("state", MODE_PRIVATE)
            prefs.edit().remove("driveKey").apply() // 2.1で入力したキーは使わない。バックアップにも残さない
            runDailyCheck()
        }
        // 再開時（バックグラウンドから戻ったとき）にも日付を再判定する。
        // 起動していない深夜に日付が変わった場合はここでその日の確認を行う。
        // rememberCoroutineScope は @Composable 呼び出しのため、
        // DisposableEffect のブロック内ではなく Composable 直下で取得する。
        val resumeScope = rememberCoroutineScope()
        DisposableEffect(Unit) {
            val observer = androidx.lifecycle.LifecycleEventObserver { _, ev ->
                if (ev == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                    resumeScope.launch { runDailyCheck() }
                }
            }
            val owner = this@MainActivity
            owner.lifecycle.addObserver(observer)
            onDispose { owner.lifecycle.removeObserver(observer) }
        }
        updateFound?.let { f ->
            AlertDialog({ updateFound = null },
                title = { Text("新しい版 ${f.tag} があります") },
                text = { Text("GitHubで新しい版が公開されています。ブラウザで開いて確認しますか？\n（自動ではダウンロード・インストールしません）") },
                confirmButton = { IconLabelButton({
                    updateFound = null
                    val prefs2 = getSharedPreferences("state", MODE_PRIVATE)
                    prefs2.edit().putString("updateNotifiedTag", f.tag)
                        .remove("updatePendingTag").remove("updatePendingUrl").remove("updatePendingSha").remove("updatePendingName").apply()
                    runCatching {
                        val url = f.url
                        val web = if (url.startsWith("${Release.WEB}/releases/download/"))
                            "${Release.WEB}/releases/tag/${f.tag}" else "${Release.WEB}/releases"
                        val uri = android.net.Uri.parse(web)
                        if (uri.host == "github.com") startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, uri))
                    }
                }, IconOpen, "GitHubで見る") },
                dismissButton = { IconLabelButton({
                    updateFound = null
                    val prefs2 = getSharedPreferences("state", MODE_PRIVATE)
                    prefs2.edit().putString("updateNotifiedTag", f.tag)
                        .putString("updateSnoozedTag", f.tag)
                        .putLong("updateSnoozedUntil", System.currentTimeMillis() + 7L * 86_400_000)
                        .remove("updatePendingTag").remove("updatePendingUrl").remove("updatePendingSha").remove("updatePendingName").apply()
                }, IconClose, "あとで") })
        }
        LaunchedEffect(Unit) { if (!asked || vm.songs.isEmpty() && checkSelfPermission(perms[0]) == android.content.pm.PackageManager.PERMISSION_GRANTED) { asked = true; ask.launch(perms) } }
        val prefs = remember { getSharedPreferences("state", MODE_PRIVATE) }
        var cap by remember { mutableIntStateOf(prefs.getInt("cap", 100)) }
        var query by rememberSaveable { mutableStateOf("") }
        var playbackExpanded by rememberSaveable { mutableStateOf(prefs.getBoolean("barExpanded", false)) }
        LaunchedEffect(playbackExpanded) { prefs.edit().putBoolean("barExpanded", playbackExpanded).apply() }
        androidx.activity.compose.BackHandler(vm.tab != "曲") {
            vm.tab = if (vm.tab.startsWith("al=")) "アルバム" else if (vm.tab.startsWith("dir=")) "フォルダ" else if (vm.tab.startsWith("ar=")) "アーティスト"
                else if (vm.tab.startsWith("pl:")) "リスト" else "曲"
        }
        val shown = remember(vm.songs, query) { vm.songs.filter { query.isBlank() || "${it.title} ${it.artist}".contains(query, true) } }
        val screen = androidx.compose.ui.platform.LocalConfiguration.current
        val wide = Logic.isWide(screen.screenWidthDp, screen.screenHeightDp)
        val sidePlayer = Logic.showSidePlayer(screen.screenWidthDp, screen.screenHeightDp)
        val sideWidth = Logic.sidePaneWidthDp(screen.screenWidthDp)
        val compact = screen.screenHeightDp < 480 // 横向きのスマホなど
        val foldOffset = remember { androidx.compose.animation.core.Animatable(0f) }
        val foldScope = rememberCoroutineScope()
        val foldChevron by androidx.compose.animation.core.animateFloatAsState(if (playbackExpanded) 0f else 180f, androidx.compose.animation.core.spring(), label = "foldChevron")
        val playback: @Composable ColumnScope.() -> Unit = {
            if (playbackExpanded) {
                val density = LocalDensity.current
                val closeThresholdPx = with(density) { 120.dp.toPx() }
                val maxFoldPx = with(density) { 220.dp.toPx() }
                Box(Modifier.fillMaxWidth().height(48.dp).offset { androidx.compose.ui.unit.IntOffset(0, foldOffset.value.toInt()) }
                    .pointerInput(Unit) { detectVerticalDragGestures(onDragEnd = {
                        val close = foldOffset.value > closeThresholdPx
                        if (close) playbackExpanded = false
                        foldScope.launch { if (close) foldOffset.snapTo(0f) else foldOffset.animateTo(0f, androidx.compose.animation.core.spring()) }
                    }) { change, dragAmount -> change.consume(); foldScope.launch { foldOffset.snapTo((foldOffset.value + dragAmount).coerceIn(0f, maxFoldPx)) } } },
                    androidx.compose.ui.Alignment.Center) { Icon(IconExpandMore, "下へスワイプで閉じる", Modifier.size(24.dp).graphicsLayer { rotationZ = foldChevron }, tint = MaterialTheme.colorScheme.primary) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    val foldSource = rememberPressSource()
                    IconButton({ playbackExpanded = false }, Modifier.size(48.dp).pressScale(foldSource), interactionSource = foldSource) { Icon(IconExpandMore, "折りたたむ", Modifier.size(28.dp).graphicsLayer { rotationZ = foldChevron }, tint = MaterialTheme.colorScheme.primary) }
                }
                Panel { NowPlaying(vm, prefs.getBoolean("simple", false)) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    val prevSource = rememberPressSource()
                    IconButton({ vm.player?.seekToPrevious() }, Modifier.size(56.dp).pressScale(prevSource), interactionSource = prevSource) { Glyph(IconPrev, "前へ", size = 36.dp) }
                    val plNow = vm.player
                    val playSource = rememberPressSource()
                    Button({ plNow?.let { if (it.isPlaying) it.pause() else it.play() } }, Modifier.size(64.dp).pressScale(playSource, 0.94f), shape = androidx.compose.foundation.shape.CircleShape, interactionSource = playSource) {
                        val nowPlaying = plNow?.isPlaying == true
                        MorphIcon(if (nowPlaying) IconPause else IconPlay, if (nowPlaying) "一時停止" else "再生", tint = MaterialTheme.colorScheme.onPrimary, size = 40.dp)
                    }
                    val nextSource = rememberPressSource()
                    IconButton({ vm.player?.seekToNext() }, Modifier.size(56.dp).pressScale(nextSource), interactionSource = nextSource) { Glyph(IconNext, "次へ", size = 36.dp) }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(0, 30, 60, 90, 480).forEach { m -> SleepChip({ vm.sleep(m) }, if (m == 0) "解除" else "${m}分") } }
                Text("音量上限 $cap%")
                Slider(cap / 100f, { cap = (it * 100).toInt(); prefs.edit().putInt("cap", cap).apply() },
                    colors = SliderDefaults.colors(thumbColor = MaterialTheme.colorScheme.primary,
                        activeTrackColor = MaterialTheme.colorScheme.primary,
                        inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        activeTickColor = MaterialTheme.colorScheme.primary,
                        inactiveTickColor = MaterialTheme.colorScheme.surfaceContainerHighest),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp))
            } else {
                MiniPlayer(vm) { playbackExpanded = true }
            }
        }
        // 一覧はどの向きでも同じ構造に置き、スクロール位置を保てるようにする
        Row(Modifier.safeDrawingPadding().padding(if (compact) 4.dp else 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f).fillMaxHeight()) {
            if (!compact) TopHeader(vm.songs.firstOrNull { it.id == vm.playingId }?.ext ?: "")
            Box(Modifier.weight(1f).tabSwipe(vm)) { Library(vm, shown, { query = it }, toggleTheme) }
            if (!wide) {
                HorizontalDivider()
                // 展開時は一覧を押しつぶさず、再生欄が画面下部に収まる高さでスクロールする
                Column(Modifier.heightIn(max = (screen.screenHeightDp * 45 / 100).dp).verticalScroll(rememberScrollState()).animateContentSize(spring()), content = playback)
            }
            BottomMenu(vm, shown, query) { query = it }
            }
            if (wide) Column(Modifier.width(sideWidth.dp).fillMaxHeight()) {
                if (compact) TopHeader(vm.songs.firstOrNull { it.id == vm.playingId }?.ext ?: "")
                if (sidePlayer) {
                    Surface(Modifier.weight(1f).fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        PlayerScreen(vm, embedded = true, paneWidthDp = sideWidth)
                    }
                } else {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), content = playback)
                }
            }
        }
        androidx.compose.animation.AnimatedVisibility(vm.showPlayer, enter = androidx.compose.animation.slideInVertically { it }, exit = androidx.compose.animation.slideOutVertically { it }) {
            Surface(Modifier.fillMaxSize()) { PlayerScreen(vm) } }
        androidx.compose.animation.AnimatedVisibility(vm.showEq, enter = androidx.compose.animation.slideInHorizontally { it }, exit = androidx.compose.animation.slideOutHorizontally { it }) {
            Surface(Modifier.fillMaxSize()) { EqScreen(vm) } }
    }
}

@Composable
fun NowPlaying(vm: MainViewModel, simple: Boolean) {
    var id by remember(vm.player) { mutableStateOf(vm.player?.currentMediaItem?.mediaId) }
    val prefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("state", android.content.Context.MODE_PRIVATE)
    val song = vm.songs.firstOrNull { it.id == id }
    var changes by remember { mutableIntStateOf(0) }
    DisposableEffect(vm.player) {
        id = vm.player?.currentMediaItem?.mediaId
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                id = player.currentMediaItem?.mediaId
                changes++
            }
        }
        vm.player?.addListener(listener); onDispose { vm.player?.removeListener(listener) }
    }
    Text(song?.title ?: vm.playingTitle ?: "")
    if (prefs.getBoolean("showArtist", false)) Text(song?.artist ?: "")
    if (prefs.getBoolean("showInfo", false)) Text("${prefs.getString("mode", "")} ${prefs.getString("src", "")}")
    Row {
        changes.toString() // 切り替えをすぐ表示へ反映
        val shuffleOn = vm.player?.shuffleModeEnabled == true
        val repeatModeNow = vm.player?.repeatMode ?: 0
        IconButton({ vm.player?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }, Modifier.size(48.dp)) {
            Glyph(IconShuffle, "シャッフル" + if (shuffleOn) "オン" else "オフ",
                tint = if (shuffleOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton({ vm.player?.let { it.repeatMode = (it.repeatMode + 1) % 3 } }, Modifier.size(48.dp)) {
            Glyph(if (repeatModeNow == Player.REPEAT_MODE_ONE) IconRepeatOne else IconRepeat,
                "リピート:" + listOf("オフ", "1曲", "全曲")[repeatModeNow],
                tint = if (repeatModeNow != Player.REPEAT_MODE_OFF) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (!simple) SeekBar(vm.player)
    SleepStatus()
    IconButton({ vm.showPlayer = true }, Modifier.size(48.dp)) { Glyph(IconOpen, "再生画面を開く", size = 28.dp) }
}
