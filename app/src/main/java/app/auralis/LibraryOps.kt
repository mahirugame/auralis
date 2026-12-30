package app.auralis

/** 画面や保存形式に依存しないライブラリ操作。IDのカンマ区切り保存(fav, pl:名前)はそのまま使う */
object LibraryOps {
    fun parse(s: String?) = s.orEmpty().split(",").filter { it.isNotEmpty() }
    /** 選んだ順ではなく表示順に並べる */
    fun inDisplayOrder(shown: List<String>, selected: Set<String>) = shown.filter { it in selected }.distinct()
    /** 既存の並びを保ち、未登録の曲だけ末尾に足す(お気に入りとプレイリスト共通) */
    fun add(current: List<String>, ids: List<String>) = (current + ids).distinct()
    fun remove(current: List<String>, ids: Set<String>) = current.filter { it !in ids }
    /** 新規作成できる名前か。既存のプレイリストは上書きしない */
    fun canCreate(name: String, keys: Set<String>) = name.isNotBlank() && "pl:${name.trim()}" !in keys
    /**
     * 「次に再生」後のシャッフル順。order は挿入前の再生順(タイムライン番号)。
     * current の直後へ count 曲を挿入した場合、再生順でも現在曲の直後に置く。
     */
    fun shuffleAfterInsert(order: IntArray, current: Int, count: Int): IntArray {
        if (order.isEmpty()) return IntArray(count) { it }
        val shifted = order.map { if (it > current) it + count else it }.toMutableList()
        shifted.addAll(shifted.indexOf(current) + 1, (1..count).map { current + it })
        return shifted.toIntArray()
    }
}
