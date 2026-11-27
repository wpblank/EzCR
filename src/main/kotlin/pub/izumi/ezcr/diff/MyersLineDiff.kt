package pub.izumi.ezcr.diff

/**
 * Raw contiguous edit range produced by Myers line diff:
 * `base[baseStart until baseEnd]` was replaced by `current[currentStart until currentEnd]`.
 */
data class RawDiffRange(
    val baseStart: Int,
    val baseEnd: Int,
    val currentStart: Int,
    val currentEnd: Int
)

/**
 * Fast, deterministic Eugene Myers O((N+M)D) line diff algorithm with common prefix/suffix trimming
 * and safe large-edit fallback. Pure Kotlin with zero IntelliJ EDT or platform dependencies.
 */
object MyersLineDiff {

    private const val MAX_EDIT_DISTANCE = 6000

    fun diff(
        baseLines: List<String>,
        currentLines: List<String>,
        ignoreTrimWhitespace: Boolean = false
    ): List<RawDiffRange> {
        if (baseLines.isEmpty() && currentLines.isEmpty()) return emptyList()
        if (baseLines.isEmpty()) {
            return listOf(RawDiffRange(0, 0, 0, currentLines.size))
        }
        if (currentLines.isEmpty()) {
            return listOf(RawDiffRange(0, baseLines.size, 0, 0))
        }

        val normBase = if (ignoreTrimWhitespace) baseLines.map { it.trim() } else baseLines
        val normCurr = if (ignoreTrimWhitespace) currentLines.map { it.trim() } else currentLines

        // Trim identical prefix
        var prefix = 0
        val minLen = minOf(normBase.size, normCurr.size)
        while (prefix < minLen && normBase[prefix] == normCurr[prefix]) {
            prefix++
        }
        if (prefix == normBase.size && prefix == normCurr.size) {
            return emptyList()
        }

        // Trim identical suffix
        var baseEnd = normBase.size
        var currEnd = normCurr.size
        while (baseEnd > prefix && currEnd > prefix && normBase[baseEnd - 1] == normCurr[currEnd - 1]) {
            baseEnd--
            currEnd--
        }

        if (prefix == baseEnd) {
            return listOf(RawDiffRange(prefix, prefix, prefix, currEnd))
        }
        if (prefix == currEnd) {
            return listOf(RawDiffRange(prefix, baseEnd, prefix, prefix))
        }

        val subBase = normBase.subList(prefix, baseEnd)
        val subCurr = normCurr.subList(prefix, currEnd)

        // Pre-hash strings to Ints for ultra-fast inner-loop comparison
        val baseHashes = IntArray(subBase.size) { subBase[it].hashCode() }
        val currHashes = IntArray(subCurr.size) { subCurr[it].hashCode() }

        val edits = computeMyersEdits(subBase, subCurr, baseHashes, currHashes)
            ?: return listOf(RawDiffRange(prefix, baseEnd, prefix, currEnd))

        return coalesceEdits(edits, prefix)
    }

    private enum class EditOp { EQUAL, DELETE_BASE, INSERT_CURR }

    private fun computeMyersEdits(
        a: List<String>,
        b: List<String>,
        aHash: IntArray,
        bHash: IntArray
    ): List<EditOp>? {
        val n = a.size
        val m = b.size
        val maxD = minOf(n + m, MAX_EDIT_DISTANCE)
        val offset = n + m + 1
        val vSize = 2 * (n + m) + 3
        var v = IntArray(vSize)
        val trace = ArrayList<IntArray>(minOf(maxD + 1, 128))

        var solvedD = -1
        outer@ for (d in 0..maxD) {
            val vSnap = v.copyOf()
            for (k in -d..d step 2) {
                val idx = k + offset
                var x = if (k == -d || (k != d && v[idx - 1] < v[idx + 1])) {
                    v[idx + 1]
                } else {
                    v[idx - 1] + 1
                }
                var y = x - k
                while (x < n && y < m && aHash[x] == bHash[y] && a[x] == b[y]) {
                    x++
                    y++
                }
                vSnap[idx] = x
                if (x >= n && y >= m) {
                    trace.add(vSnap)
                    solvedD = d
                    break@outer
                }
            }
            v = vSnap
            trace.add(vSnap)
        }

        if (solvedD < 0) {
            return null // Exceeded MAX_EDIT_DISTANCE -> caller safely treats middle slice as one block
        }

        // Backtrack through Myers trace to recover exact edit script
        val ops = ArrayList<EditOp>(n + m)
        var x = n
        var y = m
        for (d in solvedD downTo 1) {
            val vPrev = trace[d - 1]
            val k = x - y
            val idx = k + offset
            val prevK = if (k == -d || (k != d && vPrev[idx - 1] < vPrev[idx + 1])) {
                k + 1
            } else {
                k - 1
            }
            val prevX = vPrev[prevK + offset]
            val prevY = prevX - prevK

            while (x > prevX && y > prevY) {
                ops.add(EditOp.EQUAL)
                x--
                y--
            }
            if (x == prevX) {
                ops.add(EditOp.INSERT_CURR)
                y--
            } else {
                ops.add(EditOp.DELETE_BASE)
                x--
            }
        }
        while (x > 0 && y > 0) {
            ops.add(EditOp.EQUAL)
            x--
            y--
        }
        while (x > 0) {
            ops.add(EditOp.DELETE_BASE)
            x--
        }
        while (y > 0) {
            ops.add(EditOp.INSERT_CURR)
            y--
        }
        ops.reverse()
        return ops
    }

    private fun coalesceEdits(ops: List<EditOp>, prefixOffset: Int): List<RawDiffRange> {
        val ranges = ArrayList<RawDiffRange>()
        var bIdx = prefixOffset
        var cIdx = prefixOffset
        var i = 0
        while (i < ops.size) {
            if (ops[i] == EditOp.EQUAL) {
                bIdx++
                cIdx++
                i++
                continue
            }
            val startB = bIdx
            val startC = cIdx
            while (i < ops.size && ops[i] != EditOp.EQUAL) {
                when (ops[i]) {
                    EditOp.DELETE_BASE -> bIdx++
                    EditOp.INSERT_CURR -> cIdx++
                    EditOp.EQUAL -> {}
                }
                i++
            }
            ranges.add(RawDiffRange(startB, bIdx, startC, cIdx))
        }
        return ranges
    }
}
