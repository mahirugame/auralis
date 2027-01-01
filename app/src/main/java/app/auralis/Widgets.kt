package app.auralis

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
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
    val rotation by animateFloatAsState(if (open) 180f else 0f, spring(), label = "groupChevron")
    Panel {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Icon(IconExpandMore, if (open) "折りたたむ" else "開く", Modifier.size(24.dp).graphicsLayer { rotationZ = rotation }, tint = MaterialTheme.colorScheme.primary)
        }
        AnimatedVisibility(open, enter = expandVertically(spring()) + fadeIn(), exit = shrinkVertically(spring()) + fadeOut()) {
            Column(content = content)
        }
    }
}


/** 押したときの縮小フィードバック用の相互作用ソース */
@Composable
fun rememberPressSource(): MutableInteractionSource = remember { MutableInteractionSource() }

/** 押下中は少し小さく、離すと戻る（レイアウトサイズは変えずにgraphicsLayerで縮小する） */
@Composable
fun Modifier.pressScale(interactionSource: MutableInteractionSource, pressedScale: Float = 0.92f): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) pressedScale else 1f, spring(stiffness = Spring.StiffnessMediumLow), label = "pressScale")
    return this.graphicsLayer { scaleX = scale; scaleY = scale }
}

/** 状態が変わったときに小さく跳ねる（お気に入り・シャッフル等の切替時） */
@Composable
fun Modifier.popOn(key: Any?): Modifier {
    val anim = remember { Animatable(1f) }
    var first by remember { mutableStateOf(true) }
    LaunchedEffect(key) {
        if (first) { first = false; return@LaunchedEffect }
        anim.snapTo(1.25f); anim.animateTo(1f, spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMedium))
    }
    return this.graphicsLayer { scaleX = anim.value; scaleY = anim.value }
}

/** 再生/一時停止など2つの図のクロスフェード切替 */
@Composable
fun MorphIcon(icon: ImageVector, desc: String, modifier: Modifier = Modifier, tint: Color = MaterialTheme.colorScheme.primary, size: Dp = 24.dp) {
    AnimatedContent(icon, transitionSpec = { (fadeIn(tween(140)) + scaleIn(initialScale = 0.8f, animationSpec = tween(140))) togetherWith (fadeOut(tween(140)) + scaleOut(targetScale = 0.8f, animationSpec = tween(140))) }, label = "morph") { target ->
        Icon(target, desc, modifier.size(size), tint = tint)
    }
}

@Composable
fun LongText(title: String, text: String) {
    var show by rememberSaveable(title) { mutableStateOf(false) }
    if (text.isNotEmpty()) IconButton({ show = true }, Modifier.size(48.dp)) { Glyph(IconOpen, "${title}を表示", size = 28.dp) }
    if (show) AlertDialog({ show = false }, confirmButton = { IconLabelButton({ show = false }, IconClose, "閉じる") },
        title = { Text(title) }, text = { SelectionContainer { Text(text, Modifier.verticalScroll(rememberScrollState())) } })
}

/** 指の移動方向で操作する */
@Composable
fun Modifier.swipe(up: () -> Unit = {}, down: () -> Unit = {}, left: () -> Unit = {}, right: () -> Unit = {}): Modifier {
    val actions by rememberUpdatedState(listOf(up, down, left, right))
    return this.pointerInput(Unit) {
        var x = 0f; var y = 0f
        detectDragGestures(onDragStart = { x = 0f; y = 0f }, onDragEnd = {
            val limit = 48.dp.toPx()
            if (kotlin.math.abs(x) > kotlin.math.abs(y)) { if (x < -limit) actions[2]() else if (x > limit) actions[3]() }
            else if (y < -limit) actions[0]() else if (y > limit) actions[1]()
        }) { change, dragAmount -> change.consume(); x += dragAmount.x; y += dragAmount.y }
    }
}

