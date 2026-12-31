package app.auralis

/**
 * マイリスト（カスタムリスト）をCSVで入出力する。
 *
 * マイリストはアプリ内部では SharedPreferences のキー `pl:<リスト名>` に、
 * 所属曲のIDをカンマ区切りで並べた文字列として保存されている
 * （お気に入りは `fav`、履歴は `history` という別のキー）。
 * 本ファイルはその `pl:` の中身だけをCSV形式に変換する。
 *
 * 形式: 1行目が見出し（list,title,artist,album,file,path,id）。
 *   list   リスト名（`pl:` を除いた名前）。複数リストを1ファイルにまとめられる
 *   title  曲名（書き出し時の情報。取り込みでは使わない）
 *   artist アーティスト名（同上）
 *   album  アルバム名（同上）
 *   file   表示名（同上）
 *   path   ファイルの場所（MediaStoreのDATA。同上）
 *   id     曲を特定する識別子。取り込みはこの値で曲を決める
 *          （MediaStoreのID＝数字文字列、動画は"v"接頭辞付き、外部ファイルはURI）
 *
 * 取り込み規則（既存リスト・既存曲を壊さない）:
 *   - 同名のリストが既にあれば、その末尾に新しい曲だけを追加する（既存の曲・順序はそのまま）。
 *     リストを上書き・置き換えたり、CSVに無い曲を削除したりはしない。
 *   - 新しい名前のリストは新規作成する（空のリストは作らない。曲が1曲も無い名前は飛ばす）。
 *   - id が空、または現在のライブラリに無い曲の行は飛ばす（曲の新規登録はしない）。
 *   - リスト名が空の行は飛ばす。
 * 取り込み時は見出し行で列の並びを判断する（列の順序が違っても読み込める）。
 * 見出しが無いファイルは「list,title,artist,album,file,path,id」の順で読み、1行目もデータとして扱う。
 */
object ListCsv {
    val header = listOf("list", "title", "artist", "album", "file", "path", "id")

    private fun esc(s: String): String =
        if (s.any { it == '"' || it == ',' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s

    /**
     * リスト名 → 曲ID列 をCSVテキストにする。
     * 曲の表示情報は [info]（id → Song）から引く。ライブラリに無い曲は曲名等を空欄にする。
     */
    fun exportText(lists: Map<String, List<String>>, info: (String) -> Song?): String = buildString {
        append(header.joinToString(","))
        for ((name, ids) in lists) {
            val cleanName = LibraryOps.displayName(name)
            for (id in ids) {
                val s = info(id)
                append("\r\n")
                append(listOf(cleanName, s?.title ?: "", s?.artist ?: "", s?.album ?: "", s?.file ?: "", s?.path ?: "", id).joinToString(",") { esc(it) })
            }
        }
        append("\r\n")
    }

    /** CSVテキストを1行ずつのフィールドに分ける（引用符・カンマ・改行を含むフィールドに対応） */
    fun parse(text: String): List<List<String>> {
        val rows = ArrayList<List<String>>()
        val row = ArrayList<String>()
        val field = StringBuilder()
        var quoted = false
        var i = 0
        fun endField() { row.add(field.toString()); field.setLength(0) }
        fun endRow() { endField(); rows.add(ArrayList(row)); row.clear() }
        while (i < text.length) {
            val c = text[i]
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') { field.append('"'); i += 2 } else { quoted = false; i++ }
                } else { field.append(c); i++ }
            } else when (c) {
                '"' -> if (field.isEmpty()) { quoted = true; i++ } else { field.append(c); i++ }
                ',' -> { endField(); i++ }
                '\r' -> { if (i + 1 < text.length && text[i + 1] == '\n') i++; endRow(); i++ }
                '\n' -> { endRow(); i++ }
                else -> { field.append(c); i++ }
            }
        }
        if (quoted) endRow() else if (field.isNotEmpty() || row.isNotEmpty()) endRow()
        return rows.filter { it.any { f -> f.isNotEmpty() } }
    }

    private fun columnIndex(head: List<String>, name: String): Int =
        head.indexOfFirst { it.trim().trim('"').lowercase() == name.lowercase() }

    data class Result(
        /** 反映後の全リスト（リスト名 → 曲ID列）。既存リストは元の順序のまま */
        val lists: Map<String, List<String>>,
        /** 新しく作ったリスト名 */
        val created: List<String>,
        /** 既存リストへ追加した曲数（リストごと） */
        val addedToExisting: Int,
        /** 新規リストに入れた曲数 */
        val addedToNew: Int,
        /** データ行のうち取り込めた行数 */
        val importedRows: Int,
        /** idが空／ライブラリに無い／リスト名が空で飛ばした行数 */
        val skippedRows: Int
    )

    /**
     * CSVを既存リストへ反映した結果を返す。
     * [exists] は「そのIDの曲が現在のライブラリにあるか」を返す判定。
     */
    fun importInto(existing: Map<String, List<String>>, text: String, exists: (String) -> Boolean): Result {
        // 既存リスト名にも pl: が残っている旧データがあれば表示名側にそろえる（曲は失わない）
        val cleanedExisting = LinkedHashMap<String, MutableList<String>>()
        for ((name, ids) in existing) {
            val clean = LibraryOps.displayName(name)
            val cur = cleanedExisting[clean]
            if (cur == null) cleanedExisting[clean] = ids.toMutableList()
            else for (id in ids) if (id !in cur) cur.add(id)
        }
        val rows = parse(text)
        if (rows.isEmpty()) return Result(cleanedExisting, emptyList(), 0, 0, 0, 0)
        val first = rows.first()
        val hasHeader = columnIndex(first, "list") >= 0 || columnIndex(first, "id") >= 0
        val idx = if (hasHeader) header.associateWith { columnIndex(first, it) } else header.mapIndexed { i, n -> n to i }.toMap()
        val out = LinkedHashMap<String, MutableList<String>>()
        for ((name, ids) in cleanedExisting) out[name] = ids
        val created = ArrayList<String>()
        var addedExisting = 0
        var addedNew = 0
        var imported = 0
        var skipped = 0
        for (r in if (hasHeader) rows.drop(1) else rows) {
            fun col(name: String): String {
                val c = idx.getValue(name)
                return if (c in r.indices) r[c].trim() else ""
            }
            val name = LibraryOps.displayName(col("list"))
            val id = col("id")
            if (name.isEmpty() || id.isEmpty() || !exists(id)) { skipped++; continue }
            imported++
            var cur = out[name]
            val isNewList = cur == null
            if (isNewList) { cur = mutableListOf(); out[name] = cur; created.add(name) }
            if (id !in cur) {
                cur.add(id)
                // 今回作ったリストへの追加と、もとからあるリストへの追加を分けて数える
                if (isNewList || name in created) addedNew++ else addedExisting++
            }
        }
        return Result(out, created, addedExisting, addedNew, imported, skipped)
    }
}
