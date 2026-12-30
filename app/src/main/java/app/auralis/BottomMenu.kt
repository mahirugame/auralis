package app.auralis

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private data class Group(val name: String, val icon: String, val tabs: List<String>)
private val groups = listOf(
    Group("ライブラリ", "♫", listOf("曲", "アルバム", "アーティスト", "ロスレス", "ハイレゾ", "フォルダ")),
    Group("ファイル", "📁", listOf("ブラウズ")),
    Group("マイリスト", "★", listOf("お気に入り", "履歴", "リスト")),
    Group("再生", "▶\uFE0E", listOf("キュー", "就寝")),
    Group("設定・音質", "⚙\uFE0E", listOf("設定")))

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
            trailingIcon = { TextButton({ search(""); searching = false }) { Text("✕") } })
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (group.tabs.size > 1) group.tabs.forEach { t -> FilterChip(t == vm.tab, { open(t) }, { Text(t) }) }
            if (group == groups[0]) {
                AssistChip({ searching = true; open("曲") }, { Text("検索") })
                val list = when (vm.tab) {
                    "ロスレス" -> shown.filter { vm.formats[it.id]?.lossless == true }
                    "ハイレゾ" -> shown.filter { vm.formats[it.id]?.hiRes == true }
                    else -> shown
                }
                val ready = vm.player != null && list.isNotEmpty()
                AssistChip({ vm.player?.shuffleModeEnabled = false; vm.play(list, 0) }, { Text("すべて再生") }, enabled = ready)
                AssistChip({ vm.player?.shuffleModeEnabled = true; vm.play(list, list.indices.random()) }, { Text("シャッフル") }, enabled = ready)
            }
        }
        NavigationBar(windowInsets = WindowInsets(0, 0, 0, 0)) {
            groups.forEach { g ->
                NavigationBarItem(g == group, { if (g != group) open(g.tabs[0]) }, { Text(g.icon) }, label = { Text(g.name, maxLines = 1) })
            }
        }
    }
}
