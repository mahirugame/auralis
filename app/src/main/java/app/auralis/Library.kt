@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.auralis

import android.app.admin.*
import android.content.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import android.media.AudioManager
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import rikka.shizuku.Shizuku
import kotlinx.coroutines.*


@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Library(vm: MainViewModel, shown: List<Song>, search: (String) -> Unit, toggleTheme: () -> Unit) {
    val ctx = LocalContext.current
    val p = remember { ctx.getSharedPreferences("state", Context.MODE_PRIVATE) }
    var tab by vm::tab
    var menu by remember { mutableStateOf<Song?>(null) }
    var version by remember { mutableIntStateOf(0) }
    fun ids(k: String) = p.getString(k, "").orEmpty().split(",").filter { it.isNotEmpty() }
    fun put(k: String, v: List<String>) { p.edit().putString(k, v.joinToString(",")).apply(); version++ }
    val byId = remember(vm.songs) { vm.songs.associateBy { it.id } }
    fun pick(k: String) = ids(k).mapNotNull { byId[it] }

    var adding by remember { mutableStateOf<List<String>?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf("") }
    val holder = rememberSaveableStateHolder()
    // 横移動（タブスワイプ／チップ切替）は Widgets.tabSwipe が指に追従して動かす。
    // ここで画面全体をフェード／スライドさせると、横移動のあとに「再ロードされた」ような
    // アニメーションに見えるため、タブ切替に合わせた画面全体のアニメーションは行わない。
    Column {
        holder.SaveableStateProvider(tab) {
            @Suppress("UNUSED_VARIABLE") val refresh = version
            when (tab) {
                "アルバム", "アーティスト" -> GroupList(shown, tab == "アルバム") { n ->
                    search(""); tab = (if (tab == "アルバム") "al=" else "ar=") + n
                }
                "フォルダ" -> FolderList(shown) { tab = "dir=" + it }
                "ブラウズ" -> BrowseScreen(vm)
                "リスト" -> Column {
                    val csvExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
                        if (uri != null) note = runCatching {
                            val lists = linkedMapOf<String, List<String>>()
                            for (k in p.all.keys.filter { it.startsWith("pl:") }.sorted()) {
                                val n = LibraryOps.displayName(k)
                                lists[n] = LibraryOps.add(lists[n].orEmpty(), LibraryOps.parse(p.getString(k, "")))
                            }
                            val byId = vm.songs.associateBy { it.id }
                            ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(ListCsv.exportText(lists) { id -> byId[id] }.toByteArray(Charsets.UTF_8)) }
                            "マイリストをCSVで書き出しました（${lists.size}件 / ${lists.values.sumOf { it.size }}曲）"
                        }.getOrElse { "CSV書き出し失敗: ${it.message}" }
                    }
                    val csvImport = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                        if (uri != null) note = runCatching {
                            val text = ctx.contentResolver.openInputStream(uri)!!.bufferedReader(Charsets.UTF_8).use { it.readText() }
                            val known = vm.songs.mapTo(HashSet()) { it.id }
                            val existing = p.all.keys.filter { it.startsWith("pl:") }.associateWith { LibraryOps.parse(p.getString(it, "")) }
                                .mapKeys { LibraryOps.displayName(it.key) }
                            val r = ListCsv.importInto(existing, text) { it in known }
                            val e = p.edit()
                            // pl:付きで残っていた旧キーと同じ表示名のリストは、正規キーへ統合してから旧キーを消す（曲は失わない）
                            val oldKeys = p.all.keys.filter { it.startsWith("pl:") }
                            for (k in Logic.cleanPlaylistKeys(oldKeys, r.lists.keys)) e.remove(k)
                            for ((name, ids) in r.lists) e.putString(LibraryOps.keyFor(name), ids.joinToString(","))
                            e.apply(); version++
                            val createdText = if (r.created.isEmpty()) "なし" else r.created.joinToString("、")
                            "CSVを取り込みました: 取り込み ${r.importedRows}行（新規リスト ${r.created.size}件[${createdText}]に${r.addedToNew}曲 / 既存リストへ${r.addedToExisting}曲追加しました）" +
                                if (r.skippedRows > 0) "。飛ばした行 ${r.skippedRows}件（曲が見つからない等）" else ""
                        }.getOrElse { "CSV取り込み失敗: ${it.message}" }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        IconLabelButton({ csvExport.launch("auralis-my-lists.csv") }, IconSave, "マイリストをCSVに書き出し")
                        IconLabelButton({ csvImport.launch(arrayOf("text/csv", "text/*", "*/*")) }, IconRefresh, "マイリストをCSVから取り込み")
                    }
                    if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall)
                    val playlistKeys = remember(version) { p.all.keys.filter { it.startsWith("pl:") }.sorted() }
                    LazyColumn(Modifier.weight(1f)) {
                        items(playlistKeys) { k ->
                            ListItem({ Text(LibraryOps.displayName(k)) }, Modifier.combinedClickable(
                                onLongClick = { deleting = k }) { tab = k },
                                supportingContent = { Glyph(IconDelete, "長押しで削除") })
                        }
                    }
                }
                "就寝" -> Night(vm)
                "設定" -> Settings(p, toggleTheme, vm)
                else -> {
                    val list = when {
                        tab == "曲" -> shown
                        tab == "ロスレス" -> shown.filter { vm.formats[it.id]?.lossless == true }
                        tab == "ハイレゾ" -> shown.filter { vm.formats[it.id]?.hiRes == true }
                        tab == "お気に入り" -> pick("fav")
                        tab == "履歴" -> pick("history")
                        tab == "キュー" -> vm.player?.let { pl -> (0 until pl.mediaItemCount).map { pl.getMediaItemAt(it).let { m -> byId[m.mediaId] ?: Song(m.mediaId, m.mediaMetadata.title?.toString() ?: "不明", "") } } }.orEmpty()
                        tab.startsWith("dir=") -> vm.songs.filter { it.folder == tab.drop(4) }
                        tab.startsWith("al=") -> vm.songs.filter { it.album == tab.drop(3) }
                        tab.startsWith("ar=") -> vm.songs.filter { it.artist == tab.drop(3) }
                        else -> pick(tab)
                    }
                    val keys = remember(list) {
                        val seen = HashMap<String, Int>()
                        list.map { "${it.id}#${seen.merge(it.id, 1, Int::plus)}" }
                    }
                    fun flip(id: String) { vm.selected = if (id in vm.selected) vm.selected - id else vm.selected + id }
                    Column {
                        if (tab.startsWith("al=") || tab.startsWith("ar=")) GroupHeader(vm, tab.drop(3), list)
                        if (tab.startsWith("dir=")) GroupHeader(vm, Logic.folderLabel(tab.drop(4)), list)
                        if ((tab == "ロスレス" || tab == "ハイレゾ") && vm.scanning.isNotEmpty()) Text(vm.scanning)
                        val listState = rememberLazyListState()
                        val indexed = list.size > 20 && (tab == "曲" || tab == "ロスレス" || tab == "ハイレゾ" || tab.startsWith("al=") || tab.startsWith("ar="))
                        val titles = remember(list, indexed) { if (indexed) list.map { it.title } else emptyList() }
                        Row(Modifier.weight(1f)) {
                        LazyColumn(Modifier.weight(1f), state = listState) {
                            itemsIndexed(list, key = { i, _ -> keys[i] }) { i, s ->
                                val picked = s.id in vm.selected
                                ListItem({ Text(s.title, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) }, Modifier.combinedClickable(onLongClick = { flip(s.id) }) {
                                    if (vm.selected.isEmpty()) vm.play(list, i) else flip(s.id) },
                                    supportingContent = { Row { QualityBadge(vm.formats[s.id]); Text(s.artist, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) } },
                                    leadingContent = { ArtworkImage(s.id, s.stamp, 56.dp, thumbnail = true) },
                                    trailingContent = { Column(Modifier.padding(end = 4.dp), horizontalAlignment = androidx.compose.ui.Alignment.End) {
                                        Text(s.ext, style = MaterialTheme.typography.labelSmall)
                                        if (tab == "キュー") IconButton({ vm.player?.removeMediaItem(i); version++ }, Modifier.size(48.dp)) { Glyph(IconDelete, "削除", size = 28.dp) }
                                        if (vm.selected.isEmpty()) { val moreSource = rememberPressSource(); IconButton({ menu = s }, Modifier.size(48.dp).pressScale(moreSource), interactionSource = moreSource) { Glyph(IconMoreVert, "メニュー", size = 28.dp) } }
                                        else Checkbox(picked, { flip(s.id) })
                                    } },
                                    colors = ListItemDefaults.colors(containerColor =
                                        if (picked) MaterialTheme.colorScheme.secondaryContainer
                                        else if (s.id == vm.playingId) MaterialTheme.colorScheme.primaryContainer
                                        else MaterialTheme.colorScheme.surfaceContainerLow))
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                        if (indexed) IndexBar(titles, listState)
                        }
                        if (vm.selected.isNotEmpty()) SelectionBar(vm, list, p, { adding = it }) { version++ }
                    }
                }
            }
        }
    }
    deleting?.let { k ->
        AlertDialog({ deleting = null }, title = { Text("「${LibraryOps.displayName(k)}」を削除しますか") },
            confirmButton = { IconLabelButton({ p.edit().remove(k).apply(); version++; deleting = null }, IconDelete, "削除") },
            dismissButton = { IconLabelButton({ deleting = null }, IconClose, "やめる") })
    }
    adding?.let { ids -> PlaylistPicker(ids, p) { adding = null; version++; vm.selected = emptySet() } }
    menu?.let { s ->
        AlertDialog({ menu = null }, confirmButton = { IconLabelButton({ menu = null }, IconClose, "閉じる") },
            title = { Text(s.title) }, text = {
                Column {
                    val fav = s.id in ids("fav")
                    IconLabelButton({ put("fav", if (fav) ids("fav") - s.id else ids("fav") + s.id); menu = null }, if (fav) IconStar else IconStarBorder, if (fav) "お気に入り解除" else "お気に入り")
                    IconLabelButton({ vm.player?.addMediaItem(mediaItem(s.id)); toast(ctx, "キューに追加しました"); menu = null }, IconQueue, "キューに追加")
                    if (tab.startsWith("pl:")) Row {
                        fun move(step: Int) {
                            val now = ids(tab).toMutableList(); val i = now.indexOf(s.id); val j = i + step
                            if (i >= 0 && j in now.indices) { now[i] = now[j]; now[j] = s.id; put(tab, now) }
                        }
                        IconLabelButton({ move(-1) }, IconArrowUp, "上へ")
                        IconLabelButton({ move(1) }, IconArrowDown, "下へ")
                    }
                    if (tab.startsWith("pl:")) IconLabelButton({ put(tab, ids(tab) - s.id); menu = null }, IconDelete, "リストから外す")
                    IconLabelButton({ vm.play(listOf(s), 0); menu = null }, IconPlay, "今すぐ再生")
                    IconLabelButton({ vm.playNext(listOf(s.id)); toast(ctx, "次に再生します"); menu = null; version++ }, IconNext, "次に再生")
                    IconLabelButton({ adding = listOf(s.id); menu = null }, IconPlaylistAdd, "プレイリストに追加")
                }
            })
    }
}

