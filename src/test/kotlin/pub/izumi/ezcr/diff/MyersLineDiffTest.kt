package pub.izumi.ezcr.diff

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MyersLineDiffTest {

    @Test
    fun `identical inputs produce zero diff ranges`() {
        val lines = listOf("package demo", "", "class App {", "    fun run() = 42", "}")
        assertTrue(MyersLineDiff.diff(lines, lines).isEmpty())
        assertTrue(MyersLineDiff.diff(emptyList(), emptyList()).isEmpty())
    }

    @Test
    fun `empty base produces single added range`() {
        val curr = listOf("val a = 1", "val b = 2", "val c = 3")
        val ranges = MyersLineDiff.diff(emptyList(), curr)
        assertEquals(listOf(RawDiffRange(0, 0, 0, 3)), ranges)
    }

    @Test
    fun `empty current produces single deleted range`() {
        val base = listOf("val a = 1", "val b = 2")
        val ranges = MyersLineDiff.diff(base, emptyList())
        assertEquals(listOf(RawDiffRange(0, 2, 0, 0)), ranges)
    }

    @Test
    fun `multiple separated hunks with insertions modifications and deletions`() {
        val base = listOf(
            "line0",
            "line1",
            "old2",
            "line3",
            "line4",
            "del5",
            "del6",
            "line7",
            "line8"
        )
        val curr = listOf(
            "ins_top",
            "line0",
            "line1",
            "new2_a",
            "new2_b",
            "line3",
            "line4",
            "line7",
            "line8",
            "ins_bottom"
        )

        val ranges = MyersLineDiff.diff(base, curr)
        assertEquals(
            listOf(
                RawDiffRange(0, 0, 0, 1),   // inserted ins_top at top
                RawDiffRange(2, 3, 3, 5),   // old2 -> new2_a, new2_b
                RawDiffRange(5, 7, 7, 7),   // deleted del5, del6
                RawDiffRange(9, 9, 9, 10)   // inserted ins_bottom at end
            ),
            ranges
        )
    }

    @Test
    fun `ignoreTrimWhitespace option controls whitespace-only changes`() {
        val base = listOf("fun greet() {", "    println(\"hi\")", "}")
        val curr = listOf("fun greet() {", "        println(\"hi\")   ", "}")

        assertEquals(1, MyersLineDiff.diff(base, curr, ignoreTrimWhitespace = false).size)
        assertTrue(MyersLineDiff.diff(base, curr, ignoreTrimWhitespace = true).isEmpty())
    }

    @Test
    fun `large 2500 line file diffs quickly and accurately`() {
        val base = (0 until 2500).map { "val item$it = $it" }
        val curr = base.toMutableList().apply {
            this[100] = "val item100 = 9999"
            this.add(1500, "val insertedLine = true")
        }

        val ranges = MyersLineDiff.diff(base, curr)
        assertEquals(2, ranges.size)
        assertEquals(RawDiffRange(100, 101, 100, 101), ranges[0])
        assertEquals(RawDiffRange(1500, 1500, 1500, 1501), ranges[1])
    }
}
