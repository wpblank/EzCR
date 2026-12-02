package pub.izumi.ezcr.model

enum class UiLanguage {
    ZH_CN,
    EN,
    AUTO
}

enum class FileListViewMode {
    LIST,
    TREE
}

/**
 * The three visual states of a line in the editor:
 * 1. [BASELINE]: Unchanged compared to target branch — rendered with normal editor style.
 * 2. [CHANGED_UNREVIEWED]: Added or modified line not yet confirmed by user.
 * 3. [CHANGED_REVIEWED]: Added or modified line reviewed and confirmed OK by user.
 */
enum class LineDiffState {
    BASELINE,
    CHANGED_UNREVIEWED,
    CHANGED_REVIEWED
}

enum class HunkKind {
    ADDED,
    MODIFIED,
    DELETED
}

enum class FileChangeType {
    ADDED,
    MODIFIED,
    DELETED,
    RENAMED,
    UNCHANGED
}

/**
 * Deterministic, edit-resilient key identifying a changed line in the current file.
 *
 * Anchored to [hunkBaseStartLine] in the baseline file (`origin/master`) rather than the mutable
 * current line number, so inserting or deleting lines elsewhere in the file never invalidates
 * previously reviewed lines, whereas modifying the line's own content changes [contentHash] and
 * automatically resets the line to Unreviewed.
 */
data class LineAnchorKey(
    val hunkBaseStartLine: Int,
    val contentHash: String,
    val occurrenceInHunk: Int
) {
    fun serialize(): String = "L:$hunkBaseStartLine:$occurrenceInHunk:$contentHash"

    companion object {
        fun deserialize(raw: String): LineAnchorKey? {
            if (!raw.startsWith("L:")) return null
            val parts = raw.split(':', limit = 4)
            if (parts.size != 4) return null
            val baseLine = parts[1].toIntOrNull() ?: return null
            val occ = parts[2].toIntOrNull() ?: return null
            return LineAnchorKey(baseLine, parts[3], occ)
        }
    }
}

/**
 * Key identifying a pure-deletion hunk (lines present in `origin/master` that were completely deleted).
 */
data class DeletionAnchorKey(
    val hunkBaseStartLine: Int,
    val deletedContentHash: String
) {
    fun serialize(): String = "D:$hunkBaseStartLine:$deletedContentHash"

    companion object {
        fun deserialize(raw: String): DeletionAnchorKey? {
            if (!raw.startsWith("D:")) return null
            val parts = raw.split(':', limit = 3)
            if (parts.size != 3) return null
            val baseLine = parts[1].toIntOrNull() ?: return null
            return DeletionAnchorKey(baseLine, parts[2])
        }
    }
}

/**
 * Contiguous diff hunk between baseline (`origin/master`) and current working version.
 * Line indices are 0-based and half-open `[start, end)`.
 */
data class DiffHunk(
    val id: String,
    val kind: HunkKind,
    val baseStartLine: Int,
    val baseEndLine: Int,
    val currentStartLine: Int,
    val currentEndLine: Int,
    val baseLines: List<String>,
    val currentLines: List<String>,
    val currentLineKeys: Map<Int, LineAnchorKey>,
    val deletionKey: DeletionAnchorKey? = null
)

/**
 * Immutable snapshot of line-level diff and review progress for a single file.
 */