@Composable
private fun Settings(p: SharedPreferences, toggleTheme: () -> Unit, vm: MainViewModel) {
    val ctx = LocalContext.current
    var n by remember { mutableIntStateOf(0) }
    fun flip(k: String) { p.edit().putBoolean(k, !p.getBoolean(k, false)).apply(); n++ }
    val scroll = rememberScrollState()
    run {
        Column(Modifier.verticalScroll(scroll)) {
            @Suppress("UNUSED_VARIABLE") val redraw = n
            Text("Auralis ${ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName}", color = StatusColors.info)
            var diag by remember { mutableStateOf("") }
            var note by remember { mutableStateOf("") }
            var usbConfirm by remember { mutableStateOf(false) }
            val scope = rememberCoroutineScope()
            Group("安全と検証状況") { SafetyPanel() }
            Group("ご意見・不具合報告") { FeedbackPanel() }
            Group("更新") { UpdatePanel() }
            Group("表示・テーマ") {
            n.toString() // 切替で描き直す
            IconLabelButton({ toggleTheme(); n++ }, IconAlbum, "テーマ切替:" + listOf("スマホに合わせる", "ライト", "ダーク")[p.getInt("themeMode", if (p.getBoolean("light", false)) 1 else 0)])
            IconLabelButton({ p.edit().putBoolean("notifDetail", !p.getBoolean("notifDetail", true)).apply(); n++ }, IconMusicNote, "通知:" + if (p.getBoolean("notifDetail", true)) "くわしい表示" else "標準")
            var zoom by remember { mutableFloatStateOf(p.getInt("uiScale", 0).toFloat()) }
            Text("表示サイズ: " + if (zoom == 0f) "自動" else "${zoom.toInt()}%（100%が最大）")
            Slider(if (zoom == 0f) 85f else zoom, { zoom = it }, valueRange = 60f..100f,
                onValueChangeFinished = { p.edit().putInt("uiScale", zoom.toInt()).apply(); (ctx as? android.app.Activity)?.recreate() })
            IconLabelButton({ p.edit().remove("uiScale").apply(); (ctx as? android.app.Activity)?.recreate() }, IconRefresh, "自動に戻す")
            }
            Group("音質・EQ") {
            Caution("EQで持ち上げると音が割れたり大きくなったりします。音量を下げてから調整してください")
            n.toString() // 切替で描き直す
            IconLabelButton({ vm.showEq = true }, IconEq, "イコライザー画面を開く")
            IconLabelButton({ flip("eqOn") }, IconEq, "EQ:" + if (p.getBoolean("eqOn", false)) "オン" else "バイパス", tint = if (p.getBoolean("eqOn", false)) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            IconLabelButton({ flip("rg") }, IconVolume, "ReplayGain:" + if (p.getBoolean("rg", false)) "オン" else "オフ", tint = if (p.getBoolean("rg", false)) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            repeat(5) { i ->
                var v by remember(n) { mutableFloatStateOf(p.getInt("eq$i", 0).toFloat()) }
                Text("EQ帯域${i + 1}: ${v.toInt()} dB")
                Slider(v, { v = it; p.edit().putInt("eq$i", it.toInt()).apply() }, valueRange = -10f..10f)
            }
            IconLabelButton({ flip("peqOn") }, IconEq, "パラメトリックEQ:" + if (p.getBoolean("peqOn", false)) "オン" else "バイパス", tint = if (p.getBoolean("peqOn", false)) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            Text("ON/OFFと値の変更は再生の再開始後に反映（16bit処理）")
            repeat(3) { i ->
                listOf(Triple("pf", "周波数Hz", 20f..16000f), Triple("pg", "ゲインdB", -12f..12f), Triple("pq", "Q×10", 3f..100f)).forEach { (k, label, r) ->
                    var v by remember(n) { mutableFloatStateOf(p.getFloat("$k$i", ParametricEq.default(k, i))) }
                    Text("バンド${i + 1} $label: ${v.toInt()}")
                    Slider(v, { v = it; p.edit().putFloat("$k$i", it).apply() }, valueRange = r)
                }
            }
            vm.player?.let { pl ->
                pl.currentTracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_AUDIO }.forEachIndexed { i, g ->
                    IconLabelButton({ pl.trackSelectionParameters = pl.trackSelectionParameters.buildUpon()
                            .setOverrideForType(androidx.media3.common.TrackSelectionOverride(g.mediaTrackGroup, 0)).build()
                        n++ }, IconMusicNote, "音声トラック${i + 1} ${g.getTrackFormat(0).language ?: ""}" + if (g.isSelected) " 選択中" else "")
                }
            }
            IconLabelButton({ ctx.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS).forEach { d ->
                    p.edit().putString("prof:${d.productName}:${d.type}",
                        (listOf(p.getBoolean("eqOn", false).toString()) + (0..4).map { p.getInt("eq$it", 0).toString() } + p.getBoolean("peqOn", false).toString() +
                        (0..2).flatMap { b -> listOf("pf", "pg", "pq").map { p.getFloat("$it$b", ParametricEq.default(it, b)).toString() } }).joinToString(",")).apply()
                } }, IconSave, "接続中の機器に設定を保存")
            }
            Group("出力・USB・DSD") {
            Caution("DAC direct出力は不安定です。音が途切れる・音が出ない・初回再生で失敗する・DACによっては動作しない場合があります。大音量ノイズの報告があるため、DACの音量は最小にしてから接続してください")
            n.toString() // 切替で描き直す
            Text(if (p.getBoolean("usb", false)) "DAC direct出力: 許可中（独自ドライバ経由。不安定な場合があります）" else "DAC direct出力: オフ（Android標準のUSBオーディオで再生します）", color = if (p.getBoolean("usb", false)) StatusColors.warning else StatusColors.info)
            IconLabelButton({ if (p.getBoolean("usb", false)) flip("usb") else usbConfirm = true }, IconVolume, "DAC direct出力を許可:" + if (p.getBoolean("usb", false)) "オン" else "オフ", tint = if (p.getBoolean("usb", false)) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            if (usbConfirm) AlertDialog({ usbConfirm = false },
                title = { Text("DAC direct出力を許可しますか") },
                text = { Text("DAC direct出力（libusb経由の独自ドライバ）は不安定です。音が途切れる、音が出ない、初回再生で失敗する、DACによっては動作しない場合があります。大音量ノイズの報告があるため、DACの音量を最小にしてから使用してください。EQは効きません。") },
                confirmButton = { IconLabelButton({ p.edit().putBoolean("usb", true).apply(); n++; usbConfirm = false; Usb.request(ctx) }, IconCheck, "承知して有効化") },
                dismissButton = { IconLabelButton({ usbConfirm = false }, IconClose, "やめる") })
            Text("実機未検証の機能。EQは効きません。DSD(DoP/ネイティブ)は音量を下げられないので、DAC側の音量を最小にしてから使用。切替後はアプリを再起動", color = StatusColors.warning)
            IconLabelButton({ Usb.request(ctx) }, IconOpen, "USB DACの使用を許可")
            var capNow by remember(n) { mutableIntStateOf(p.getInt("cap", 100).coerceIn(0, 100)) }
            var db by remember(n) { mutableFloatStateOf(Logic.clampUsbDb(p.getInt("usbDb", -30), capNow).toFloat()) }
            DisposableEffect(p) {
                val l = android.content.SharedPreferences.OnSharedPreferenceChangeListener { sp, k ->
                    if (k == null || k == "cap" || k == "usbDb") {
                        val c = sp.getInt("cap", 100).coerceIn(0, 100)
                        capNow = c
                        db = Logic.clampUsbDb(sp.getInt("usbDb", -30), c).toFloat()
                    }
                }
                p.registerOnSharedPreferenceChangeListener(l)
                onDispose { p.unregisterOnSharedPreferenceChangeListener(l) }
            }
            val dbCap = Logic.usbDbCap(capNow)
            Text("USB PCM音量: ${db.toInt()} dB（上限 ${dbCap} dB / 音量上限 ${capNow}%・-60で出力停止）")
            Slider(db, {
                val clamped = Logic.clampUsbDb(it.toInt(), capNow)
                db = clamped.toFloat()
                p.edit().putInt("usbDb", clamped).apply()
            }, valueRange = -60f..0f)
            listOf("pcm" to "PCM変換", "dop" to "DoP", "native" to "ネイティブDSD").forEach { (k, label) ->
                IconLabelButton({ p.edit().putString("dsdOut", k).apply(); n++ }, if (p.getString("dsdOut", "pcm") == k) IconCheck else IconMusicNote, "DSF/DFF:" + label)
            }
            Text("USB: ${p.getString("usbState", "-")}")
            IconLabelButton({ flip("float") }, IconVolume, "float出力:" + if (p.getBoolean("float", false)) "オン" else "オフ", tint = if (p.getBoolean("float", false)) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            Text("float出力の変更は再構築または再起動後に反映。float出力時・Direct向け出力時はパラメトリックEQ無効", style = MaterialTheme.typography.bodySmall)
            }
            Group("再生") {
            Caution("音量上限やスリープタイマーは未検証です。安全装置として頼らないでください")
            n.toString() // 切替で描き直す
            listOf("offload" to "Offload再生", "bigBuf" to "大きいバッファ", "bit" to "USBビットパーフェクト要求(Android14+/16bit)",
                "ignoreFocus" to "ゲーム併用（AudioFocusを無視）",
                "simple" to "再生画面を簡易表示", "showArtist" to "アーティスト名を表示",
                "showInfo" to "形式情報を表示", "jumpGuard" to "急な音量上昇で一時停止",
                "direct" to "Direct向け出力(DSPなし・USB直接出力許可時のみfloat)", "autoResume" to "DAC再接続後に自動で再生再開").forEach { (k, label) ->
                IconLabelButton({ flip(k) }, IconSettings, "$label:" + if (p.getBoolean(k, false)) "オン" else "オフ", tint = if (p.getBoolean(k, false)) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("※「ゲーム併用」は既定OFF。ONにすると他アプリ（ゲーム等）の音が鳴ってもAuralisが自動停止しません。既定PCMバッファは500–1,500ms（大きいバッファ時は2,000ms）。", style = MaterialTheme.typography.bodySmall)
            Text("※Direct向け出力がONでも「DAC direct出力を許可」がOFFのときは、本体出力へfloatを強制しません。Direct向け出力・float出力時はPEQ無効。", style = MaterialTheme.typography.bodySmall)
            Text("USB状態: ${p.getString("bitState", "-")}（EQ・ReplayGainはOFFに）。Offload/バッファ/ゲーム併用は再構築後に反映")
            IconLabelButton({
                val (minUs, maxUs) = Logic.pcmBufferUs(p.getBoolean("bigBuf", false))
                val usbUr = runCatching { if (p.getBoolean("usbActive", false)) Usb.underruns() else 0L }.getOrDefault(0L)
                val usbUrRecent = runCatching { if (p.getBoolean("usbActive", false)) Usb.underrunsRecent() else 0L }.getOrDefault(0L)
                val line = Logic.formatGameDiagLine(
                    backend = (if (p.getBoolean("usbActive", false)) p.getString("usbState", null) else p.getString("backendNow", null)) ?: "-",
                    bufMinMs = minUs / 1000,
                    bufMaxMs = maxUs / 1000,
                    ignoreFocus = p.getBoolean("ignoreFocus", false),
                    usbUnderruns = usbUr,
                    atUnderruns = p.getLong("atUnderruns", 0L),
                    usbReconnects = p.getInt("usbReconnects", 0),
                    lastError = p.getString("lastError", "").orEmpty(),
                    usbUnderrunsRecent = usbUrRecent,
                    atUnderrunsRecent = p.getLong("atUnderrunsRecent", 0L)
                )
                ctx.getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("auralis-diag", line))
                toast(ctx, "1行診断をコピーしました")
            }, IconCopy, "BG安定診断を1行コピー")
            var dim by remember(n) { mutableFloatStateOf(p.getInt("dimMin", 0).toFloat()) }
            Text("タイマー開始から${dim.toInt()}分後にアプリ音量を半分へ（0=しない）")
            Slider(dim, { dim = it; p.edit().putInt("dimMin", it.toInt()).apply() }, valueRange = 0f..120f)
            }
            Group("ファイル・バックアップ") {
            n.toString() // 切替で描き直す
            val open = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                if (uris.isEmpty()) return@rememberLauncherForActivityResult
                scope.launch {
                    // 拡張子偽装（中身が音声でない .mp3 等）も実体プローブで弾く（メインスレッドを止めない）
                    val audio = withContext(Dispatchers.IO) {
                        uris.filter { AudioFiles.isAudioUri(ctx, it) && AudioFiles.hasAudioBody(ctx, it) }
                    }
                    val rejected = uris.size - audio.size
                    audio.forEach { runCatching { ctx.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
                    if (audio.isNotEmpty()) vm.play(audio.map { Song(it.toString(), "", "") }, 0)
                    if (rejected > 0) toast(ctx, "音声ファイルではない $rejected 件を再生しませんでした")
                    else toast(ctx, "音声ファイルを開きました")
                }
            }
            IconLabelButton({ open.launch(arrayOf("*/*")) }, IconFile, "ファイルを開く")
            val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
                if (uri != null) note = runCatching {
                    ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(Backup.export(p).toByteArray()) }; "バックアップしました"
                }.getOrElse { "バックアップ失敗: ${it.message}" }
            }
            val load = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) note = runCatching {
                    val text = ctx.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
                    "${Backup.restore(p, text)}件を復元。アプリを再起動してください"
                }.getOrElse { "復元失敗: ${it.message}" }
            }
            IconLabelButton({ export.launch("auralis-backup.json") }, IconSave, "データをバックアップ")
            IconLabelButton({ load.launch(arrayOf("*/*")) }, IconRefresh, "バックアップから復元")
            }
            Group("Shizuku・端末管理者") {
            Caution("端末の設定に影響します。未検証なので内容を理解してから使ってください")
            n.toString() // 切替で描き直す
            IconLabelButton({ scope.launch { diag = withContext(Dispatchers.IO) { shizukuDiag() } } }, IconSearch, "Shizuku音声診断")
            LongText("診断結果", diag)
            listOf("+" to "Shizuku: 電池最適化から除外", "-" to "Shizuku: 除外を解除").forEach { (sign, label) ->
                IconLabelButton({ scope.launch { diag = withContext(Dispatchers.IO) { shell("cmd", "deviceidle", "whitelist", "$sign${ctx.packageName}") } } }, if (sign == "+") IconAdd else IconDelete, label)
            }
            val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
            IconLabelButton({ if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) runCatching { Shizuku.requestPermission(1) }
                n++ }, IconCheck, "Shizuku:" + if (!alive) "未接続" else if (runCatching { Shizuku.checkSelfPermission() == 0 }.getOrDefault(false)) "許可済み" else "権限を要求")
            val dpm = ctx.getSystemService(DevicePolicyManager::class.java)
            val me = ComponentName(ctx, Admin::class.java)
            var active by remember { mutableStateOf(dpm.isAdminActive(me)) }
            var started by remember { mutableLongStateOf(0L) }
            val owner = ctx as? ComponentActivity
            DisposableEffect(owner) {
                if (owner == null) return@DisposableEffect onDispose {}
                val observer = LifecycleEventObserver { _, ev -> if (ev == Lifecycle.Event.ON_RESUME) active = dpm.isAdminActive(me) }
                // 解除はonDisabledの後で反映されるため少し待って再取得
                val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, k ->
                    if (k == "adminLog") scope.launch { delay(800); active = dpm.isAdminActive(me) } }
                owner.lifecycle.addObserver(observer); p.registerOnSharedPreferenceChangeListener(listener)
                onDispose { owner.lifecycle.removeObserver(observer); p.unregisterOnSharedPreferenceChangeListener(listener) }
            }
            val register = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
                AdminDiag.log(ctx, "登録画面の結果 code=${it.resultCode} ${android.os.SystemClock.elapsedRealtime() - started}ms")
                active = dpm.isAdminActive(me)
            }
            Text("端末管理者: " + if (active) "有効" else "無効", color = if (active) StatusColors.success else StatusColors.warning)
            IconLabelButton({ runCatching {
                    if (active) dpm.removeActiveAdmin(me) else {
                        started = android.os.SystemClock.elapsedRealtime()
                        register.launch(Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, me))
                    }
                }.onFailure { AdminDiag.log(ctx, "失敗 ${it.stackTraceToString().take(600)}") } }, IconSettings, if (active) "デバイス管理者を解除" else "デバイス管理者を有効化")
            IconLabelButton({ val r = AdminDiag.report(ctx); AdminDiag.log(ctx, "診断\n$r"); note = r }, IconSearch, "端末管理者の登録診断")
            if (note.length > 80) LongText("端末管理者の診断", note) else if (note.isNotEmpty()) Text(note, color = if (note.contains("失敗") || note.contains("例外")) StatusColors.error else StatusColors.info)
            LongText("端末管理者ログ", p.getString("adminLog", "").orEmpty())
            }
            Group("出力情報・ログ") {
            n.toString() // 切替で描き直す
            Text("Androidへの出力: ${p.getString("out", "-")}（機器の実出力とは異なる場合あり）")
            val am = ctx.getSystemService(AudioManager::class.java)
            val direct = if (android.os.Build.VERSION.SDK_INT >= 29) runCatching {
                val fmt = android.media.AudioFormat.Builder().setSampleRate(96000).setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_STEREO).build()
                val aa = android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).build()
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    AudioManager.getDirectPlaybackSupport(fmt, aa) != AudioManager.DIRECT_PLAYBACK_NOT_SUPPORTED
                } else {
                    @Suppress("DEPRECATION")
                    android.media.AudioTrack.isDirectPlaybackSupported(fmt, aa)
                }
            }.getOrNull()?.toString() ?: "不明" else "Android 9では取得不可"
            val dsp = listOf("eqOn" to "GEQ", "peqOn" to "PEQ", "rg" to "ReplayGain").filter { p.getBoolean(it.first, false) }.joinToString { it.second }
            Text("DSP設定: ${dsp.ifEmpty { "すべてOFF" }}\nDirect対応(96kHz/16bit): $direct\n端末で再生中の音声ストリーム数: ${am.activePlaybackConfigurations.size}\nBluetoothコーデック: Shizuku音声診断で参照")
            Text("再生方式: ${if (p.getBoolean("usb", false) && Usb.device(ctx) != null) p.getString("usbState", "-") else p.getString("backendNow", "-")}\nShizuku: ${p.getString("shizuku", "-")}")
            SignalPath()
            val out = ctx.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            Text("接続中の出力機器: " + out.joinToString { "${it.productName}(type ${it.type})" })
            Text("直近の読込: ${p.getString("mode", "-")}\nソース: ${p.getString("src", "-")}\n方式: Media3 / Android標準出力")
            IconLabelButton({ n++ }, IconRefresh, "表示を更新")
            IconLabelButton({
                val (minUs, maxUs) = Logic.pcmBufferUs(p.getBoolean("bigBuf", false))
                val usbUr = runCatching { if (p.getBoolean("usbActive", false)) Usb.underruns() else 0L }.getOrDefault(0L)
                val usbUrRecent = runCatching { if (p.getBoolean("usbActive", false)) Usb.underrunsRecent() else 0L }.getOrDefault(0L)
                val line = Logic.formatGameDiagLine(
                    backend = (if (p.getBoolean("usbActive", false)) p.getString("usbState", null) else p.getString("backendNow", null)) ?: "-",
                    bufMinMs = minUs / 1000,
                    bufMaxMs = maxUs / 1000,
                    ignoreFocus = p.getBoolean("ignoreFocus", false),
                    usbUnderruns = usbUr,
                    atUnderruns = p.getLong("atUnderruns", 0L),
                    usbReconnects = p.getInt("usbReconnects", 0),
                    lastError = p.getString("lastError", "").orEmpty(),
                    usbUnderrunsRecent = usbUrRecent,
                    atUnderrunsRecent = p.getLong("atUnderrunsRecent", 0L)
                )
                ctx.getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("auralis-diag", line))
                toast(ctx, "1行診断をコピーしました")
            }, IconCopy, "1行診断をコピー")
            LongText("診断ログ", p.getString("log", "").orEmpty())
            }
        }
    }
}

