package io.github.romanvht.byedpi.utility

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InputStream

/** Whether a site "opens" is decided by whether its page really arrives. */
class SiteBodyTest {
    private val kb = 1024L

    /** Sends [size] bytes, up to [chunk] at a time, then ends, or fails when [cut]. */
    private class Page(private val size: Long, private val cut: Boolean = false, private val chunk: Int = 8192) : InputStream() {
        var sent = 0L
        override fun read(): Int = error("not used")
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (sent >= size) return if (cut) throw IOException("Connection reset") else -1
            val n = minOf(len.toLong(), chunk.toLong(), size - sent).toInt()
            sent += n
            return n
        }
    }

    private fun arrived(page: InputStream?, declared: Long, max: Long = 1024 * kb, deadline: Long = Long.MAX_VALUE, clock: () -> Long = { 0L }) =
        runBlocking { bodyArrived(page, declared, max, deadline, clock) }

    @Test
    fun aWholePageArrives() {
        assertTrue(arrived(Page(40 * kb), declared = 40 * kb))
        assertTrue(arrived(Page(40 * kb), declared = -1))
        assertTrue(arrived(null, declared = -1)) // an answer without a body
    }

    @Test
    fun aPageThatEndsBeforeItsDeclaredSizeDidNotArrive() {
        assertFalse(arrived(Page(16 * kb), declared = 40 * kb))
    }

    @Test
    fun aPageOfUnknownSizeThatIsCutOffDidNotArrive() {
        assertFalse(arrived(Page(16 * kb, cut = true), declared = -1))
    }

    @Test
    fun onlyTheFirstPartOfABigPageIsDownloaded() {
        val page = Page(500 * kb)
        assertTrue(arrived(page, declared = 500 * kb, max = 64 * kb))
        assertEquals(64 * kb, page.sent)
    }

    @Test
    fun aPageThatTricklesInPastTheTimeLimitDidNotArrive() {
        var now = 0L
        val page = Page(1024 * kb, chunk = 1024) // 1 KB a second
        assertFalse(arrived(page, declared = 1024 * kb, deadline = 20, clock = { now++ }))
        assertTrue("stopped after ${page.sent} bytes", page.sent <= 21 * kb)
    }
}
