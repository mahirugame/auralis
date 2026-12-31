package app.auralis

import android.content.Context
import android.content.SharedPreferences
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

fun toast(c: Context, m: String) = Toast.makeText(c, m, Toast.LENGTH_SHORT).show()

@Composable
fun SelectionBar(vm: MainViewModel, list: List<Song>, p: SharedPreferences, pick: (List<String>) -> Unit, changed: () -> Unit) {
    val ctx = LocalContext.current
    BackHandler { vm.selected = emptySet() }
    val ids = LibraryOps.inDisplayOrder(list.map { it.id } + vm.songs.map { it.id }, vm.selected)
    fun fav(add: Boolean) {
        val now = LibraryOps.parse(p.getString("fav", ""))
        val next = if (add) LibraryOps.add(now, ids) else LibraryOps.remove(now, ids.toSet())
        p.edit().putString("fav", next.joinToString(",")).apply()
        toast(ctx, "${ids.size}曲を" + if (add) "お気に入りに追加" else "お気に入りから解除"); changed()
    }
    Panel {
        Text("${ids.size}曲を選択中")
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            IconLabelButton({ vm.selected = vm.selected + list.map { it.id } }, IconCheck, "すべて選択")
            IconLabelButton({ vm.selected = emptySet() }, IconClose, "選択を解除")
        }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            val ready = vm.player != null
            IconLabelButton({ fav(true) }, IconStar, "お気に入り")
            IconLabelButton({ fav(false) }, IconStarBorder, "お気に入り解除")
            IconLabelButton({ pick(ids) }, IconPlaylistAdd, "プレイリスト")
            IconLabelButton({ vm.player?.addMediaItems(ids.map { mediaItem(it) }); toast(ctx, "キューに追加しました"); changed() }, IconQueue, "キューに追加", enabled = ready)
            IconLabelButton({ vm.playNext(ids); toast(ctx, "次に再生します"); changed() }, IconNext, "次に再生", enabled = ready)
        }
    }
}

@Composable
fun PlaylistPicker(ids: List<String>, p: SharedPreferences, close: () -> Unit) {
    val ctx = LocalContext.current
    var name by remember { mutableStateOf("") }
    val lists = p.all.keys.filter { it.startsWith("pl:") }.sorted()
    fun create(songs: List<String>) {
        if (!LibraryOps.canCreate(name, p.all.keys)) { toast(ctx, "名前が空か、同じ名前があります"); return }
        p.edit().putString(LibraryOps.keyFor(name), songs.distinct().joinToString(",")).apply()
        toast(ctx, "「${LibraryOps.displayName(name)}」を作成しました"); close()
    }
    AlertDialog(close, confirmButton = { IconLabelButton(close, IconClose, "閉じる") }, title = { Text("プレイリストに追加") }, text = {
        LazyColumn(Modifier.heightIn(max = 360.dp)) {
            item {
                OutlinedTextField(name, { name = it }, label = { Text("新しいプレイリスト名") }, singleLine = true)
                IconLabelButton({ create(ids) }, IconAdd, "作成して追加")
                IconLabelButton({ create(emptyList()) }, IconPlaylistAdd, "空のリストだけ作成")
                HorizontalDivider()
                if (lists.isEmpty()) Glyph(IconPlaylistAdd, "リストなし")
            }
            items(lists) { k ->
                Row(Modifier.fillMaxWidth().clickable {
                    val now = LibraryOps.parse(p.getString(k, ""))
                    val next = LibraryOps.add(now, ids)
                    p.edit().putString(k, next.joinToString(",")).apply()
                    toast(ctx, "${LibraryOps.displayName(k)}に${next.size - now.size}曲追加しました"); close()
                }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Glyph(IconQueue, "プレイリスト")
                    Text(LibraryOps.displayName(k), Modifier.padding(start = 8.dp))
                }
            }
        }
    })
}