data class FileReviewSnapshot(
    val repoRootPath: String,
    val relativePath: String,
    val oldRelativePath: String? = null,
    val changeType: FileChangeType,
    val baseline: ReviewBaseline,
    val baseRevision: String,
    val baseBlobHash: String,
    val hunks: List<DiffHunk>,
    val lineStates: Map<Int, LineDiffState>,
    val deletedHunkReviewed: Map<String, Boolean>,
    val deletedFileReviewed: Boolean = false,
    val addedLinesCount: Int = 0,
    val deletedLinesCount: Int = 0,
    val reviewScopeId: String = "",
    val comparisonGeneration: Long = 0
) {
    val totalReviewableUnits: Int = when (changeType) {
        FileChangeType.UNCHANGED -> 0
        FileChangeType.DELETED -> 1
        else -> lineStates.size + deletedHunkReviewed.size
    }

    val reviewedUnits: Int = when (changeType) {
        FileChangeType.UNCHANGED -> 0
        FileChangeType.DELETED -> if (deletedFileReviewed) 1 else 0
        else -> lineStates.values.count { it == LineDiffState.CHANGED_REVIEWED } +
            deletedHunkReviewed.values.count { it }
    }

    val unreviewedUnits: Int
        get() = (totalReviewableUnits - reviewedUnits).coerceAtLeast(0)

    val isChanged: Boolean
        get() = changeType != FileChangeType.UNCHANGED && totalReviewableUnits > 0

    val isFullyReviewed: Boolean
        get() = totalReviewableUnits > 0 && unreviewedUnits == 0

    fun stateForLine(line: Int): LineDiffState = lineStates[line] ?: LineDiffState.BASELINE

    // A deletion lies between two current lines. Either adjacent line can select it.
    fun selectedDeletionKeys(selectedLines: Set<Int>): Sequence<String> = hunks.asSequence()
        .filter { it.kind == HunkKind.DELETED && (it.currentStartLine in selectedLines || it.currentStartLine - 1 in selectedLines) }
        .mapNotNull { it.deletionKey?.serialize() }

    fun hasSelectedChanges(selectedLines: Set<Int>, state: LineDiffState? = null): Boolean {
        for (line in selectedLines) {
            val lineState = lineStates[line] ?: continue
            if (state == null || lineState == state) return true
        }
        return selectedDeletionKeys(selectedLines).any { key ->
            val deletionState = if (deletedHunkReviewed[key] == true) {
                LineDiffState.CHANGED_REVIEWED
            } else {
                LineDiffState.CHANGED_UNREVIEWED
            }
            state == null || deletionState == state
        }
    }

    /**
     * Returns all 0-based anchor lines of unreviewed hunks in ascending order.
     */
    fun unreviewedAnchorLines(): List<Int> {
        val anchors = mutableListOf<Int>()
        for (hunk in hunks) {
            if (hunk.kind == HunkKind.DELETED) {
                val key = hunk.deletionKey?.serialize()
                if (key != null && deletedHunkReviewed[key] != true) {
                    anchors.add(hunk.currentStartLine.coerceAtLeast(0))
                }
            } else {
                val firstUnreviewed = (hunk.currentStartLine until hunk.currentEndLine)
                    .firstOrNull { lineStates[it] == LineDiffState.CHANGED_UNREVIEWED }
                if (firstUnreviewed != null) {
                    anchors.add(firstUnreviewed)
                }
            }
        }
        return anchors.distinct().sorted()
    }

    fun nextUnreviewedLine(currentLine: Int): Int? {
        val anchors = unreviewedAnchorLines()
        if (anchors.isEmpty()) return null
        // Skip the hunk we are already standing inside if possible
        val currentHunk = hunks.firstOrNull {
            it.kind != HunkKind.DELETED && currentLine in it.currentStartLine until it.currentEndLine
        }
        val searchAfter = currentHunk?.let { it.currentEndLine - 1 } ?: currentLine
        return anchors.firstOrNull { it > searchAfter }
    }

    fun prevUnreviewedLine(currentLine: Int): Int? {
        val anchors = unreviewedAnchorLines()
        if (anchors.isEmpty()) return null
        val currentHunk = hunks.firstOrNull {
            it.kind != HunkKind.DELETED && currentLine in it.currentStartLine until it.currentEndLine
        }
        val searchBefore = currentHunk?.currentStartLine ?: currentLine
        return anchors.lastOrNull { it < searchBefore }
    }
}

data class BaselineRefreshProgress(
    val baseline: ReviewBaseline?,
    val processedFiles: Int = 0,
    val totalFiles: Int? = null,
    val projectCount: Int = 1
)

/**
 * Project-wide review summary across all changed files in Git repositories.
 */
data class ProjectReviewSummary(
    val hasGitRepo: Boolean,
    val hasActiveBaseline: Boolean,
    val baselineValid: Boolean = true,
    val baselineLabel: String,
    val baseCommitShort: String,
    val files: List<FileReviewSnapshot>,
    val projectLabel: String = baselineLabel,
    val unresolvedProjects: List<String> = emptyList(),
    val inactiveHint: String = ""
) {
    val totalFiles: Int = files.size
    val reviewedFiles: Int = files.count { it.isFullyReviewed }
    val totalUnits: Int = files.sumOf { it.totalReviewableUnits }
    val reviewedUnits: Int = files.sumOf { it.reviewedUnits }
    val unreviewedUnits: Int = (totalUnits - reviewedUnits).coerceAtLeast(0)
    val progressPercent: Int =
        if (totalUnits == 0) 100 else ((reviewedUnits * 100.0) / totalUnits).toInt()
}
