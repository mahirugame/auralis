package app.auralis

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.animation.animateColorAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

private data class Group(val name: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val tabs: List<String>)
private val groups = listOf(
    Group("ライブラリ", IconMusicNote, listOf("曲", "アルバム", "アーティスト", "ロスレス", "ハイレゾ", "フォルダ")),
    Group("ファイル", IconFolder, listOf("ブラウズ")),
    Group("マイリスト", IconStar, listOf("お気に入り", "履歴", "リスト")),
    Group("再生", IconPlay, listOf("キュー", "就寝")),
    Group("設定・音質", IconSettings, listOf("設定")))

private fun groupOf(tab: String) = when {
    tab.startsWith("al=") || tab.startsWith("ar=") || tab.startsWith("dir=") -> groups[0]
    tab.startsWith("pl:") -> groups[1]
    else -> groups.firstOrNull { tab in it.tabs } ?: groups[0]
}

/** 画面下部の操作: 検索、分類内の切り替え、大分類 */
@Composable
fun BottomMenu(vm: MainViewModel, shown: List<Song>, query: String, search: (String) -> Unit) {
    var searching by rememberSaveable { mutableStateOf(false) }
    val group = groupOf(vm.tab)
    fun open(tab: String) { vm.tab = tab; vm.selected = emptySet() }
    Column {
        if (searching || query.isNotEmpty()) OutlinedTextField(query, search, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("曲名・アーティストを検索") },
            trailingIcon = { IconButton({ search(""); searching = false }, Modifier.size(48.dp)) { Glyph(IconClose, "検索を消す", size = 28.dp) } })
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (group.tabs.size > 1) group.tabs.forEach { t -> val chipSource = rememberPressSource(); FilterChip(t == vm.tab, { open(t) }, { Text(t) }, interactionSource = chipSource, modifier = Modifier.heightIn(min = 40.dp).pressScale(chipSource, 0.94f)) }
            if (group == groups[0]) {
                IconChip({ searching = true; open("曲") }, IconSearch, "検索")
                val list = when (vm.tab) {
                    "ロスレス" -> shown.filter { vm.formats[it.id]?.lossless == true }
                    "ハイレゾ" -> shown.filter { vm.formats[it.id]?.hiRes == true }
                    else -> shown
                }
                val ready = vm.player != null && list.isNotEmpty()
                IconChip({ vm.player?.shuffleModeEnabled = false; vm.play(list, 0) }, IconPlay, "すべて再生", enabled = ready)
                IconChip({ vm.player?.shuffleModeEnabled = true; vm.play(list, list.indices.random()) }, IconShuffle, "シャッフル", enabled = ready)
            }
        }
        NavigationBar(windowInsets = WindowInsets(0, 0, 0, 0)) {
            groups.forEach { g ->
                val selected = g == group
                val iconColor by animateColorAsState(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, label = "navColor")
                val source = rememberPressSource()
                NavigationBarItem(selected, { if (g != group) open(g.tabs[0]) }, { Glyph(g.icon, g.name, tint = iconColor) }, label = { Text(g.name, maxLines = 1) }, interactionSource = source, modifier = Modifier.pressScale(source, 0.94f))
            }
        }
    }
}
