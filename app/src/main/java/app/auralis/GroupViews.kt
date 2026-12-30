package app.auralis

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** アルバムとアーティストで共通の一覧 */
@Composable
fun GroupList(shown: List<Song>, byAlbum: Boolean, open: (String) -> Unit) {
    val groups = remember(shown, byAlbum) { shown.groupBy { if (byAlbum) it.album else it.artist }.toSortedMap().toList() }
    LazyColumn {
        items(groups, key = { it.first }) { (name, songs) ->
            ListItem({ Text(name.ifEmpty { "名称なし" }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                Modifier.clickable { open(name) },
                supportingContent = { Text("${songs.size}曲") },
                leadingContent = { ArtworkImage(songs[0].id, songs[0].stamp, 56.dp) })
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

/** 共通の詳細ヘッダー: ジャケット、名前、再生ボタン */
@Composable
fun GroupHeader(vm: MainViewModel, name: String, songs: List<Song>) {
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ArtworkImage(songs.firstOrNull()?.id, songs.firstOrNull()?.stamp ?: "", 88.dp)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(name.ifEmpty { "名称なし" }, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("${songs.size}曲")
            }
        }
        val ready = vm.player != null && songs.isNotEmpty()
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ vm.player?.shuffleModeEnabled = false; vm.play(songs, 0) }, Modifier.weight(1f).heightIn(min = 48.dp), enabled = ready) { Icon(IconPlay, "再生", Modifier.size(24.dp)); Text("再生", Modifier.padding(start = 8.dp)) }
            FilledTonalButton({ vm.player?.shuffleModeEnabled = true; vm.play(songs, songs.indices.random()) }, Modifier.weight(1f).heightIn(min = 48.dp), enabled = ready) { Icon(IconShuffle, "シャッフル", Modifier.size(24.dp)); Text("シャッフル", Modifier.padding(start = 8.dp)) }
        }
    }
}

/** フォルダ単位の一覧(内部ストレージとSDカード) */
@Composable
fun FolderList(shown: List<Song>, open: (String) -> Unit) {
    val folders = remember(shown) { shown.filter { it.folder.isNotEmpty() }.groupBy { it.folder }.toList().sortedBy { Logic.folderLabel(it.first) } }
    LazyColumn {
        items(folders, key = { it.first }) { (path, songs) ->
            ListItem({ Text(Logic.folderLabel(path)) }, Modifier.clickable { open(path) }, supportingContent = { Text("${songs.size}曲") }, leadingContent = { Glyph(IconFolder, "フォルダ") })
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}
