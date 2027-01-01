package app.auralis

import android.content.*
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

private val categories = listOf("不具合報告", "機能要望", "使い方の質問", "その他の意見・感想")

/** 投稿はGitHub Issuesへ。アプリに秘密トークンは持たせない。下書きは保存する */
@Composable
fun FeedbackPanel() {
    val ctx = LocalContext.current
    val p = remember { ctx.getSharedPreferences("state", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    var category by remember { mutableIntStateOf(p.getInt("fbCategory", 0)) }
    var subject by remember { mutableStateOf(p.getString("fbSubject", "").orEmpty()) }
    var body by remember { mutableStateOf(p.getString("fbBody", "").orEmpty()) }
    var log by remember { mutableStateOf(p.getString("fbLog", "").orEmpty()) }
    var device by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    fun keep() = p.edit().putInt("fbCategory", category).putString("fbSubject", subject).putString("fbBody", body).putString("fbLog", log).apply()

    fun text(): String {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        return "$body\n\n---\nカテゴリ: ${categories[category]}\nAuralis ${info.versionName} (${info.longVersionCode})" +
            (if (device) "\n端末: ${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE}" else "") +
            (if (log.isNotBlank()) "\n\n```\n${log.take(3000)}\n```" else "")
    }
    val title = "[${categories[category]}] $subject"
    fun send() {
        if (Release.FEEDBACK_RELAY.isEmpty()) {
            val url = "${Release.WEB}/issues/new?title=${Uri.encode(title)}&body=${Uri.encode(text().take(5000))}"
            status = runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))); "ブラウザーで内容を確認して送信してください。下書きは残しています" }
                .getOrElse { "ブラウザーを開けません: ${it.message}" }
            return
        }
        status = "送信中…"
        val payload = JSONObject().put("title", title).put("body", text()).toString()
        scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching {
                val c = URL(Release.FEEDBACK_RELAY).openConnection() as HttpURLConnection
                try {
                    c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 15000; c.readTimeout = 30000
                    c.setRequestProperty("Content-Type", "application/json")
                    c.outputStream.use { it.write(payload.toByteArray()) }
                    val code = c.responseCode
                    if (code != 201) runCatching { c.errorStream?.use { it.readBytes() } }
                    else runCatching { c.inputStream?.use { it.readBytes() } }
                    code == 201
                } finally {
                    c.disconnect()
                }
            }.getOrDefault(false) }
            if (ok) { subject = ""; body = ""; log = ""; keep() }
            status = if (ok) "送信しました" else "送信できませんでした。もう一度「内容を確認」から再試行できます"
        }
    }

    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        categories.forEachIndexed { i, name -> FilterChip(category == i, { category = i; keep() }, { Text(name) }, modifier = Modifier.heightIn(min = 40.dp)) }
    }
    OutlinedTextField(subject, { subject = it.take(100); keep() }, Modifier.fillMaxWidth(), label = { Text("件名") }, singleLine = true)
    OutlinedTextField(body, { body = it.take(4000); keep() }, Modifier.fillMaxWidth(), label = { Text("詳しい内容（個人情報は書かないでください）") }, minLines = 3)
    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(device, { device = it }); Text("端末の機種とAndroidの版を添付（任意）") }
    IconLabelButton({ log = p.getString("log", "").orEmpty().take(3000); keep() }, IconFile, "診断ログを添付")
    if (log.isNotEmpty()) OutlinedTextField(
        log,
        { log = it; keep() },
        Modifier.fillMaxWidth().heightIn(max = 160.dp),
        label = { Text("添付するログ（消せば送りません）") },
        trailingIcon = {
            val clearSource = rememberPressSource()
            IconButton({ log = ""; keep() }, Modifier.size(48.dp).pressScale(clearSource), interactionSource = clearSource) {
                Glyph(IconClose, "添付ログをクリア", size = 24.dp)
            }
        }
    )
    Text("送信先: ${Release.WEB}/issues（誰でも読めます）" + if (Release.FEEDBACK_RELAY.isEmpty()) "。送信にはGitHubアカウントが必要です" else "（中継サーバー経由）",
        style = MaterialTheme.typography.bodySmall)
    IconLabelButton({ confirm = true }, IconCheck, "内容を確認", enabled = subject.isNotBlank() && body.isNotBlank())
    if (status.isNotEmpty()) Text(status)
    if (confirm) AlertDialog({ confirm = false }, title = { Text("この内容を公開の場へ送ります") },
        text = { Text("$title\n\n${text()}", Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { IconLabelButton({ confirm = false; send() }, IconCheck, "送信") },
        dismissButton = { IconLabelButton({ confirm = false }, IconClose, "戻る") })
}
