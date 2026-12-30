package app.auralis

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/** ハイレゾは黄色、ロスレスは緑の独自マーク */
@Composable
fun QualityBadge(info: AudioProbe.Info?) {
    if (info?.lossless != true) return
    Surface(Modifier.padding(end = 4.dp), shape = MaterialTheme.shapes.extraSmall,
        color = if (info.hiRes) Color(0xFFFFD54A) else Color(0xFF7FD6C2)) {
        Text(if (info.hiRes) "Hi-Res" else "ロスレス", Modifier.padding(horizontal = 4.dp), color = Color.Black, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    var open by rememberSaveable(title) { mutableStateOf(false) }
    Panel {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(8.dp)) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium); Text(if (open) "▲" else "▼")
        }
        if (open) content()
    }
}

@Composable
fun LongText(title: String, text: String) {
    var show by rememberSaveable(title) { mutableStateOf(false) }
    if (text.isNotEmpty()) TextButton({ show = true }) { Text("${title}を表示") }
    if (show) AlertDialog({ show = false }, confirmButton = { TextButton({ show = false }) { Text("閉じる") } },
        title = { Text(title) }, text = { SelectionContainer { Text(text, Modifier.verticalScroll(rememberScrollState())) } })
}

/** 指の移動方向で操作する */
@Composable
fun Modifier.swipe(up: () -> Unit = {}, down: () -> Unit = {}, left: () -> Unit = {}, right: () -> Unit = {}): Modifier {
    val actions by rememberUpdatedState(listOf(up, down, left, right))
    return pointerInput(Unit) {
        var x = 0f; var y = 0f
        detectDragGestures(onDragStart = { x = 0f; y = 0f }, onDragEnd = {
            val limit = 48.dp.toPx()
            if (kotlin.math.abs(x) > kotlin.math.abs(y)) { if (x < -limit) actions[2]() else if (x > limit) actions[3]() }
            else if (y < -limit) actions[0]() else if (y > limit) actions[1]()
        }) { change, d -> change.consume(); x += d.x; y += d.y }
    }
}

/** 右端の頭文字スライダー。触っている範囲の文字を大きくする */
@Composable
fun IndexBar(titles: List<String>, state: LazyListState) {
    val starts = remember(titles) { Logic.sectionStarts(titles) }
    val scope = rememberCoroutineScope()
    var touching by remember { mutableStateOf(false) }
    val current = Logic.sectionAt(starts.map { it.second }, state.firstVisibleItemIndex)
    Column(Modifier.width(32.dp).fillMaxHeight().pointerInput(starts) {
        awaitEachGesture {
            var change = awaitFirstDown()
            touching = true
            while (change.pressed) {
                val index = Logic.dragIndex(starts.map { it.second }, titles.size, change.position.y / size.height)
                scope.launch { state.scrollToItem(index) }
                change.consume()
                change = awaitPointerEvent().changes.first()
            }
            touching = false
        }
    }, horizontalAlignment = Alignment.CenterHorizontally) {
        starts.forEachIndexed { i, (label, _) ->
            Box(Modifier.weight(1f), Alignment.Center) {
                Text(label, fontSize = if (i != current) 9.sp else if (touching) 22.sp else 14.sp, maxLines = 1, softWrap = false,
                    color = if (i == current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private val tabOrder = listOf("曲", "アルバム", "アーティスト", "ロスレス", "ハイレゾ", "フォルダ", "お気に入り", "履歴", "リスト", "キュー", "就寝", "設定")

/** 左右のスワイプで隣のタブへ(縦スクロールやスライダー操作は妨げない) */
fun Modifier.tabSwipe(vm: MainViewModel) = pointerInput(vm) {
    var x = 0f
    detectHorizontalDragGestures(onDragStart = { x = 0f }, onDragEnd = {
        val i = tabOrder.indexOf(vm.tab)
        if (i >= 0 && kotlin.math.abs(x) > 80.dp.toPx()) { vm.tab = tabOrder[(i + if (x < 0) 1 else -1).coerceIn(0, tabOrder.lastIndex)]; vm.selected = emptySet() }
    }) { _, d -> x += d }
}
