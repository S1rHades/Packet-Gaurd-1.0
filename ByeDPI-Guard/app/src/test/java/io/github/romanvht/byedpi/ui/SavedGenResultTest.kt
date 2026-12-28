package io.github.romanvht.byedpi.ui

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SavedGenResultTest {
    @Test
    fun aResultSavedBeforeTheComparisonExistedStillLoads() {
        // 3.0.1 to 3.8.1 saved no "compared".
        val old = """{"command":"-s1","opened":3,"blocked":4,"latencyMs":90,"totalSites":12,"tested":9,"alternatives":[]}"""
        val result = readGenResult(old)
        assertNotNull(result)
        assertEquals("-s1", result!!.command)
        assertEquals(emptyList<GenAlternative>(), result.compared)
    }

    @Test
    fun aResultSavedByThisVersionLoadsUnchanged() {
        val line = GenAlternative("-d1", 4, 4, 80, 100, "new")
        val result = GenResult("-d1", 4, 4, 80, 12, 9, alternatives = listOf(line), compared = listOf(line))
        assertEquals(result, readGenResult(Gson().toJson(result)))
    }

    @Test
    fun anythingElseIsDropped() {
        assertNull(readGenResult("not json"))
        assertNull(readGenResult("""{"a":"-s1","b":3}""")) // field names renamed by R8 (3.0.0 and older)
    }
}
