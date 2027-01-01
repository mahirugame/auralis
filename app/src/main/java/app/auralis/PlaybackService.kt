@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.auralis

import android.content.Intent
import android.media.*
import android.os.*
import androidx.media3.common.*
import androidx.media3.common.AudioAttributes
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.*
import com.google.common.util.concurrent.Futures

class PlaybackService : MediaSessionService() {
    companion object {
        @Volatile var running = false
        @Volatile var uiVisible = false
        @Volatile var playingHint = false
        @Volatile var stoppingFlag = false
        @Volatile var suppressedFlag = false
        @Volatile var prefetchSuppressUntilMs = 0L
        @Volatile private var activeInstance: java.lang.ref.WeakReference<PlaybackService>? = null
        val audioTrackUnderruns = java.util.concurrent.atomic.AtomicLong(0L)
        val audioTrackUnderrunsRecent = java.util.concurrent.atomic.AtomicLong(0L)
        /** 日付単位の自動確認が実行中かどうか（画面側と共有して二重確認を防ぐ） */
        val dailyCheckRunning = java.util.concurrent.atomic.AtomicBoolean(false)
        private val replayGainRegex = Regex("(?i)replaygain_track_gain[^-+0-9]*([-+]?[0-9.]+)")
        fun onDismissBroadcastReceived() {
            val svc = activeInstance?.get() ?: return
            if (Looper.myLooper() == Looper.getMainLooper()) svc.scheduleDismissRepost()
            else svc.handler.post { svc.scheduleDismissRepost() }
        }
    }
    private lateinit var player: ExoPlayer
    private lateinit var session: MediaSession
    private lateinit var am: AudioManager
    private val prefs by lazy { getSharedPreferences("state", MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())
    private val prefetchExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "auralis-prefetch").apply { isDaemon = true } }
    @Volatile private var lastPrefetchedId: String? = null
    @Volatile private var stopping = false
    private val deferredSave = Runnable { save() }
    private var notifImmediateSent = false
    private var sleepAt = 0L
    private var ticks = 0
    private var fade = 1f
    private var gain = 1f
    private var fails = 0
    private var lastVol = -1
    private var eq: android.media.audiofx.Equalizer? = null
    private var silentTrack: AudioTrack? = null
    private val notification by lazy { PlaybackNotification(this) { prefs.getBoolean("notifDetail", true) } }
    private val power by lazy { getSystemService(PowerManager::class.java) }
    private val changed = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, k ->
        if (k == "notifDetail") onUpdateNotification(session, playingHint)
        if (k == "restored" && prefs.getBoolean("restored", false)) { player.pause(); later() }
        if (k in setOf("direct", "usb", "float", "offload", "bigBuf", "dsdOut", "peqOn", "peqRev", "ignoreFocus")) later()
        else if (k != null && (k.startsWith("eq") || k == "rg")) dsp()
    }

    private val logBuf = ArrayDeque<String>()
    private var logLoaded = false
    private val logFmt = java.text.SimpleDateFormat("MM/dd HH:mm:ss", java.util.Locale.US)
    private val flushLog = Runnable {
        val text = synchronized(logBuf) { logBuf.joinToString("\n") }
        prefs.edit().putString("log", text).apply()
    }
    private fun log(m: String, important: Boolean = false) {
        // BG再生中のログ文字列生成・IPC（getStreamVolume）・不要な書き込みを抑止する
        if (!uiVisible && !important) return
        val line = synchronized(logBuf) {
            if (!logLoaded) {
                logLoaded = true
                prefs.getString("log", "").orEmpty().lines().filter { it.isNotEmpty() }.take(100).forEach { logBuf.addLast(it) }
            }
            val t = logFmt.format(java.util.Date())
            val entry = "$t $m play=$playingHint vol=${am.getStreamVolume(AudioManager.STREAM_MUSIC)} backend=${prefs.getString("backendNow", "-")} shizuku=${prefs.getString("shizuku", "-")}"
            logBuf.addFirst(entry)
            while (logBuf.size > 100) logBuf.removeLast()
            entry
        }
        if (line.isNotEmpty()) {
            handler.removeCallbacks(flushLog)
            handler.postDelayed(flushLog, if (uiVisible) 2000L else 10_000L)
        }
    }
    private fun renderers() = object : androidx.media3.exoplayer.DefaultRenderersFactory(this) {
        override fun buildAudioSink(context: android.content.Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): androidx.media3.exoplayer.audio.AudioSink = UsbSink(context,
            androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(Logic.enableFloatOutput(prefs.getBoolean("float", false), prefs.getBoolean("direct", false), prefs.getBoolean("usb", false)))
                .setAudioProcessors(if (Logic.bypassPeq(prefs.getBoolean("float", false), prefs.getBoolean("direct", false), prefs.getBoolean("usb", false))) arrayOf<androidx.media3.common.audio.AudioProcessor>()
                    else arrayOf<androidx.media3.common.audio.AudioProcessor>(ParametricEq(prefs)))
                .setAudioTrackBufferSizeProvider(androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider.Builder()
                    .apply {
                        val (minUs, maxUs) = Logic.pcmBufferUs(prefs.getBoolean("bigBuf", false))
                        setMinPcmBufferDurationUs(minUs)
                        setMaxPcmBufferDurationUs(maxUs)
                    }.build()).build())
    }.setExtensionRendererMode(androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
    private fun profile(d: AudioDeviceInfo) {
        val (v, peq) = Logic.profile(prefs.getString("prof:${d.productName}:${d.type}", null) ?: return) ?: return
        val e = prefs.edit().putBoolean("eqOn", v[0] == "true")
        for (i in 0..4) e.putInt("eq$i", v[i + 1].toIntOrNull() ?: 0)
        if (peq.size == 9) {
            e.putBoolean("peqOn", v[6] == "true")
            listOf("pf", "pg", "pq").forEachIndexed { k, key -> for (b in 0..2) e.putFloat("$key$b", peq[b * 3 + k]) }
            e.putInt("peqRev", prefs.getInt("peqRev", 0) + 1)
        }
        e.apply()
    }
    private var lastSrcKey = ""
    private var lastBitKey = ""
    private fun dsp() {
        val offload = Logic.offloadAllowed(prefs.getBoolean("offload", false),
            listOf("usb", "direct", "eqOn", "peqOn", "rg").any { prefs.getBoolean(it, false) })
        val prefsNow = player.trackSelectionParameters.audioOffloadPreferences
        val mode = if (offload) TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
            else TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
        if (prefsNow.audioOffloadMode != mode) player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setAudioOffloadPreferences(TrackSelectionParameters.AudioOffloadPreferences.Builder().setAudioOffloadMode(mode).build()).build()
        runCatching {
            eq?.let { e ->
                val bandList = (0 until e.numberOfBands).joinToString(",") { (e.getCenterFreq(it.toShort()) / 1000).toString() }
                if (prefs.getString("eqBands", null) != bandList) prefs.edit().putString("eqBands", bandList).apply()
                for (i in 0 until e.numberOfBands) e.setBandLevel(i.toShort(), (prefs.getInt("eq$i", 0) * 100).toShort())
                e.enabled = prefs.getBoolean("eqOn", false) && !prefs.getBoolean("direct", false)
            }
        }.onFailure { log("EQ error $it") }
        val tags = player.currentTracks.groups.filter { it.isSelected }.map { it.getTrackFormat(0) }
            .firstOrNull { it.sampleMimeType?.startsWith("audio") == true }
        val db = if (prefs.getBoolean("rg", false) && !prefs.getBoolean("direct", false) && tags?.metadata != null) {
            replayGainRegex.find(tags.metadata.toString())?.groupValues?.get(1)?.toFloatOrNull()
        } else null
        gain = if (prefs.getBoolean("rg", false) && !prefs.getBoolean("direct", false) && db != null) Math.pow(10.0, db / 20.0).toFloat().coerceIn(0f, 1f) else 1f
        player.volume = Logic.effectiveGain(1f, fade, gain)
        if (tags != null) {
            if (Build.VERSION.SDK_INT >= 34) {
                val bitKey = "${prefs.getBoolean("bit", false)}|${tags.sampleRate}|${tags.channelCount}"
                if (bitKey != lastBitKey) {
                    lastBitKey = bitKey
                    runCatching { bitPerfect(tags.sampleRate, tags.channelCount) }.onFailure { log("USB $it") }
                }
            }
            val srcKey = "${tags.sampleMimeType}|${tags.sampleRate}|${tags.channelCount}|${tags.pcmEncoding}"
            if (srcKey != lastSrcKey) {
                lastSrcKey = srcKey
                prefs.edit().putInt("srcRate", tags.sampleRate).putInt("srcBits", when (tags.pcmEncoding) {
                    C.ENCODING_PCM_16BIT -> 16; C.ENCODING_PCM_24BIT -> 24; C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 32; else -> 0 })
                    .putString("src", "${tags.sampleMimeType} ${tags.sampleRate}Hz ${tags.channelCount}ch").apply()
            }
        }
    }

    @androidx.annotation.RequiresApi(34)
    private fun bitPerfect(sampleRate: Int, channelCount: Int) {
        val enabled = prefs.getBoolean("bit", false)
        val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter {
            it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
        val attrs = android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).build()
        if (outputs.isEmpty()) {
            prefs.edit().putString("bitState", if (enabled) "USB出力なし" else "解除").apply()
            return
        }
        val state = outputs.joinToString(" / ") { device ->
            if (!enabled) {
                if (am.clearPreferredMixerAttributes(attrs, device)) "${device.productName}: 解除" else "${device.productName}: 未設定"
            } else if (sampleRate <= 0 || channelCount <= 0) {
                "${device.productName}: 再生形式不明"
            } else {
                val supported = am.getSupportedMixerAttributes(device).firstOrNull { mixer ->
                    mixer.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT &&
                        mixer.format.sampleRate == sampleRate && mixer.format.channelCount == channelCount &&
                        mixer.format.encoding == AudioFormat.ENCODING_PCM_16BIT
                }
                if (supported != null && am.setPreferredMixerAttributes(attrs, device, supported))
                    "${device.productName}: ${sampleRate}Hz 16bit要求中" else "${device.productName}: 対応形式なし"
            }
        }
        prefs.edit().putString("bitState", state).apply()
    }

    /** 音量は下げるだけで、上げない */
    private fun enforceCap(): Boolean {
        val s = AudioManager.STREAM_MUSIC
        val max = Logic.cap(am.getStreamMaxVolume(s), prefs.getInt("cap", 100))
        if (am.getStreamVolume(s) <= max) return false
        am.setStreamVolume(s, max, 0); return true
    }

    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) { lastBitKey = ""; if (enforceCap()) player.pause(); added.filter { it.isSink }.forEach { profile(it) }; log("接続 " + added.joinToString { it.productName }) }
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) { lastBitKey = ""; log("切断 " + removed.joinToString { it.productName }) }
    }

    private val tick = object : Runnable {
        override fun run() {
            val vol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (prefs.getBoolean("jumpGuard", false) && !prefs.getBoolean("usbActive", false) && lastVol >= 0 && vol - lastVol > am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) / 3) {
                player.pause(); log("急な音量上昇 $lastVol→$vol")
            }
            enforceCap(); lastVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (sleepAt > 0) {
                val left = sleepAt - SystemClock.elapsedRealtime()
                if (left <= 0) { player.pause(); fade = 1f; sleepAt = 0; prefs.edit().remove("sleepWall").putBoolean("slept", true).apply() }
                else {
                    // 設定時のみ、指定時間後に60秒かけて下げる
                    val dim = Logic.dim(prefs.getInt("dimMin", 0), System.currentTimeMillis() - prefs.getLong("sleepStart", 0))
                    fade = (left / 30_000f).coerceAtMost(1f) * dim
                }
                player.volume = Logic.effectiveGain(1f, fade, gain)
            }
            val saveEvery = if (uiVisible) 15 else 60
            if (++ticks % saveEvery == 0) save()
            if (playingHint && power.isInteractive) notification.refresh() // 画面が消えている間は更新しない
            if (playingHint && player.mediaItemCount > 1) {
                val nextIdx = player.nextMediaItemIndex
                if (nextIdx != C.INDEX_UNSET && nextIdx in 0 until player.mediaItemCount) {
                    val nextItem = player.getMediaItemAt(nextIdx)
                    val nextId = nextItem.mediaId
                    val nowElapsed = SystemClock.elapsedRealtime()
                    val memSuppressed = Logic.isPrefetchSuppressedByMemory(false, nowElapsed, prefetchSuppressUntilMs)
                    if (Logic.shouldPrefetchNext(player.currentPosition, player.duration, nextId, lastPrefetchedId, memSuppressed)) {
                        val actMgr = getSystemService(android.app.ActivityManager::class.java)
                        val mi = android.app.ActivityManager.MemoryInfo()
                        val isLowMem = runCatching { actMgr?.getMemoryInfo(mi); mi.lowMemory }.getOrDefault(false)
                        if (Logic.isPrefetchSuppressedByMemory(isLowMem, nowElapsed, prefetchSuppressUntilMs)) {
                            prefetchSuppressUntilMs = nowElapsed + Logic.PREFETCH_LOW_MEM_COOLDOWN_MS
                        } else {
                            lastPrefetchedId = nextId
                            val nextUri = nextItem.localConfiguration?.uri
                            prefetchExecutor.execute {
                                runCatching {
                                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                                    if (!names.containsKey(nextId)) {
                                        if (nextId.startsWith("file:")) nextUri?.lastPathSegment?.let { names[nextId] = it }
                                        else if (nextUri != null && nextId.startsWith("content:")) {
                                            contentResolver.query(nextUri, arrayOf("_display_name"), null, null, null)?.use { c ->
                                                if (c.moveToFirst()) names[nextId] = c.getString(0) ?: ""
                                            }
                                        }
                                    }
                                    if (nextUri != null) {
                                        contentResolver.openInputStream(nextUri)?.use { inp ->
                                            inp.read(ByteArray(64 * 1024))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            handler.postDelayed(this, 1000)
        }
    }

    @Volatile private var queueDirty = true
    @Volatile private var lastSavedQueue = ""
    @Volatile private var lastSavedIndex = -1
    @Volatile private var lastSavedPos = -1L
    private fun resetQueueCache() {
        queueDirty = true; lastSavedQueue = ""; lastSavedIndex = -1; lastSavedPos = -1L
    }
    private fun syncQueueCache(ids: String, idx: Int, pos: Long) {
        queueDirty = false; lastSavedQueue = ids; lastSavedIndex = idx; lastSavedPos = pos
    }
    private fun save() {
        if (prefs.getBoolean("restored", false)) return
        if (player.mediaItemCount == 0) return
        val idx = player.currentMediaItemIndex
        val pos = player.currentPosition
        val ids = if (queueDirty || lastSavedQueue.isEmpty()) {
            (0 until player.mediaItemCount).joinToString(",") { player.getMediaItemAt(it).mediaId }
        } else lastSavedQueue
        queueDirty = false
        if (ids == lastSavedQueue && idx == lastSavedIndex && pos == lastSavedPos) return
        val ed = prefs.edit().putInt("index", idx).putLong("pos", pos)
        if (ids != lastSavedQueue) ed.putString("queue", ids)
        ed.apply()
        lastSavedQueue = ids; lastSavedIndex = idx; lastSavedPos = pos
    }

    private val gate = ResumeGate()
    private val rebuild = Runnable {
        val was = player.playWhenReady
        save(); eq?.release(); eq = null; player.release()
        buildPlayer(); session.player = player
        runCatching { eq = android.media.audiofx.Equalizer(0, player.audioSessionId) }
        dsp(); player.playWhenReady = was; log("再生方式を再構築")
    }
    private fun later() { handler.removeCallbacks(rebuild); handler.postDelayed(rebuild, 400) }

    private val usb = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) {
            if (!prefs.getBoolean("usb", false)) return
            // USBメモリやキーボードの抜き差しでは何もしない
            @Suppress("DEPRECATION") val device = i.getParcelableExtra<android.hardware.usb.UsbDevice>(android.hardware.usb.UsbManager.EXTRA_DEVICE)
            if (i.action != "app.auralis.USB" && (device == null || !Usb.isAudio(device))) return
            if (i.action == android.hardware.usb.UsbManager.ACTION_USB_DEVICE_DETACHED) {
                if (Usb.device(c) != null) return
                val was = player.playWhenReady; player.pause(); gate.onDisconnect(was); log("USB DAC切断", important = true)
                prefs.edit().remove("usbLost").putBoolean("usbActive", false).putString("usbState", "DAC切断").remove("backendNow").apply(); later()
            } else if (Usb.ready(c)) {
                prefs.edit().remove("dsdBlock").putInt("usbReconnects", prefs.getInt("usbReconnects", 0) + 1).apply(); log("USB DAC復帰", important = true); later()
                if (prefs.getBoolean("autoResume", false) && gate.wanted) {
                    val token = gate.arm() // 再構築の後に、他の操作がなければ再開
                    handler.postDelayed({ if (Usb.ready(this@PlaybackService) && gate.consume(token)) player.play() }, 1200)
                }
            } else if (Usb.device(c) != null && i.action == android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED) {
                // 接続検知時に許可を促す。再生開始時まで待たないことで初回再生の失敗を減らす
                prefs.edit().putString("usbState", "DAC接続。USB DACの使用を許可してください").apply()
                log("USB DAC接続（許可待ち）")
                Usb.request(c)
            }
        }
    }
    private val usbSys: android.content.BroadcastReceiver = usb
    private val noisy = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) {
            if (!prefs.getBoolean("usb", false)) return // OFFの時はExoPlayerが処理する
            if (!prefs.getBoolean("usbActive", false) && SystemClock.elapsedRealtime() > prefs.getLong("usbOpenAt", 0) + 3000) player.pause()
        }
    }
    /**
     * 日付変更時の自動確認（0.4.3-beta）。サービス稼働中に日付が変わったら、その日の確認を試みる。
     * 画面側（MainActivity）と「確認済み日」の記録を共有し、同じ日は二度確認しない。
     * ここでは画面を出さず、結果だけを記録する（通知・スヌーズは画面側の起動時確認に任せる）。
     * 自動ダウンロード・自動インストールはしない。登録は onCreate / onDestroy で1回だけ行う。
     */
    private val dateChanged = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) {
            if (i.action != Intent.ACTION_DATE_CHANGED) return
            if (!uiVisible) {
                prefs.edit().putBoolean("updateCheckDeferred", true).apply()
                return
            }
            if (!dailyCheckRunning.compareAndSet(false, true)) return
            try {
                Thread {
                    try {
                        runCatching {
                            val nowMs = System.currentTimeMillis()
                            val today = Logic.localDateKey(nowMs, java.util.TimeZone.getDefault().id)
                            if (!Logic.isUpdateCooldownActive(prefs.getLong("updateCooldownUntil", 0L), nowMs) &&
                                Logic.shouldDailyUpdateCheck(prefs.getBoolean("autoUpdate", true), prefs.getString("updateCheckedDate", null), today)) {
                                val found = Updater.check(applicationContext, prefs.getBoolean("betaChannel", true))
                                val doneAt = System.currentTimeMillis()
                                val doneToday = Logic.localDateKey(doneAt, java.util.TimeZone.getDefault().id)
                                // 成功（新しい版の有無にかかわらず）したときだけその日を記録する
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
                        dailyCheckRunning.set(false)
                    }
                }.start()
            } catch (_: Throwable) {
                dailyCheckRunning.set(false)
            }
        }
    }
    private fun shizuku(state: String) { prefs.edit().putString("shizuku", state).apply(); log("Shizuku $state") }
    private val alive = rikka.shizuku.Shizuku.OnBinderReceivedListener { shizuku("接続") }
    private val dead = rikka.shizuku.Shizuku.OnBinderDeadListener { shizuku("切断") }

    private fun buildPlayer() {
        // DAC direct出力の許可は設定 usb に従う（既定OFF）。起動時に上書きしない
        prefs.edit().remove("restored").remove("usbLost").putBoolean("usbActive", false).apply()
        val attrs = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        player = ExoPlayer.Builder(this, renderers())
            .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(this).setDataSourceFactory(DsdSource.factory(this)))
            .setAudioAttributes(attrs, Logic.handleAudioFocus(prefs.getBoolean("ignoreFocus", false)))
            .setHandleAudioBecomingNoisy(!prefs.getBoolean("usb", false)).setWakeMode(C.WAKE_MODE_LOCAL).build()
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
            .setAudioOffloadPreferences(TrackSelectionParameters.AudioOffloadPreferences.Builder().setAudioOffloadMode(
                if (prefs.getBoolean("offload", false) && listOf("usb", "direct", "eqOn", "peqOn", "rg").none { prefs.getBoolean(it, false) }) TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
                else TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED).build()).build()
        player.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onAudioTrackInitialized(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                                                 config: androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig) {
                val enc = when (config.encoding) { 2 -> "16bit"; 4 -> "32bit float"; else -> "encoding ${config.encoding}" }
                val capable = if (Build.VERSION.SDK_INT >= 29) runCatching {
                    val fmt = AudioFormat.Builder().setSampleRate(config.sampleRate)
                        .setEncoding(config.encoding).setChannelMask(config.channelConfig).build()
                    val aa = android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).build()
                    if (Build.VERSION.SDK_INT >= 33) {
                        AudioManager.getDirectPlaybackSupport(fmt, aa) != AudioManager.DIRECT_PLAYBACK_NOT_SUPPORTED
                    } else {
                        @Suppress("DEPRECATION")
                        AudioTrack.isDirectPlaybackSupported(fmt, aa)
                    }
                }.getOrNull() else null
                prefs.edit().putInt("outRate", config.sampleRate).putInt("outBits", when (config.encoding) { 2 -> 16; 21 -> 24; 4, 22 -> 32; else -> 0 })
                    .putString("out", "${config.sampleRate}Hz $enc")
                    .putString("backendNow", Logic.backend(config.offload, capable)).apply()
            }
            override fun onAudioUnderrun(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                bufferSize: Int,
                bufferSizeMs: Long,
                elapsedSinceLastFeedMs: Long
            ) {
                val count = audioTrackUnderruns.incrementAndGet()
                val recent = audioTrackUnderrunsRecent.incrementAndGet()
                prefs.edit().putLong("atUnderruns", count).putLong("atUnderrunsRecent", recent).apply()
            }
        })
        val ids = prefs.getString("queue", "").orEmpty().split(",").filter { it.isNotEmpty() }
        if (ids.isNotEmpty()) {
            // 壊れた曲がキューに残っていると起動のたびに同じ場所で落ちるため、復元前に弾く
            if (ids.none { it.startsWith("content:") || it.startsWith("file:") }) {
                val restored = Logic.resumeState(ids.joinToString(","), prefs.getInt("index", 0), prefs.getLong("pos", 0))
                if (restored != null) {
                    player.setMediaItems(restored.ids.map { named(it) }, restored.index, restored.positionMs)
                    player.prepare()
                }
            } else {
                val targetPlayer = player
                val savedIndex = prefs.getInt("index", 0)
                val savedPos = prefs.getLong("pos", 0)
                Thread {
                    val valid = AudioFiles.playableIds(this@PlaybackService, ids)
                    handler.post {
                        if (!running || player !== targetPlayer || targetPlayer.mediaItemCount > 0) return@post
                        if (valid.size != ids.size) {
                            val kept = Logic.resumeState(valid.joinToString(","), savedIndex, savedPos)
                            if (kept == null) { prefs.edit().remove("queue").remove("index").remove("pos").apply(); resetQueueCache() }
                            else {
                                val q = kept.ids.joinToString(",")
                                prefs.edit().putString("queue", q).putInt("index", kept.index).putLong("pos", kept.positionMs).apply()
                                syncQueueCache(q, kept.index, kept.positionMs)
                            }
                        }
                        val restored = Logic.resumeState(prefs.getString("queue", ""), prefs.getInt("index", 0), prefs.getLong("pos", 0))
                        if (restored != null) {
                            targetPlayer.setMediaItems(restored.ids.map { named(it) }, restored.index, restored.positionMs)
                            targetPlayer.prepare()
                        }
                    }
                }.start()
            }
        }
        player.addListener(object : Player.Listener {
            override fun onEvents(p: Player, e: Player.Events) {
                if (!::session.isInitialized) return
                if (e.containsAny(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED)) session.setCustomLayout(PlaybackNotification.buttons(p))
                val alreadySent = notifImmediateSent
                notifImmediateSent = false
                val needsExtra = e.containsAny(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED,
                    Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION)
                if (needsExtra || (!alreadySent && e.containsAny(Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_IS_PLAYING_CHANGED))) {
                    if (!stopping) notification.refresh(immediate = true)
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playingHint = isPlaying
                handler.removeCallbacks(deferredSave)
                handler.post(deferredSave)
            }
            override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED || reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) {
                    gate.onUserRequest()
                    fails = 0
                }
                if (item != null) {
                    audioTrackUnderrunsRecent.set(0L)
                    prefs.edit().putLong("atUnderrunsRecent", 0L).apply()
                    if (prefs.getBoolean("usbActive", false)) runCatching { Usb.resetUnderrunsRecent() }
                }
                save()
                val id = item?.mediaId ?: return
                val h = prefs.getString("history", "").orEmpty().split(",").filter { it.isNotEmpty() && it != id }
                reshuffleAtEnd()
                prefs.edit().putString("history", (listOf(id) + h).take(100).joinToString(",")).apply()
            }
            override fun onRepeatModeChanged(mode: Int) { prefs.edit().putInt("repeat", mode).apply() }
            override fun onShuffleModeEnabledChanged(on: Boolean) { played.clear(); played.add(player.currentMediaItemIndex); prefs.edit().putBoolean("shuffle", on).apply() }
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) { played.clear(); queueDirty = true }
                if (player.mediaItemCount == 0) { prefs.edit().remove("queue").apply(); resetQueueCache() } else save()
            }
            override fun onTracksChanged(tracks: Tracks) = dsp()
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) fails = 0
                if (state == Player.STATE_ENDED) { save() } // 終了後もサービスは残す（次曲・再開・通知操作を止めない）
            }
            override fun onPlayWhenReadyChanged(on: Boolean, reason: Int) {
                if (on) resumeFromStop()
                playingHint = Logic.notifPlaying(on, player.playbackState, Player.STATE_ENDED)
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) gate.onUserRequest()
                if (::session.isInitialized && !stopping) { notifImmediateSent = true; notification.refresh(immediate = true) }
                if (on) prefs.edit().remove("slept").apply()
                log("playWhenReady=$on reason=$reason")
            }
            override fun onPlayerError(error: PlaybackException) {
                prefs.edit().putString("lastError", Logic.oneLineError(error.errorCodeName)).apply()
                log("再生エラー ${error.errorCodeName}", important = true)
                // 偽装ファイル等で再生エラーが起きてもアプリが落ちないよう、全体を例外安全にする。
                // 処理中の同期例外（キュー構築・通知等）で落ちるとクラッシュループになるため、
                // 最終手段としてプレイヤーを停止し、保存済みキューから失敗曲を確実に外す。
                runCatching {
                    if (prefs.getBoolean("usbLost", false)) { // 切断時は次の曲へ進めない
                        prefs.edit().remove("usbLost").apply(); val was = player.playWhenReady; player.pause(); gate.onDisconnect(was); return@runCatching
                    }
                    if (prefs.getBoolean("dsdRetry", false)) {
                        prefs.edit().remove("dsdRetry").apply()
                        val i = player.currentMediaItemIndex; val at = player.currentPosition
                        player.stop(); player.seekTo(i, at); player.prepare(); return@runCatching
                    }
                    val failed = player.currentMediaItem?.localConfiguration?.uri?.toString()
                    val tried = prefs.getStringSet("ffmpegRetry", emptySet()).orEmpty()
                    if (failed != null && failed !in tried && Logic.canTranscode(error.errorCode)) {
                        prefs.edit().putStringSet("ffmpegRetry", tried + failed).apply(); log("FFmpeg変換で再試行")
                        val i = player.currentMediaItemIndex
                        player.stop(); player.seekTo(i, 0); player.prepare(); return@runCatching
                    }
                    if (++fails <= 3) {
                        // 壊れた曲をキューと保存状態から外してから次へ進む。外さないと再起動で同じ曲から落ちる
                        val ids = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
                        val kept = Logic.withoutFailed(ids, player.currentMediaItemIndex, player.currentMediaItemIndex)
                        player.stop()
                        if (kept == null) {
                            player.clearMediaItems()
                            prefs.edit().remove("queue").remove("index").remove("pos").apply()
                            resetQueueCache()
                            log("再生できない曲をキューから除去（キューが空になりました）")
                            return@runCatching
                        }
                        player.setMediaItems(kept.ids.map { named(it) }, kept.index, 0)
                        val q = kept.ids.joinToString(",")
                        prefs.edit().putString("queue", q).putInt("index", kept.index).putLong("pos", 0).apply()
                        syncQueueCache(q, kept.index, 0L)
                        log("再生できない曲をキューから除去して次へ")
                        player.prepare()
                        if (player.playWhenReady) player.play()
                    } else {
                        player.pause()
                        log("連続で再生エラーが続いたため停止しました")
                    }
                }.onFailure { e ->
                    // 最終手段: 落ちずに停止し、保存済みキューから現在の失敗曲を外す（次回起動で再び再生しない）
                    log("再生エラー処理に失敗 ${e.message}")
                    runCatching { player.pause(); player.stop() }
                    runCatching {
                        val saved = prefs.getString("queue", "").orEmpty().split(",").map(String::trim).filter(String::isNotEmpty)
                        val failedId = runCatching { player.getMediaItemAt(player.currentMediaItemIndex).mediaId }.getOrNull()
                            ?: saved.getOrNull(prefs.getInt("index", 0))
                        if (failedId != null && failedId in saved) {
                            val kept = Logic.withoutFailed(saved, prefs.getInt("index", 0), saved.indexOf(failedId))
                            if (kept == null) { prefs.edit().remove("queue").remove("index").remove("pos").apply(); resetQueueCache() }
                            else {
                                val q = kept.ids.joinToString(",")
                                prefs.edit().putString("queue", q).putInt("index", kept.index).putLong("pos", 0).apply()
                                syncQueueCache(q, kept.index, 0L)
                            }
                        }
                    }
                }
            }
        })
        player.repeatMode = prefs.getInt("repeat", Player.REPEAT_MODE_OFF)
        player.shuffleModeEnabled = prefs.getBoolean("shuffle", false)
    }

    override fun onCreate() {
        super.onCreate()
        running = true
        stoppingFlag = false
        suppressedFlag = false
        activeInstance = java.lang.ref.WeakReference(this)
        am = getSystemService(AudioManager::class.java)
        setMediaNotificationProvider(notification)
        buildPlayer()
        session = MediaSession.Builder(this, player)
            .setCustomLayout(PlaybackNotification.buttons(player))
            .setSessionActivity(android.app.PendingIntent.getActivity(this, 0,
                Intent(this, MainActivity::class.java).putExtra("player", true)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT))
            .setCallback(object : MediaSession.Callback {
            override fun onConnect(s: MediaSession, c: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
                val b = MediaSession.ConnectionResult.AcceptedResultBuilder(s)
                val cmds = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                    .add(SessionCommand(PlaybackNotification.STOP, Bundle.EMPTY))
                if (c.packageName == packageName) cmds
                    .add(SessionCommand("sleep", Bundle.EMPTY)).add(SessionCommand("next", Bundle.EMPTY)).add(SessionCommand("ready", Bundle.EMPTY))
                    .add(SessionCommand(PlaybackNotification.SHUFFLE, Bundle.EMPTY)).add(SessionCommand(PlaybackNotification.REPEAT, Bundle.EMPTY))
                b.setAvailableSessionCommands(cmds.build())
                return b.build()
            }
            override fun onCustomCommand(s: MediaSession, c: MediaSession.ControllerInfo, cmd: SessionCommand, args: Bundle) =
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS)).also {
                    if (cmd.customAction == PlaybackNotification.STOP) { stopCompletely(); return@also }
                    if (cmd.customAction in setOf(PlaybackNotification.SHUFFLE, PlaybackNotification.REPEAT, "ready", "next")) resumeFromStop()
                    if (toggle(cmd.customAction)) return@also
                    if (cmd.customAction == "ready") { prepareExternal(); return@also }
                    if (cmd.customAction == "next") { insertNext(args.getStringArrayList("ids").orEmpty()); return@also }
                    val min = args.getInt("min")
                    sleepAt = if (min > 0) SystemClock.elapsedRealtime() + min * 60_000L else 0
                    prefs.edit().remove("slept").putLong("sleepStart", System.currentTimeMillis()).putLong("sleepWall", if (min > 0) System.currentTimeMillis() + min * 60_000L else 0).apply()
                    fade = 1f; player.volume = Logic.effectiveGain(1f, fade, gain)
                }
            override fun onPlaybackResumption(s: MediaSession, c: MediaSession.ControllerInfo):
                    com.google.common.util.concurrent.ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                val future = com.google.common.util.concurrent.SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
                Thread {
                    runCatching {
                        // 壊れた曲が残っているキューを再開すると同じ場所で落ちるため、先に弾く
                        val savedIds = prefs.getString("queue", "").orEmpty().split(",").map(String::trim).filter(String::isNotEmpty)
                        val validIds = AudioFiles.playableIds(this@PlaybackService, savedIds)
                        if (validIds.size != savedIds.size) {
                            val kept = Logic.resumeState(validIds.joinToString(","), prefs.getInt("index", 0), prefs.getLong("pos", 0))
                            if (kept == null) { prefs.edit().remove("queue").remove("index").remove("pos").apply(); resetQueueCache() }
                            else {
                                val q = kept.ids.joinToString(",")
                                prefs.edit().putString("queue", q).putInt("index", kept.index).putLong("pos", kept.positionMs).apply()
                                syncQueueCache(q, kept.index, kept.positionMs)
                            }
                        }
                        val resume = Logic.resumeState(prefs.getString("queue", ""), prefs.getInt("index", 0), prefs.getLong("pos", 0))
                        if (resume == null) {
                            future.setException(IllegalStateException("再開できるキューがない"))
                            return@runCatching
                        }
                        val current = resume.ids[resume.index]
                        val need = if (Build.VERSION.SDK_INT >= 33 && current.startsWith("v")) android.Manifest.permission.READ_MEDIA_VIDEO
                            else Logic.audioReadPermissionName(Build.VERSION.SDK_INT)
                        val persisted = contentResolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri.toString() }.toSet()
                        if (!Logic.canRead(current, checkSelfPermission(need) == android.content.pm.PackageManager.PERMISSION_GRANTED, persisted)) {
                            future.setException(SecurityException("音声ファイルの読み取り権限がありません"))
                            return@runCatching
                        }
                        handler.post {
                            if (!running) future.setException(IllegalStateException("サービス終了済み"))
                            else future.set(MediaSession.MediaItemsWithStartPosition(resume.ids.map { named(it) }, resume.index, resume.positionMs))
                        }
                    }.onFailure { future.setException(it) }
                }.start()
                return future
            }
            override fun onAddMediaItems(s: MediaSession, c: MediaSession.ControllerInfo, items: MutableList<MediaItem>) =
                Futures.immediateFuture(items.map { item ->
                    if (!item.mediaMetadata.title.isNullOrEmpty() && item.localConfiguration != null) item
                    else namedFast(item.mediaId, item.mediaMetadata)
                }.toMutableList())
        }).build()
        am.registerAudioDeviceCallback(devices, handler)
        runCatching { eq = android.media.audiofx.Equalizer(0, player.audioSessionId) }
        prefs.registerOnSharedPreferenceChangeListener(changed); dsp()
        val left = prefs.getLong("sleepWall", 0) - System.currentTimeMillis()
        if (left > 0) sleepAt = SystemClock.elapsedRealtime() + left
        handler.post(tick)
        prepareExternal()
        // アプリ内部のUSB許可コールバックは RECEIVER_NOT_EXPORTED で外部なりすましを防ぐ
        androidx.core.content.ContextCompat.registerReceiver(this, usb,
            android.content.IntentFilter("app.auralis.USB"),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        // 保護システムブロードキャストは内部ブロードキャストと分離して登録（API 33+ では RECEIVER_NOT_EXPORTED で受信可能）
        val usbSysFilter = android.content.IntentFilter().apply {
            addAction(android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(android.hardware.usb.UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        androidx.core.content.ContextCompat.registerReceiver(this, usbSys, usbSysFilter,
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        androidx.core.content.ContextCompat.registerReceiver(this, noisy, android.content.IntentFilter(android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        androidx.core.content.ContextCompat.registerReceiver(this, dateChanged, android.content.IntentFilter(Intent.ACTION_DATE_CHANGED),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        prefs.edit().putString("shizuku", "未接続").apply()
        rikka.shizuku.Shizuku.addBinderReceivedListenerSticky(alive); rikka.shizuku.Shizuku.addBinderDeadListener(dead)
    }

    /** 現在の曲の直後に挿入。シャッフル中も挿入曲が次になるよう再生順を組み直す */
    private fun insertNext(ids: List<String>) {
        if (ids.isEmpty()) return
        val t = player.currentTimeline
        val order = ArrayList<Int>()
        var i = t.getFirstWindowIndex(true)
        while (i != C.INDEX_UNSET) { order.add(i); i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, true) }
        val current = player.currentMediaItemIndex
        val empty = player.mediaItemCount == 0
        player.addMediaItems(if (empty) 0 else current + 1, ids.map { named(it) })
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(current + 1, 0)
        if (empty) player.prepare()
        else if (player.shuffleModeEnabled) player.setShuffleOrder(androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder(
            LibraryOps.shuffleAfterInsert(order.toIntArray(), current, ids.size), System.nanoTime()))
    }

    private val names = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val namesLoading = java.util.concurrent.atomic.AtomicBoolean(false)
    private val played = HashSet<Int>()
    private fun prefetchNames(video: Boolean) {
        if (!namesLoading.compareAndSet(false, true)) return
        Thread {
            try {
                runCatching {
                    contentResolver.query(
                        if (video) android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI else android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        arrayOf("_id", "_display_name"), null, null, null
                    )?.use {
                        while (it.moveToNext()) {
                            val nid = it.getString(0)
                            if (nid != null) names[(if (video) "v" else "") + nid] = it.getString(1) ?: ""
                        }
                    }
                }
            } finally {
                namesLoading.set(false)
            }
        }.start()
    }
    /** メインスレッドをMediaStore全件クエリで止めずに即座にMediaItemを返す */
    private fun namedFast(id: String, fallback: androidx.media3.common.MediaMetadata? = null): MediaItem {
        val item = mediaItem(id)
        val cached = names[id]
        if (cached != null) {
            return if (cached.isEmpty()) item else item.buildUpon().setMediaMetadata(androidx.media3.common.MediaMetadata.Builder().setTitle(cached).build()).build()
        }
        if (id.startsWith("file:")) {
            val seg = item.localConfiguration?.uri?.lastPathSegment.orEmpty()
            if (seg.isNotEmpty()) {
                names[id] = seg
                return item.buildUpon().setMediaMetadata(androidx.media3.common.MediaMetadata.Builder().setTitle(seg).build()).build()
            }
        } else if (!id.startsWith("content:")) {
            prefetchNames(id.startsWith("v"))
        }
        return if (fallback != null && !fallback.title.isNullOrEmpty()) item.buildUpon().setMediaMetadata(fallback).build() else item
    }
    /** 通知にはファイル名を出す */
    private fun named(id: String): MediaItem {
        val item = mediaItem(id)
        if (!names.containsKey(id)) runCatching {
            val uri = item.localConfiguration!!.uri
            if (id.startsWith("file:")) names[id] = uri.lastPathSegment!!
            else if (id.startsWith("content:")) contentResolver.query(uri, arrayOf("_display_name"), null, null, null)?.use { if (it.moveToFirst()) names[id] = it.getString(0) ?: "" }
            else { // まとめて読み、曲ごとの問い合わせを避ける
                val video = id.startsWith("v")
                contentResolver.query(if (video) android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI else android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    arrayOf("_id", "_display_name"), null, null, null)?.use { while (it.moveToNext()) { val nid = it.getString(0); if (nid != null) names[(if (video) "v" else "") + nid] = it.getString(1) ?: "" } }
            }
        }
        val name = names[id]
        return if (name.isNullOrEmpty()) item else item.buildUpon().setMediaMetadata(androidx.media3.common.MediaMetadata.Builder().setTitle(name).build()).build()
    }

    /** 全曲リピート+シャッフル: 全曲を聴いたら次の周の順番を作り直す */
    private fun reshuffleAtEnd() {
        val current = player.currentMediaItemIndex
        played.add(current)
        val n = player.mediaItemCount
        if (!player.shuffleModeEnabled || player.repeatMode != Player.REPEAT_MODE_ALL || n < 3 || played.size < n) return
        val t = player.currentTimeline
        val order = ArrayList<Int>()
        var i = t.getFirstWindowIndex(true)
        while (i != C.INDEX_UNSET) { order.add(i); i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, true) }
        val at = order.indexOf(current)
        val rest = order.drop(at + 1) + order.take(at)
        player.setShuffleOrder(androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder(
            (listOf(current) + Logic.nextCycle(rest, System.nanoTime())).toIntArray(), System.nanoTime()))
        played.clear(); played.add(current)
    }

    /** 起動直後にイヤホンのPLAYを受けられるようにする(再生はしない) */
    private fun prepareExternal() {
        if (player.mediaItemCount > 0) {
            playSilentTrack()
            return
        }
        val targetPlayer = player
        val histIds = prefs.getString("history", "").orEmpty().split(",").map(String::trim).filter(String::isNotEmpty)
        Thread {
            // 履歴に壊れた曲が残っていると起動直後に落ちるため、検証してから使う
            var ids = AudioFiles.playableIds(this@PlaybackService, histIds)
            if (ids.isEmpty()) ids = runCatching {
                contentResolver.query(android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, arrayOf("_id"), "is_music != 0", null, "title")
                    ?.use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }.orEmpty()
            }.getOrDefault(emptyList())
            handler.post {
                if (!running || player !== targetPlayer) return@post
                if (targetPlayer.mediaItemCount == 0) {
                    if (ids.isEmpty()) return@post
                    targetPlayer.setMediaItems(ids.map { named(it) }); targetPlayer.prepare()
                }
                playSilentTrack()
            }
        }.start()
    }
    private fun playSilentTrack() {
        if (playingHint || am.isMusicActive) return
        // Androidは最後に音を出したアプリへメディアキーを送る。無音を0.5秒だけ出す
        runCatching {
            silentTrack?.let { runCatching { it.release() } }; silentTrack = null
            val silence = ShortArray(24000)
            val track = AudioTrack.Builder()
                .setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(48000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(silence.size * 2).build()
            silentTrack = track
            track.write(silence, 0, silence.size); track.play()
            handler.postDelayed({
                if (silentTrack === track) {
                    runCatching { track.release() }
                    silentTrack = null
                }
            }, 600)
        }.onFailure { log("メディアキー登録に失敗 $it") }
    }

    /** 通知の「×」ボタン等から再生停止・通知消去・サービス終了まで完全停止する */
    private fun stopCompletely() {
        stopping = true
        stoppingFlag = true
        notification.suppressed = true
        suppressedFlag = true
        handler.removeCallbacks(pendingDismissRepost)
        playingHint = false
        log("完全停止ボタン押下", important = true)
        save()
        gate.onUserRequest()
        player.playWhenReady = false
        player.pause()
        player.stop()
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(android.app.NotificationManager::class.java).cancel(PlaybackNotification.ID)
        stopSelf()
    }

    private var lastDismissRepostMs = 0L
    private val pendingDismissRepost = Runnable { performDismissRepost() }

    /** onDestroy() 前に再度再生/操作された際に通知抑制フラグを確実に復帰させる */
    private fun resumeFromStop() {
        stopping = false
        stoppingFlag = false
        notification.suppressed = false
        suppressedFlag = false
        handler.removeCallbacks(pendingDismissRepost)
        lastDismissRepostMs = 0L
    }

    /** 通知スワイプ消去後、150〜300ms 遅延で 1 回だけ再表示する（連打ループ抑止・一時停止中も維持） */
    private fun scheduleDismissRepost() {
        if (!running || !::player.isInitialized || !::session.isInitialized) return
        val now = SystemClock.elapsedRealtime()
        val playing = Logic.notifPlaying(player.playWhenReady, player.playbackState, Player.STATE_ENDED)
        if (!Logic.shouldRepostDismissedNotification(
                stopping = stopping,
                suppressed = notification.suppressed,
                playing = playing,
                hasMedia = player.mediaItemCount > 0,
                nowMs = now,
                lastRepostMs = lastDismissRepostMs
            )
        ) {
            return
        }
        handler.removeCallbacks(pendingDismissRepost)
        handler.postDelayed(pendingDismissRepost, Logic.DISMISS_REPOST_DELAY_MS)
    }

    private fun performDismissRepost() {
        if (!running || stopping || notification.suppressed || !::session.isInitialized || !::player.isInitialized) return
        if (player.mediaItemCount == 0) return
        val nm = getSystemService(android.app.NotificationManager::class.java)
        // 1回だけ存在確認し、既に再表示済みなら無駄な cancel/startForeground 連打を避ける
        if (runCatching { nm.activeNotifications.any { it.id == PlaybackNotification.ID } }.getOrDefault(false)) return
        val n = notification.buildCurrent(session) ?: return
        log("通知スワイプ消去を検知→再表示")
        runCatching { nm.cancel(PlaybackNotification.ID) }
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(PlaybackNotification.ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(PlaybackNotification.ID, n)
            }
        }.isSuccess
        val notified = if (!started) {
            // 一時停止中のBG等で startForeground が制限された場合は通知のみ1回再投稿して落ちないようにする
            runCatching { nm.notify(PlaybackNotification.ID, n) }.isSuccess
        } else {
            false
        }
        if (started || notified) lastDismissRepostMs = SystemClock.elapsedRealtime()
    }

    /** getForegroundService 経由の起動（Android 14+ の5秒制約）を満たす */
    private fun satisfyForegroundContract(keepForeground: Boolean) {
        if (!::session.isInitialized) return
        val n = notification.buildCurrent(session) ?: return
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                startForeground(PlaybackNotification.ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(PlaybackNotification.ID, n)
            }
            if (!keepForeground) {
                stopForeground(STOP_FOREGROUND_DETACH)
            }
        }
    }

    /** 通知のランダム/リピート。順番はアプリ内と同じ OFF→1曲→全曲 */
    private fun toggle(action: String?): Boolean {
        when (action) {
            PlaybackNotification.SHUFFLE -> player.shuffleModeEnabled = !player.shuffleModeEnabled
            PlaybackNotification.REPEAT -> player.repeatMode = (player.repeatMode + 1) % 3
            else -> return false
        }
        if (::session.isInitialized) notification.refresh(immediate = true)
        return true
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            PlaybackNotification.STOP -> {
                stopCompletely()
                return START_NOT_STICKY
            }
            PlaybackNotification.DISMISSED -> {
                scheduleDismissRepost()
                return if (stopping || notification.suppressed) START_NOT_STICKY else START_STICKY
            }
            PlaybackNotification.PLAY_PAUSE -> {
                resumeFromStop()
                gate.onUserRequest()
                player.toggle()
                satisfyForegroundContract(keepForeground = player.playWhenReady && player.mediaItemCount > 0)
                return START_STICKY
            }
            PlaybackNotification.NEXT -> {
                resumeFromStop()
                gate.onUserRequest()
                player.seekToNext()
                satisfyForegroundContract(keepForeground = player.playWhenReady && player.mediaItemCount > 0)
                return START_STICKY
            }
            PlaybackNotification.PREV -> {
                resumeFromStop()
                gate.onUserRequest()
                player.seekToPrevious()
                satisfyForegroundContract(keepForeground = player.playWhenReady && player.mediaItemCount > 0)
                return START_STICKY
            }
        }
        if (intent?.action != null) resumeFromStop()
        if (toggle(intent?.action)) return START_STICKY
        if (intent?.action == PlaybackNotification.SEEK) {
            if (player.duration > 0) player.seekTo(player.duration * intent.getIntExtra("at", 0) / 1000)
            if (::session.isInitialized) notification.refresh(immediate = true)
            return START_STICKY
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onGetSession(c: MediaSession.ControllerInfo) = session

    // スワイプで消されても再生中なら継続
    override fun onTaskRemoved(rootIntent: Intent?) { if (!player.playWhenReady) stopSelf() }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // UI用アートワークキャッシュのみ退避し、再生処理は維持する
        ArtworkRepository.trimMemory(level)
        DsdSource.evictPcm32CacheOnTrim(applicationContext, level)
        if (Logic.artworkTrimAction(level) >= 2) {
            prefetchSuppressUntilMs = SystemClock.elapsedRealtime() + Logic.PREFETCH_LOW_MEM_COOLDOWN_MS
        }
    }

    override fun onDestroy() {
        running = false
        stoppingFlag = false
        suppressedFlag = false
        activeInstance = null
        prefetchExecutor.shutdownNow()
        if (synchronized(logBuf) { logLoaded }) flushLog.run()
        save(); handler.removeCallbacksAndMessages(null); am.unregisterAudioDeviceCallback(devices)
        silentTrack?.let { runCatching { it.release() } }; silentTrack = null
        runCatching { unregisterReceiver(usb) }; runCatching { unregisterReceiver(usbSys) }
        runCatching { unregisterReceiver(noisy) }; runCatching { unregisterReceiver(dateChanged) }
        rikka.shizuku.Shizuku.removeBinderReceivedListener(alive); rikka.shizuku.Shizuku.removeBinderDeadListener(dead)
        eq?.release(); prefs.unregisterOnSharedPreferenceChangeListener(changed); session.release(); player.release(); super.onDestroy()
    }
}
