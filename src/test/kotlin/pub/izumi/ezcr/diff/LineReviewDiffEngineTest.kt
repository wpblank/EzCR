package pub.izumi.ezcr.diff

import pub.izumi.ezcr.model.ReviewBaseline
import pub.izumi.ezcr.model.FileChangeType
import pub.izumi.ezcr.model.HunkKind
import pub.izumi.ezcr.model.LineDiffState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LineReviewDiffEngineTest {

    @Test
    fun `logical line splitting handles trailing newline and CRLF without phantom lines`() {
        assertEquals(emptyList<String>(), LineReviewDiffEngine.splitLogicalLines(""))
        assertEquals(listOf(""), LineReviewDiffEngine.splitLogicalLines("\n"))
        assertEquals(listOf("a", "b"), LineReviewDiffEngine.splitLogicalLines("a\nb"))
        assertEquals(listOf("a", "b"), LineReviewDiffEngine.splitLogicalLines("a\nb\n"))
        assertEquals(listOf("a", "b", ""), LineReviewDiffEngine.splitLogicalLines("a\nb\n\n"))
        assertEquals(listOf("a", "b"), LineReviewDiffEngine.splitLogicalLines("a\r\nb\r\n"))

        // CRLF vs LF should produce zero false diff hunks
        val hunks = LineReviewDiffEngine.computeHunks("line1\nline2\n", "line1\r\nline2\r\n")
        assertTrue(hunks.isEmpty())
    }

    @Test
    fun `three line states distinguish baseline unreviewed and reviewed lines`() {
        val base = """
            package demo
            class Calculator {
                fun add(a: Int, b: Int): Int {
                    return a + b
                }
            }
        """.trimIndent() + "\n"

        val current = """
            package demo
            class Calculator {
                fun add(a: Int, b: Int): Int {
                    val sum = a + b
                    return sum
                }
            }
        """.trimIndent() + "\n"

        val initial = LineReviewDiffEngine.buildSnapshot(
            repoRootPath = "/repo",
            relativePath = "src/Calculator.kt",
            changeType = FileChangeType.MODIFIED,
            baseline = ReviewBaseline("origin/master"),
            baseRevision = "abcdef123456",
            baseText = base,
            currentText = current,
            reviewedLineKeys = emptySet(),
            reviewedDeletionKeys = emptySet()
        )

        // Lines 0, 1, 2, 5, 6 are unchanged baseline; lines 3 and 4 are changed & unreviewed
        assertEquals(LineDiffState.BASELINE, initial.stateForLine(0))
        assertEquals(LineDiffState.BASELINE, initial.stateForLine(2))
        assertEquals(LineDiffState.CHANGED_UNREVIEWED, initial.stateForLine(3))
        assertEquals(LineDiffState.CHANGED_UNREVIEWED, initial.stateForLine(4))
        assertEquals(LineDiffState.BASELINE, initial.stateForLine(5))
        assertEquals(2, initial.totalReviewableUnits)
        assertEquals(0, initial.reviewedUnits)
        assertFalse(initial.isFullyReviewed)

        // Mark only line 3 (`val sum = a + b`) as Reviewed
        val line3Key = initial.hunks.single().currentLineKeys.getValue(3).serialize()
        val partial = LineReviewDiffEngine.buildSnapshot(
            repoRootPath = "/repo",
            relativePath = "src/Calculator.kt",
            changeType = FileChangeType.MODIFIED,
            baseline = ReviewBaseline("origin/master"),
            baseRevision = "abcdef123456",
            baseText = base,
            currentText = current,
            reviewedLineKeys = setOf(line3Key),
            reviewedDeletionKeys = emptySet()
        )

        assertEquals(LineDiffState.CHANGED_REVIEWED, partial.stateForLine(3))
        assertEquals(LineDiffState.CHANGED_UNREVIEWED, partial.stateForLine(4))
        assertEquals(1, partial.reviewedUnits)
        assertEquals(1, partial.unreviewedUnits)
    }

    @Test
    fun `inserting or deleting lines above reviewed hunk preserves reviewed status`() {
        val base = (0 until 20).joinToString("\n") { "base_line_$it" }
        val currBeforeEdit = base.lines().toMutableList().apply {
            this[15] = "reviewed_change_A"
            this.add(16, "reviewed_change_B")
        }.joinToString("\n")

        val snap1 = LineReviewDiffEngine.buildSnapshot(
            repoRootPath = "/repo",
            relativePath = "Service.kt",
            changeType = FileChangeType.MODIFIED,
            baseline = ReviewBaseline("origin/master"),
            baseRevision = "1111111",
            baseText = base,
            currentText = currBeforeEdit,
            reviewedLineKeys = emptySet(),
            reviewedDeletionKeys = emptySet()
        )
        val reviewedKeys = snap1.hunks.single().currentLineKeys.values.map { it.serialize() }.toSet()
        assertEquals(2, reviewedKeys.size)

        // Now insert 5 brand new lines near top of file (at line 2)!
        // Previously reviewed lines at 15..16 now shift down to 20..21!
        val currAfterTopInsert = currBeforeEdit.lines().toMutableList().apply {
            addAll(2, listOf("new_top_1", "new_top_2", "new_top_3", "new_top_4", "new_top_5"))
        }.joinToString("\n")

        val snap2 = LineReviewDiffEngine.buildSnapshot(
            repoRootPath = "/repo",
            relativePath = "Service.kt",
            changeType = FileChangeType.MODIFIED,
            baseline = ReviewBaseline("origin/master"),
            baseRevision = "1111111",
            baseText = base,
            currentText = currAfterTopInsert,
            reviewedLineKeys = reviewedKeys,
            reviewedDeletionKeys = emptySet()
        )

        // Top inserted lines 2..6 are Unreviewed
        for (l in 2..6) {
            assertEquals(LineDiffState.CHANGED_UNREVIEWED, snap2.stateForLine(l))
        }
        // Shifted lines 20..21 remain Reviewed!
        assertEquals(LineDiffState.CHANGED_REVIEWED, snap2.stateForLine(20))
        assertEquals(LineDiffState.CHANGED_REVIEWED, snap2.stateForLine(21))
    }

    @Test
    fun `modifying a reviewed line resets it to unreviewed while sibling lines stay reviewed`() {
        val base = "header\nold_body\nfooter\n"
        val currV1 = "header\nstep_one()\nstep_two()\nfooter\n"

        val hunksV1 = LineReviewDiffEngine.computeHunks(base, currV1)
        val allReviewedKeys = hunksV1.single().currentLineKeys.values.map { it.serialize() }.toSet()

        // User edits `step_two()` -> `step_two_fixed()`, leaving `step_one()` untouched
        val currV2 = "header\nstep_one()\nstep_two_fixed()\nfooter\n"
        val snapV2 = LineReviewDiffEngine.buildSnapshot(
            repoRootPath = "/repo",
            relativePath = "Flow.kt",
            changeType = FileChangeType.MODIFIED,
            baseline = ReviewBaseline("origin/master"),
            baseRevision = "2222222",
            baseText = base,
            currentText = currV2,
            reviewedLineKeys = allReviewedKeys,
            reviewedDeletionKeys = emptySet()
        )

        assertEquals(LineDiffState.BASELINE, snapV2.stateForLine(0))
        assertEquals(LineDiffState.CHANGED_REVIEWED, snapV2.stateForLine(1))    // `step_one()` stayed Reviewed!
        assertEquals(LineDiffState.CHANGED_UNREVIEWED, snapV2.stateForLine(2))  // `step_two_fixed()` reset!
        assertEquals(LineDiffState.BASELINE, snapV2.stateForLine(3))
    }

    @Test
    fun `duplicate lines within a single hunk are tracked independently by occurrence index`() {
        val base = "fun demo() {\n}\n"
        val curr = "fun demo() {\n    if (a) {\n        if (b) {\n        }\n    }\n    if (c) {\n        }\n}\n"
        // Notice "        }" appears twice in the added hunk!
        val snap0 = LineReviewDiffEngine.buildSnapshot(
            repoRootPath = "/repo",
            relativePath = "Dup.kt",
            changeType = FileChangeType.MODIFIED,
            baseline = ReviewBaseline("origin/master"),
            baseRevision = "3333333",
            baseText = base,
            currentText = curr,
            reviewedLineKeys = emptySet(),
            reviewedDeletionKeys = emptySet()
        )

        val hunk = snap0.hunks.single()
        val firstCloseBraceKey = hunk.currentLineKeys.getValue(3).serialize()
        val secondCloseBraceKey = hunk.currentLineKeys.getValue(6).serialize()
        assertFalse(firstCloseBraceKey == secondCloseBraceKey)

        val snap1 = LineReviewDiffEngine.buildSnapshot(
            repoRootPath = "/repo",
            relativePath = "Dup.kt",
            changeType = FileChangeType.MODIFIED,
            baseline = ReviewBaseline("origin/master"),
            baseRevision = "3333333",
            baseText = base,
            currentText = curr,
            reviewedLineKeys = setOf(firstCloseBraceKey),
            reviewedDeletionKeys = emptySet()
        )
        assertEquals(LineDiffState.CHANGED_REVIEWED, snap1.stateForLine(3))
        assertEquals(LineDiffState.CHANGED_UNREVIEWED, snap1.stateForLine(6))
    }

    @Test
    fun `pure deletion hunk and navigation work accurately`() {
        val base = "l0\ndel1\ndel2\nl1\nl2\nold3\nl4\n"
        val curr = "l0\nl1\nl2\nnew3\nl4\n"

        val snap = LineReviewDiffEngine.buildSnapshot(
            repoRootPath = "/repo",
            relativePath = "Del.kt",
            changeType = FileChangeType.MODIFIED,
            baseline = ReviewBaseline("origin/master"),
            baseRevision = "4444444",
            baseText = base,
            currentText = curr,
            reviewedLineKeys = emptySet(),
            reviewedDeletionKeys = emptySet()
        )

        assertEquals(2, snap.hunks.size)
        assertEquals(HunkKind.DELETED, snap.hunks[0].kind)
        assertEquals(HunkKind.MODIFIED, snap.hunks[1].kind)
        assertEquals(2, snap.totalReviewableUnits)

        // Navigation jumps from top -> line 1 (deletion anchor) -> line 3 (modified line) -> null
        assertEquals(1, snap.nextUnreviewedLine(0))
        assertEquals(3, snap.nextUnreviewedLine(1))
        assertNull(snap.nextUnreviewedLine(3))
        assertEquals(1, snap.prevUnreviewedLine(3))
    }

    @Test
    fun `a deletion belongs only to a selection touching either edge`() {
        val snapshot = LineReviewDiffEngine.buildSnapshot(
            repoRootPath = "/repo", relativePath = "review.txt",
            baseline = ReviewBaseline("main"), baseRevision = "abcd", changeType = FileChangeType.MODIFIED,
            baseText = "a\nb\nc\nremoved\nd\ne\nf", currentText = "a\nb\nc\nd\ne\nf",
            reviewedLineKeys = emptySet(), reviewedDeletionKeys = emptySet()
        )
        val key = snapshot.hunks.single().deletionKey!!.serialize()
        val reviewed = snapshot.copy(deletedHunkReviewed = mapOf(key to true))
        for (selection in listOf(setOf(2), setOf(3), setOf(2, 3))) {
            assertEquals(listOf(key), snapshot.selectedDeletionKeys(selection).toList())
            assertTrue(snapshot.hasSelectedChanges(selection, LineDiffState.CHANGED_UNREVIEWED))
            assertFalse(snapshot.hasSelectedChanges(selection, LineDiffState.CHANGED_REVIEWED))
            assertTrue(reviewed.hasSelectedChanges(selection, LineDiffState.CHANGED_REVIEWED))
        }
        for (gap in listOf(setOf(0, 5), emptySet())) {
            assertFalse(snapshot.hasSelectedChanges(gap))
            assertFalse(reviewed.hasSelectedChanges(gap))
        }
    }

    @Test
    fun `migration preserves exact deletions first and leaves ambiguous duplicates unreviewed`() {
        val hunks = LineReviewDiffEngine.computeHunks(
            "a\nrepeat\nb\nc\nrepeat\nd\ne\nunique\nf", "a\nb\nc\nd\ne\nf"
        )
        val (first, second, unique) = hunks.map { it.deletionKey!! }
        val exact = second.serialize()
        val shifted = first.copy(hunkBaseStartLine = 100).serialize()
        val shiftedUnique = unique.copy(hunkBaseStartLine = 101).serialize()
        fun migrate(vararg previous: String) = LineReviewDiffEngine.migrateKeysOnBaseChange(
            emptySet(), previous.toSet(), hunks
        ).second

        assertEquals(setOf(exact, unique.serialize()), migrate(exact, shiftedUnique))
        assertEquals(setOf(unique.serialize()), migrate(shifted, shiftedUnique))
        assertEquals(setOf(first.serialize(), exact), migrate(exact, shifted))
    }

    @Test
    fun `migrateKeysOnBaseChange preserves reviewed lines across upstream rebase`() {
        val oldBase = "a\nb\nold_target\nc\n"
        val oldCurr = "a\nb\nnew_target_1\nnew_target_2\nc\n"
        val oldHunks = LineReviewDiffEngine.computeHunks(oldBase, oldCurr)
        val reviewedFirst = setOf(oldHunks.single().currentLineKeys.getValue(2).serialize())

        // Simulate rebasing onto newer origin/master that inserted 10 upstream lines at the top
        val upstreamPrefix = (0 until 10).joinToString("\n") { "upstream_$it" }
        val newBase = "$upstreamPrefix\n$oldBase"
        val newCurr = "$upstreamPrefix\n$oldCurr"
        val newHunks = LineReviewDiffEngine.computeHunks(newBase, newCurr)

        val (migratedLines, _) = LineReviewDiffEngine.migrateKeysOnBaseChange(
            previousReviewedLineKeys = reviewedFirst,
            previousReviewedDeletionKeys = emptySet(),
            newHunks = newHunks
        )

        val postRebaseSnap = LineReviewDiffEngine.buildSnapshot(
            repoRootPath = "/repo",
            relativePath = "Rebased.kt",
            changeType = FileChangeType.MODIFIED,
            baseline = ReviewBaseline("origin/master"),
            baseRevision = "5555555",
            baseText = newBase,
            currentText = newCurr,
            reviewedLineKeys = migratedLines,
            reviewedDeletionKeys = emptySet()
        )

        // Line 12 (`new_target_1`) preserved its Reviewed status, while line 13 (`new_target_2`) stayed Unreviewed!
        assertEquals(LineDiffState.CHANGED_REVIEWED, postRebaseSnap.stateForLine(12))
        assertEquals(LineDiffState.CHANGED_UNREVIEWED, postRebaseSnap.stateForLine(13))
    }
}
