package pub.izumi.ezcr.coverage

import com.intellij.util.xmlb.XmlSerializer
import org.junit.Assert.*
import org.junit.Test

class CoverageHistoryTest {
    @Test fun isolatesProjectsAndRevisionsAndKeepsHitsAfterReload() {
        val history = CoverageHistory()
        val epoch = history.capture(setOf("a", "b"))
        history.merge(listOf(
            CoverageHistory.Sample("a", epoch.getValue("a"), "A.java", "hash1", mapOf(4 to CoverageLine.EXECUTED, 6 to CoverageLine.MISSED)),
            CoverageHistory.Sample("b", epoch.getValue("b"), "A.java", "hash1", mapOf(4 to CoverageLine.MISSED))
        ))
        val xml = XmlSerializer.serialize(history.state)
        val reopened = CoverageHistory()
        reopened.loadState(XmlSerializer.deserialize(xml, CoverageHistory.Data::class.java))
        val next = reopened.capture(setOf("a")).getValue("a")
        reopened.merge(listOf(CoverageHistory.Sample("a", next, "A.java", "hash1",
            mapOf(4 to CoverageLine.MISSED, 6 to CoverageLine.EXECUTED))))
        assertEquals(mapOf(4 to CoverageLine.EXECUTED, 6 to CoverageLine.EXECUTED), reopened.get("a", "A.java", "hash1"))
        assertEquals(mapOf(4 to CoverageLine.MISSED), reopened.get("b", "A.java", "hash1"))
        assertNull(reopened.get("a", "A.java", "edited"))
    }

    @Test fun clearingFencesOldDebugSessionsEvenAfterRestarting() {
        val h = CoverageHistory()
        val capture = h.capture(setOf("a", "b"))
        val old = CoverageHistory.Sample("a", capture.getValue("a"), "A.java", "hash", mapOf(2 to CoverageLine.EXECUTED))
        h.merge(listOf(old, old.copy(scope = "b", epoch = capture.getValue("b"))))
        h.clear("a", deleted = false)
        assertTrue(h.isPaused("a"))
        assertFalse(h.hasData("a"))
        assertTrue(h.hasData("b"))
        h.resume("a")
        h.merge(listOf(old))
        assertFalse(h.hasData("a"))
        val next = h.capture(setOf("a")).getValue("a")
        h.merge(listOf(old.copy(epoch = next)))
        assertTrue(h.hasData("a"))
        h.clear("a", deleted = true)
        h.merge(listOf(old.copy(epoch = next)))
        assertFalse(h.isPaused("a"))
        assertFalse(h.hasData("a"))
        assertTrue(h.hasData("b"))
    }
}