@Composable
private fun Night(vm: MainViewModel) {
    val window = (LocalContext.current as? android.app.Activity)?.window
    DisposableEffect(window) {
        if (window == null) return@DisposableEffect onDispose {}
        fun light(v: Float) { window.attributes = window.attributes.apply { screenBrightness = v } }
        light(0.02f); onDispose { light(-1f) }
    }
    Column(Modifier.fillMaxSize()) {
        SleepStatus()
        Button({ vm.player?.let { if (it.isPlaying) it.pause() else it.play() } }, Modifier.fillMaxWidth().weight(1f)) { val np = vm.player?.isPlaying == true; Glyph(if (np) IconPause else IconPlay, if (np) "一時停止" else "再生", size = 40.dp) }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf(30, 60, 90, 480).forEach { m -> SleepChip({ vm.sleep(m) }, "${m}分") } }
    }
}

/** 読み取り専用のdumpsys。設定は変更しない */
private fun shizukuDiag(): String = runCatching {
    val m = Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
    m.isAccessible = true
    listOf("audio", "bluetooth_manager").joinToString("\n") { name ->
        val proc = m.invoke(null, arrayOf("dumpsys", name), null, null) as Process
        val errThread = Thread { runCatching { proc.errorStream.bufferedReader().use { it.readText() } } }.apply { start() }
        try {
            proc.inputStream.bufferedReader().useLines { lines ->
                lines.filter { Regex("(?i)STREAM_MUSIC|codec|volume index|a2dp").containsMatchIn(it) }.take(30).toList().joinToString("\n")
            }
        } finally {
            proc.destroy()
            errThread.join(1000)
        }
    }
}.getOrElse { "診断できません: ${it.message}" }

private fun shell(vararg cmd: String): String = runCatching {
    val m = Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
    m.isAccessible = true
    val proc = m.invoke(null, arrayOf(*cmd), null, null) as Process
    val errBuf = StringBuilder()
    val errThread = Thread { runCatching { proc.errorStream.bufferedReader().use { errBuf.append(it.readText()) } } }.apply { start() }
    try {
        val out = proc.inputStream.bufferedReader().use { it.readText() }
        val code = proc.waitFor()
        errThread.join(3000)
        val err = errBuf.toString().trim()
        "終了コード $code ${listOf(out.trim(), err).filter { it.isNotEmpty() }.joinToString(" / ")}"
    } finally {
        proc.destroy()
    }
}.getOrElse { "実行できません: ${it.message}" }
