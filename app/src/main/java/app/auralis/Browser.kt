package app.auralis

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

data class Crumb(val tree: Uri, val doc: String, val name: String)
private data class Node(val id: String, val name: String, val dir: Boolean, val size: Long, val date: Long, val audio: Boolean)
private val extensions = Logic.audioExtensions

private fun children(ctx: Context, tree: Uri, doc: String): List<Node> {
    val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
    val cursor = ctx.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, doc), columns, null, null, null)
        ?: throw java.io.IOException("このフォルダは開けません")
    return cursor.use { c -> buildList {
        while (c.moveToNext()) {
            val docId = c.getString(0) ?: continue
            val name = c.getString(1) ?: continue
            val mime = c.getString(2) ?: ""
            val dir = mime == Document.MIME_TYPE_DIR
            add(Node(docId, name, dir, c.getLong(3), c.getLong(4),
                !dir && (mime.startsWith("audio/") || name.substringAfterLast('.', "").lowercase() in extensions)))
        }
    } }
}
private fun song(tree: Uri, n: Node) = Song(DocumentsContract.buildDocumentUriUsingTree(tree, n.id).toString(), n.name, "", "", "", n.name)
/** 下の階層もまとめる(上限2000曲、深さ8) */
private fun collect(ctx: Context, tree: Uri, doc: String, out: MutableList<Song>, depth: Int = 0) {
    if (depth > 8) return
    for (n in children(ctx, tree, doc).sortedBy { it.name.lowercase() }) {
        if (out.size >= 2000) return
        if (n.dir) collect(ctx, tree, n.id, out, depth + 1) else if (n.audio) out.add(song(tree, n))
    }
}

/** ライブラリとは別の、フォルダを直接たどる再生。移動しても再生とキューは変えない */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BrowseScreen(vm: MainViewModel) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var audioOnly by rememberSaveable { mutableStateOf(true) }
    var sort by rememberSaveable { mutableIntStateOf(0) }
    var selected by remember(vm.browse) { mutableStateOf(emptySet<String>()) }
    val add = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.onFailure { toast(ctx, "許可を保存できません") }
            refresh++
        }
    }
    fun enqueue(list: List<Song>) {
        if (list.isEmpty()) return
        scope.launch {
            val valid = withContext(Dispatchers.IO) {
                list.filter { s ->
                    val uri = runCatching { Uri.parse(s.id) }.getOrNull() ?: return@filter false
                    AudioFiles.hasAudioBody(ctx, uri)
                }
            }
            val rejected = list.size - valid.size
            if (valid.isNotEmpty()) vm.player?.addMediaItems(valid.map { mediaItem(it.id) })
            toast(ctx, if (rejected > 0) "${valid.size}曲をキューに追加しました（非音声 ${rejected}件を除外）" else "${valid.size}曲をキューに追加しました")
        }
    }
    val path = vm.browse
    if (path.isEmpty()) {
        val roots = remember(refresh) { ctx.contentResolver.persistedUriPermissions.filter { it.isReadPermission && DocumentsContract.isTreeUri(it.uri) }.map { it.uri } }
        Column {
            IconLabelButton({ add.launch(null) }, IconFolder, "フォルダを追加")
            LazyColumn {
                items(roots) { uri ->
                    val name = DocumentsContract.getTreeDocumentId(uri).replace("primary:", "内部ストレージ/")
                    ListItem({ Text(name) }, Modifier.clickable { vm.browse = listOf(Crumb(uri, DocumentsContract.getTreeDocumentId(uri), name)) },
                        leadingContent = { Glyph(IconFolder, "フォルダ") }, trailingContent = {
                            IconButton({ runCatching { ctx.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }; refresh++ }, Modifier.size(48.dp)) { Glyph(IconClose, "解除", size = 28.dp) } })
                }
            }
        }
        return
    }
    val here = path.last()
    BackHandler { vm.browse = path.dropLast(1) }
    val result by produceState<Result<List<Node>>?>(null, here, refresh) {
        value = null
        value = withContext(Dispatchers.IO) { runCatching { children(ctx, here.tree, here.doc) } }
    }
    val nodes = result?.getOrNull().orEmpty()
    val order = when (sort) {
        1 -> compareBy<Node> { it.name.substringAfterLast('.', "").lowercase() }
        2 -> compareByDescending<Node> { it.size }
        3 -> compareByDescending<Node> { it.date }
        else -> compareBy<Node> { it.name.lowercase() }
    }
    val shown = remember(nodes, audioOnly, sort) { nodes.filter { it.dir || !audioOnly || it.audio }.sortedWith(compareBy<Node> { !it.dir }.then(order)) }
    val songs = shown.filter { it.audio }.map { song(here.tree, it) }
    Column {
        Text(path.joinToString(" / ") { it.name }, style = MaterialTheme.typography.labelMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            IconChip({ vm.browse = path.dropLast(1) }, IconArrowUp, "上へ")
            FilterChip(audioOnly, { audioOnly = !audioOnly }, { Icon(IconMusicNote, "音楽のみ", Modifier.size(18.dp)); Text("音楽のみ", Modifier.padding(start = 6.dp)) }, modifier = Modifier.heightIn(min = 40.dp))
            IconChip({ sort = (sort + 1) % 4 }, IconSort, "並び替え:" + listOf("名前", "形式", "サイズ", "更新日")[sort])
            IconChip({ if (songs.isNotEmpty()) vm.play(songs, 0) }, IconPlay, "すべて再生")
            IconChip({ enqueue(songs) }, IconQueue, "全部キューへ")
        }
        if (selected.isNotEmpty()) Row {
            val picked = songs.filter { it.id in selected }
            Text("${picked.size}件")
            IconButton({ vm.play(picked, 0); selected = emptySet() }, Modifier.size(48.dp)) { Glyph(IconPlay, "再生", size = 28.dp) }
            IconButton({ enqueue(picked); selected = emptySet() }, Modifier.size(48.dp)) { Glyph(IconQueue, "キューへ", size = 28.dp) }
            IconButton({ selected = emptySet() }, Modifier.size(48.dp)) { Glyph(IconClose, "選択解除", size = 28.dp) }
        }
        if (result == null) Text("読み込み中…")
        result?.exceptionOrNull()?.let { Text("読み込めません: ${it.message}", color = StatusColors.error) }
        LazyColumn {
            items(shown, key = { it.id }) { n ->
                val id = song(here.tree, n).id
                fun flip() { selected = if (id in selected) selected - id else selected + id }
                ListItem({ Text(n.name) }, Modifier.combinedClickable(onLongClick = { if (n.audio) flip() }) {
                    if (n.dir) vm.browse = path + Crumb(here.tree, n.id, n.name)
                    else if (selected.isNotEmpty()) flip()
                    else if (n.audio) vm.play(songs, songs.indexOfFirst { it.id == id })
                }, leadingContent = { Glyph(if (n.dir) IconFolder else if (n.audio) IconMusicNote else IconFile, n.name) },
                    trailingContent = {
                        if (n.dir) IconButton({ scope.launch {
                            val found = withContext(Dispatchers.IO) { runCatching { ArrayList<Song>().also { collect(ctx, here.tree, n.id, it) } }.getOrDefault(ArrayList()) }
                            enqueue(found)
                        } }, Modifier.size(48.dp)) { Glyph(IconQueue, "キューへ", size = 28.dp) }
                        else if (selected.isNotEmpty() && n.audio) Checkbox(id in selected, { flip() })
                    })
            }
        }
    }
}
