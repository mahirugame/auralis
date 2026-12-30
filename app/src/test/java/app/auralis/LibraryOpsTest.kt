package app.auralis

import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryOpsTest {
    @Test fun keepsDisplayOrder() { assertEquals(listOf("a", "c"), LibraryOps.inDisplayOrder(listOf("a", "b", "c"), linkedSetOf("c", "a"))) }
    @Test fun addDoesNotDuplicate() { assertEquals(listOf("2", "1", "3"), LibraryOps.add(listOf("2", "1"), listOf("1", "3"))) }
    @Test fun removeMany() { assertEquals(listOf("2"), LibraryOps.remove(listOf("1", "2", "3"), setOf("1", "3"))) }
    @Test fun noOverwrite() { assertEquals(false, LibraryOps.canCreate(" 夜 ", setOf("pl:夜"))) }
    @Test fun nextWinsOverShuffle() { assertEquals(listOf(3, 0, 1, 2), LibraryOps.shuffleAfterInsert(intArrayOf(2, 0, 1), 0, 1).toList()) }
    @Test fun insertedSongsFollowCurrent() { assertEquals(listOf(3, 0, 1, 2), LibraryOps.shuffleAfterInsert(intArrayOf(1, 0), 0, 2).toList()) }
    @Test fun emptyQueue() { assertEquals(listOf(0, 1), LibraryOps.shuffleAfterInsert(intArrayOf(), 0, 2).toList()) }
}
