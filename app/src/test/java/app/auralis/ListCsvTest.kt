package app.auralis
import org.junit.Assert.assertEquals
import org.junit.Test
class ListCsvTest {
    private val info = mapOf(
        "12" to Song("12", "One, Two", "A \"B\"", "Alb", "12-1", "one.mp3", "/music/one.mp3"),
        "v34" to Song("v34", "Clip", "動画の音声", "動画", "9-9", "clip.mp4", "/Movies/clip.mp4"),
        "99" to Song("99", "新規", "歌手", "", "0-0", "new.flac", "/music/new.flac")
    )
    private val known: (String) -> Boolean = { it in info }

    @Test fun roundTripMultipleLists() {
        val lists = linkedMapOf("お気に入り曲,まとめ" to listOf("12", "v34"), "d" to listOf("99"))
        val text = ListCsv.exportText(lists) { info[it] }
        val r = ListCsv.importInto(emptyMap(), text, known)
        assertEquals(lists, r.lists)
        assertEquals(listOf("お気に入り曲,まとめ", "d"), r.created)
        assertEquals(3, r.importedRows); assertEquals(3, r.addedToNew); assertEquals(0, r.skippedRows)
    }
    @Test fun appendsToExistingWithoutReorderingOrDeleting() {
        val existing = linkedMapOf("d" to listOf("12", "v34"))
        val text = "list,title,artist,album,file,path,id\nd,新規,,,,,99\nd,One,,,,,12\nd,未知,,,,,55\n"
        val r = ListCsv.importInto(existing, text, known)
        // 既存の並びはそのまま、新しい曲だけ末尾に追加。重複とライブラリに無い曲は入れない
        assertEquals(listOf("12", "v34", "99"), r.lists["d"])
        assertEquals(1, r.addedToExisting); assertEquals(0, r.addedToNew)
        assertEquals(2, r.importedRows); assertEquals(1, r.skippedRows)
    }
    @Test fun createsNewListAndSkipsEmptyOnes() {
        val text = "list,title,artist,album,file,path,id\n新しい,,,,,,12\n空リスト,,,,,,55\n,名前なし,,,,,99\n"
        val r = ListCsv.importInto(emptyMap(), text, known)
        assertEquals(mapOf("新しい" to listOf("12")), r.lists)
        assertEquals(listOf("新しい"), r.created)
        assertEquals(1, r.importedRows); assertEquals(2, r.skippedRows)
    }
    @Test fun headerOrderAndNoHeader() {
        val r = ListCsv.importInto(emptyMap(), "id,list,title\n12,並び替え,曲\n", known)
        assertEquals(mapOf("並び替え" to listOf("12")), r.lists)
        val r2 = ListCsv.importInto(emptyMap(), "見出しなしリスト,曲名,歌手,,a.mp3,/a.mp3,99\n", known)
        assertEquals(mapOf("見出しなしリスト" to listOf("99")), r2.lists)
    }
    @Test fun emptyInputKeepsExisting() {
        val existing = mapOf("d" to listOf("12"))
        assertEquals(existing, ListCsv.importInto(existing, "", known).lists)
        assertEquals(existing, ListCsv.importInto(existing, "list,id\n\n", known).lists)
        assertEquals(0, ListCsv.importInto(existing, "list,id\n\n", known).importedRows)
    }
    @Test fun unknownSongIsNotRegistered() {
        val r = ListCsv.importInto(emptyMap(), "list,id\nx,777\n", known)
        assertEquals(emptyMap<String, List<String>>(), r.lists)
        assertEquals(1, r.skippedRows)
    }
    @Test fun parsesQuotedMultiline() {
        val rows = ListCsv.parse("a,\"b\nc\",d\r\n1,\"x\"\"y\",3\n")
        assertEquals(listOf(listOf("a", "b\nc", "d"), listOf("1", "x\"y", "3")), rows)
    }
    // ---- pl: プレフィックスの回帰テスト（0.3.2-beta）----
    @Test fun prefixedNameIsCleanedOnImport() {
        val r = ListCsv.importInto(emptyMap(), "list,title,artist,album,file,path,id\npl:夜の曲,,,,,,12\n", known)
        assertEquals(mapOf("夜の曲" to listOf("12")), r.lists)
        assertEquals(listOf("夜の曲"), r.created)
        val r2 = ListCsv.importInto(emptyMap(), "list,id\npl:pl:二重,12\n", known)
        assertEquals(mapOf("二重" to listOf("12")), r2.lists)
    }
    @Test fun prefixedExportDoesNotLeakPrefix() {
        // 保存キー（pl:付き）をそのまま渡してもCSVのlist列にpl:が入らない
        val text = ListCsv.exportText(linkedMapOf("pl:夜の曲" to listOf("12"))) { info[it] }
        assertEquals(false, text.contains("pl:"))
        val r = ListCsv.importInto(emptyMap(), text, known)
        assertEquals(mapOf("夜の曲" to listOf("12")), r.lists)
    }
    @Test fun prefixedExistingIsCleanedWithoutLosingSongs() {
        val existing = mapOf("pl:夜の曲" to listOf("12"))
        val r = ListCsv.importInto(existing, "list,id\n夜の曲,99\n", known)
        assertEquals(listOf("12", "99"), r.lists["夜の曲"])
        assertEquals(1, r.addedToExisting); assertEquals(0, r.addedToNew)
        // 取り込みが無くても既存データの名前だけは直る（曲はそのまま）
        assertEquals(mapOf("夜の曲" to listOf("12")), ListCsv.importInto(existing, "", known).lists)
    }
    @Test fun displayNameAndKeyFor() {
        assertEquals("夜", LibraryOps.displayName("pl:夜"))
        assertEquals("夜", LibraryOps.displayName("pl:pl:夜"))
        assertEquals("夜", LibraryOps.displayName("夜"))
        assertEquals("", LibraryOps.displayName("pl:"))
        assertEquals("pl:夜", LibraryOps.keyFor("夜"))
        assertEquals("pl:夜", LibraryOps.keyFor("pl:夜"))
        assertEquals("pl:夜", LibraryOps.keyFor("pl:pl:夜"))
        assertEquals(false, LibraryOps.canCreate("pl:夜", setOf("pl:夜")))
        assertEquals(false, LibraryOps.canCreate("pl:", setOf()))
        assertEquals(true, LibraryOps.canCreate("新しい", setOf("pl:夜")))
    }
}
