package app.auralis

import android.content.Context
import android.content.SharedPreferences
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
            TextButton({ vm.selected = vm.selected + list.map { it.id } }) { Text("全選択") }
            TextButton({ vm.selected = emptySet() }) { Text("全解除・終了") }
        }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            val ready = vm.player != null
            TextButton({ fav(true) }) { Text("お気に入り") }
            TextButton({ fav(false) }) { Text("解除") }
            TextButton({ pick(ids) }) { Text("プレイリスト") }
            TextButton({ vm.player?.addMediaItems(ids.map { mediaItem(it) }); toast(ctx, "キューに追加しました"); changed() }, enabled = ready) { Text("キューに追加") }
            TextButton({ vm.playNext(ids); toast(ctx, "次に再生します"); changed() }, enabled = ready) { Text("次に再生") }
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
        p.edit().putString("pl:${name.trim()}", songs.distinct().joinToString(",")).apply()
        toast(ctx, "「${name.trim()}」を作成しました"); close()
    }
    AlertDialog(close, confirmButton = { TextButton(close) { Text("閉じる") } }, title = { Text("プレイリストに追加") }, text = {
        LazyColumn(Modifier.heightIn(max = 360.dp)) {
            item {
                OutlinedTextField(name, { name = it }, label = { Text("新しいプレイリスト名") }, singleLine = true)
                Button({ create(ids) }) { Text("作成して追加") }
                TextButton({ create(emptyList()) }) { Text("空のリストだけ作成") }
                HorizontalDivider()
                if (lists.isEmpty()) Text("登録済みのリストはありません。上で作成してください")
            }
            items(lists) { k ->
                TextButton({
                    val now = LibraryOps.parse(p.getString(k, ""))
                    val next = LibraryOps.add(now, ids)
                    p.edit().putString(k, next.joinToString(",")).apply()
                    toast(ctx, "${k.drop(3)}に${next.size - now.size}曲追加しました"); close()
                }, Modifier.fillMaxWidth()) { Text(k.drop(3)) }
            }
        }
    })
}
