package io.github.romanvht.byedpi.utility

import io.github.romanvht.byedpi.data.DomainList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class DomainListAddTest {
    private val youtube = DomainList("youtube", "Youtube", listOf("youtube.com"), isBuiltIn = true)
    private val mine = DomainList("mine", "Mine", listOf("a.com"))

    @Test
    fun aNewListIsAddedAfterTheOthers() {
        val lists = DomainListUtils.withNewList(listOf(youtube, mine), "My Work", listOf("b.com"))
        assertEquals(listOf(youtube, mine, DomainList("my_work", "My Work", listOf("b.com"))), lists)
    }

    @Test
    fun aNameAlreadyInUseIsRefused() {
        assertNull(DomainListUtils.withNewList(listOf(youtube, mine), "Mine", listOf("b.com")))
    }

    @Test
    fun aDeletedBuiltInListComesBackWithTheNewSites() {
        val lists = DomainListUtils.withNewList(listOf(youtube.copy(isDeleted = true, isActive = false)), "YouTube", listOf("b.com"))
        assertEquals(listOf(DomainList("youtube", "YouTube", listOf("b.com"), isBuiltIn = true, isModified = true)), lists)
    }

    @Test
    fun nothingIsAddedWhenTheStoredListsCannotBeRead() {
        // Saving then would replace every list in the damaged file with just the new one.
        assertThrows(IOException::class.java) { DomainListUtils.withNewList(null, "Mine", listOf("b.com")) }
    }
}