/** 右端の頭文字スライダー。触っている範囲の文字を大きくする */
@Composable
fun IndexBar(titles: List<String>, state: LazyListState) {
    val starts = remember(titles) { Logic.sectionStarts(titles) }
    val startIndices = remember(starts) { starts.map { it.second } }
    val scope = rememberCoroutineScope()
    var touching by remember { mutableStateOf(false) }
    val current by remember(startIndices) { derivedStateOf { Logic.sectionAt(startIndices, state.firstVisibleItemIndex) } }
    Column(Modifier.width(32.dp).fillMaxHeight().pointerInput(starts) {
        awaitEachGesture {
            var change = awaitFirstDown()
            touching = true
            while (change.pressed) {
                val index = Logic.dragIndex(startIndices, titles.size, change.position.y / size.height)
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

/** 左右のスワイプで隣のタブへ。ドラッグ中は中身が指に追従し、離すと進む/戻る/戻る位置へ滑らかに決まる */
@Composable
fun Modifier.tabSwipe(vm: MainViewModel): Modifier {
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var widthPx by remember { mutableFloatStateOf(1f) }
    return this.onSizeChanged { widthPx = it.width.toFloat() }.graphicsLayer { translationX = offset.value }
        .pointerInput(vm) {
            detectHorizontalDragGestures(
                onDragStart = { scope.launch { offset.stop() } },
                onDragEnd = {
                    val i = tabOrder.indexOf(vm.tab)
                    val threshold = 80.dp.toPx()
                    val goNext = offset.value < -threshold && i >= 0 && i < tabOrder.lastIndex
                    val goPrev = offset.value > threshold && i > 0
                    val target = when {
                        goNext -> { vm.tab = tabOrder[i + 1]; vm.selected = emptySet(); 0f }
                        goPrev -> { vm.tab = tabOrder[i - 1]; vm.selected = emptySet(); 0f }
                        else -> 0f
                    }
                    scope.launch { offset.animateTo(target, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow)) }
                },
                onDragCancel = { scope.launch { offset.animateTo(0f, spring()) } }) { change, dragAmount ->
                change.consume()
                scope.launch { offset.snapTo((offset.value + dragAmount).coerceIn(-widthPx * 0.35f, widthPx * 0.35f)) }
            }
        }
}

/** 図形のパス(24x24枠)。再生・移動・キューなどは通知用ベクターと同一の形を使い、表示をそろえる */
private fun glyph(path: String, fill: PathFillType = PathFillType.NonZero) =
    ImageVector.Builder("glyph", 24.dp, 24.dp, 24f, 24f)
        .addPath(PathParser().parsePathString(path).toNodes(), fill = SolidColor(Color.Black), pathFillType = fill).build()

val IconPlay = glyph("M8,5v14l11,-7z")
val IconPause = glyph("M6,19h4V5H6V19zM14,5v14h4V5H14z")
val IconPrev = glyph("M6,6h2v12H6V6zM9.5,12l8.5,6V6L9.5,12z")
val IconNext = glyph("M6,18l8.5,-6L6,6V18zM16,6v12h2V6H16z")
val IconShuffle = glyph("M10.59,9.17L5.41,4L4,5.41l5.17,5.17L10.59,9.17zM14.5,4l2.04,2.04L4,18.59L5.41,20L17.96,7.46L20,9.5V4H14.5zM14.83,13.41l-1.41,1.41l3.13,3.13L14.5,20H20v-5.5l-2.04,2.04L14.83,13.41z")
val IconRepeat = glyph("M7,7h10v3l4,-4l-4,-4v3H5v6h2V7zM17,17H7v-3l-4,4l4,4v-3h12v-6h-2V17z")
val IconRepeatOne = glyph("M7,7h10v3l4,-4l-4,-4v3H5v6h2V7zM17,17H7v-3l-4,4l4,4v-3h12v-6h-2V17zM13,15V9h-1l-2,1v1h1.5v4H13z")
val IconQueue = glyph("M15,6H3v2h12V6zM15,10H3v2h12V10zM3,16h8v-2H3V16zM17,6v8.18C16.69,14.07 16.35,14 16,14c-1.66,0 -3,1.34 -3,3s1.34,3 3,3s3,-1.34 3,-3V8h3V6H17z")
val IconClose = glyph("M19,6.41L17.59,5 12,10.59 6.41,5 5,6.41 10.59,12 5,17.59 6.41,19 12,13.41 17.59,19 19,17.59 13.41,12z")
val IconCheck = glyph("M9,16.17L4.83,12l-1.42,1.41L9,19 21,7l-1.41,-1.41z")
val IconDelete = glyph("M6,19c0,1.1 0.9,2 2,2h8c1.1,0 2,-0.9 2,-2V7H6v12zM19,4h-3.5l-1,-1h-5l-1,1H5v2h14V4z")
val IconArrowUp = glyph("M4,12l1.41,1.41L11,7.83V20h2V7.83l5.59,5.59L20,12l-8,-8 -8,8z")
val IconArrowDown = glyph("M20,12l-1.41,-1.41L13,16.17V4h-2v12.17l-5.59,-5.59L4,12l8,8 8,-8z")
val IconExpandMore = glyph("M16.59,8.59L12,13.17 7.41,8.59 6,10l6,6 6,-6z")
val IconExpandLess = glyph("M12,8l-6,6 1.41,1.41L12,10.83l4.59,4.58L18,14l-6,-6z")
val IconMoreVert = glyph("M12,8c1.1,0 2,-0.9 2,-2s-0.9,-2 -2,-2 -2,0.9 -2,2 0.9,2 2,2zM12,10c-1.1,0 -2,0.9 -2,2s0.9,2 2,2 2,-0.9 2,-2 -0.9,-2 -2,-2zM12,16c-1.1,0 -2,0.9 -2,2s0.9,2 2,2 2,-0.9 2,-2 -0.9,-2 -2,-2z")
val IconSearch = glyph("M15.5,14h-0.79l-0.28,-0.27C15.41,12.59 16,11.11 16,9.5 16,5.91 13.09,3 9.5,3S3,5.91 3,9.5 5.91,16 9.5,16c1.61,0 3.09,-0.59 4.23,-1.57l0.27,0.28v0.79l5,4.99L20.49,19l-4.99,-5zM9.5,14C7.01,14 5,11.99 5,9.5S7.01,5 9.5,5 14,7.01 14,9.5 11.99,14 9.5,14z")
val IconStar = glyph("M12,17.27L18.18,21l-1.64,-7.03L22,9.24l-7.19,-0.61L12,2 9.19,8.63 2,9.24l5.46,4.73L5.82,21z")
val IconStarBorder = glyph("M22,9.24l-7.19,-0.61L12,2 9.19,8.63 2,9.24l5.46,4.73L5.82,21 12,17.27 18.18,21l-1.63,-7.03L22,9.24zM12,15.4l-3.76,2.27 1,-4.28 -3.32,-2.88 4.38,-0.37L12,6.1l1.71,4.04 4.38,0.37 -3.32,2.88 1,4.28L12,15.4z")
val IconFolder = glyph("M10,4H4c-1.1,0 -1.99,0.9 -1.99,2L2,18c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V8c0,-1.1 -0.9,-2 -2,-2h-8l-2,-2z")
val IconMusicNote = glyph("M12,3v10.55c-0.59,-0.34 -1.27,-0.55 -2,-0.55 -2.21,0 -4,1.79 -4,4s1.79,4 4,4 4,-1.79 4,-4V7h4V3h-6z")
val IconFile = glyph("M14,2H6c-1.1,0 -1.99,0.9 -1.99,2L4,20c0,1.1 0.89,2 1.99,2H18c1.1,0 2,-0.9 2,-2V8l-6,-6z")
val IconSettings = glyph("M19.14,12.94c0.04,-0.3 0.06,-0.61 0.06,-0.94 0,-0.32 -0.02,-0.64 -0.07,-0.94l2.03,-1.58c0.18,-0.14 0.23,-0.41 0.12,-0.61l-1.92,-3.32c-0.12,-0.22 -0.37,-0.29 -0.59,-0.22l-2.39,0.96c-0.5,-0.38 -1.03,-0.7 -1.62,-0.94L14.4,2.81c-0.04,-0.24 -0.24,-0.41 -0.48,-0.41h-3.84c-0.24,0 -0.43,0.17 -0.47,0.41L9.25,5.35C8.66,5.59 8.12,5.92 7.63,6.29L5.24,5.33c-0.22,-0.08 -0.47,0 -0.59,0.22L2.74,8.87C2.62,9.08 2.66,9.34 2.86,9.48l2.03,1.58C4.84,11.36 4.8,11.69 4.8,12s0.02,0.64 0.07,0.94l-2.03,1.58c-0.18,0.14 -0.23,0.41 -0.12,0.61l1.92,3.32c0.12,0.22 0.37,0.29 0.59,0.22l2.39,-0.96c0.5,0.38 1.03,0.7 1.62,0.94l0.36,2.54c0.05,0.24 0.24,0.41 0.48,0.41h3.84c0.24,0 0.44,-0.17 0.47,-0.41l0.36,-2.54c0.59,-0.24 1.13,-0.56 1.62,-0.94l2.39,0.96c0.22,0.08 0.47,0 0.59,-0.22l1.92,-3.32c0.12,-0.22 0.07,-0.47 -0.12,-0.61l-2.01,-1.58zM12,15.6c-1.98,0 -3.6,-1.62 -3.6,-3.6s1.62,-3.6 3.6,-3.6 3.6,1.62 3.6,3.6 -1.62,3.6 -3.6,3.6z")
val IconAlbum = glyph("M12,2C6.48,2 2,6.48 2,12s4.48,10 10,10 10,-4.48 10,-10S17.52,2 12,2zM12,16c-2.21,0 -4,-1.79 -4,-4s1.79,-4 4,-4 4,1.79 4,4 -1.79,4 -4,4z", PathFillType.EvenOdd)
val IconMoon = glyph("M12,3c-4.97,0 -9,4.03 -9,9s4.03,9 9,9 9,-4.03 9,-9c0,-0.46 -0.04,-0.92 -0.1,-1.36 -0.98,1.37 -2.58,2.26 -4.4,2.26 -2.98,0 -5.4,-2.42 -5.4,-5.4 0,-1.81 0.89,-3.42 2.26,-4.4C12.92,3.04 12.46,3 12,3z")
val IconEq = glyph("M5,11h2.5v9H5zM10.75,4h2.5v16h-2.5zM16.5,8h2.5v12h-2.5z")
val IconAdd = glyph("M19,13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z")
val IconRefresh = glyph("M17.65,6.35C16.2,4.9 14.21,4 12,4c-4.42,0 -7.99,3.58 -7.99,8s3.57,8 7.99,8c3.73,0 6.84,-2.55 7.73,-6h-2.08c-0.82,2.33 -3.04,4 -5.65,4 -3.31,0 -6,-2.69 -6,-6s2.69,-6 6,-6c1.66,0 3.14,0.69 4.22,1.78L13,11h7V4l-2.35,2.35z")
val IconVolume = glyph("M3,9v6h4l5,5V4L7,9H3zM16.5,12c0,-1.77 -1.02,-3.29 -2.5,-4.03v8.05c1.48,-0.74 2.5,-2.26 2.5,-4.02zM14,3.23v2.06c2.89,0.86 5,3.54 5,6.71s-2.11,5.85 -5,6.71v2.06c4.01,-0.91 7,-4.49 7,-8.77s-2.99,-7.86 -7,-8.77z")
val IconPlaylistAdd = glyph("M14,10H3v2h11v-2zM3,6v2h11V6H3zM3,14v2h7v-2H3zM16,13v-3h-2v3h-3v2h3v3h2v-3h3v-2h-3z")
val IconOpen = glyph("M7,14H5v5h5v-2H7v-3zM5,10h2V7h3V5H5v5zM17,17h-3v2h5v-5h-2v3zM14,5v2h3v3h2V5h-5z")
val IconSave = glyph("M17,3H5c-1.11,0 -2,0.9 -2,2v14c0,1.1 0.89,2 2,2h14c1.1,0 2,-0.9 2,-2V7l-4,-4zM12,19c-1.66,0 -3,-1.34 -3,-3s1.34,-3 3,-3 3,1.34 3,3 -1.34,3 -3,3zM15,3v4H9V3h6z")
val IconSort = glyph("M3,6h18v2H3zM3,11h12v2H3zM3,16h6v2H3z")
val IconCopy = glyph("M16,1H4c-1.1,0 -2,0.9 -2,2v14h2V3h12V1zM19,5H8c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h11c1.1,0 2,-0.9 2,-2V7c0,-1.1 -0.9,-2 -2,-2zM19,21H8V7h11v14z")

/** 図だけのボタン用アイコン。descは画面読み上げ用で、画面には文字を表示しない */
@Composable
fun Glyph(icon: ImageVector, desc: String, tint: Color = MaterialTheme.colorScheme.primary, size: Dp = 24.dp) {
    // 既定はテーマのオレンジ(primary)。濃い背景の上で見える色にする。オレンジ背景のボタン上は呼び出し側でonPrimaryを指定する
    Icon(icon, desc, Modifier.size(size), tint = tint)
}

/** 図＋短い文字のボタン。設定・メニューなど図だけでは意味が伝わらない操作用。最低48dpの高さ */
@Composable
fun IconLabelButton(onClick: () -> Unit, icon: ImageVector, label: String, modifier: Modifier = Modifier, enabled: Boolean = true, tint: Color = MaterialTheme.colorScheme.onPrimary) {
    val source = rememberPressSource()
    Button(onClick, modifier.heightIn(min = 48.dp).pressScale(source), enabled = enabled, interactionSource = source) {
        Icon(icon, label, Modifier.size(24.dp), tint = tint)
        Text(label, Modifier.padding(start = 8.dp))
    }
}

/** 図＋短い文字のチップ。先頭の図と横の文字で意味を示す */
@Composable
fun IconChip(onClick: () -> Unit, icon: ImageVector, label: String, enabled: Boolean = true) {
    val source = rememberPressSource()
    AssistChip(onClick, { Icon(icon, label, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary); Text(label, Modifier.padding(start = 6.dp)) }, enabled = enabled, interactionSource = source, modifier = Modifier.heightIn(min = 40.dp).pressScale(source))
}

/** スリープタイマー用。月アイコンと分数を大きく表示する */
@Composable
fun SleepChip(onClick: () -> Unit, label: String) {
    val source = rememberPressSource()
    AssistChip(onClick, { Icon(IconMoon, "就寝タイマー", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary); Text(label, Modifier.padding(start = 6.dp), maxLines = 1, softWrap = false) }, interactionSource = source, modifier = Modifier.heightIn(min = 44.dp).widthIn(min = 72.dp).pressScale(source))
}
