package pub.izumi.ezcr.diff

import pub.izumi.ezcr.model.DeletionAnchorKey
import pub.izumi.ezcr.model.DiffHunk
import pub.izumi.ezcr.model.FileChangeType
import pub.izumi.ezcr.model.ReviewBaseline
import pub.izumi.ezcr.model.FileReviewSnapshot
import pub.izumi.ezcr.model.HunkKind
import pub.izumi.ezcr.model.LineAnchorKey
import pub.izumi.ezcr.model.LineDiffState
import java.security.MessageDigest

/**
 * Pure Kotlin engine that:
 * 1. Splits base & current file texts into exact logical lines aligned with IntelliJ `Document` line numbers.
 * 2. Computes line-level diff hunks against the baseline (`origin/master`).
 * 3. Generates edit-resilient [LineAnchorKey] and [DeletionAnchorKey] fingerprints.
 * 4. Evaluates per-line [LineDiffState] (`BASELINE`, `CHANGED_UNREVIEWED`, `CHANGED_REVIEWED`).
 * 5. Seamlessly migrates reviewed line keys when the upstream base blob updates (e.g. rebase / fetch).
 */
object LineReviewDiffEngine {

    /**
     * Normalizes `\r\n` and `\r` to `\n` and splits into logical lines matching Git & IntelliJ `LineStatusTracker`.
     * - `""` -> `emptyList()` (0 lines)
     * - `"a\nb\n"` -> `["a", "b"]` (2 logical lines: 0 and 1, avoiding phantom trailing EOF empty line)
     * - `"a\nb\n\n"` -> `["a", "b", ""]` (3 logical lines: 0, 1, and explicit blank line 2)
     */
    fun splitLogicalLines(rawText: CharSequence): List<String> {
        if (rawText.isEmpty()) return emptyList()
        val normalized = normalizeNewlines(rawText)
        if (normalized.isEmpty()) return emptyList()
        val trimmedTrailingTerminator = if (normalized.endsWith('\n')) {
            normalized.substring(0, normalized.length - 1)
        } else {
            normalized
        }
        return trimmedTrailingTerminator.split('\n')
    }

    fun normalizeNewlines(rawText: CharSequence): String {
        var hasCr = false
        for (i in 0 until rawText.length) {
            if (rawText[i] == '\r') {
                hasCr = true
                break
            }
        }
        if (!hasCr) return rawText.toString()
        val sb = StringBuilder(rawText.length)
        var i = 0
        while (i < rawText.length) {
            val ch = rawText[i]
            if (ch == '\r') {
                sb.append('\n')
                if (i + 1 < rawText.length && rawText[i + 1] == '\n') {
                    i++
                }
            } else {
                sb.append(ch)
            }
            i++
        }
        return sb.toString()
    }

    fun sha256Short(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(16)
        for (i in 0 until 8) {
            hex.append(String.format("%02x", digest[i]))
        }
        return hex.toString()
    }

    fun computeLineHash(lineContent: String, ignoreTrimWhitespace: Boolean): String {
        val canonical = if (ignoreTrimWhitespace) lineContent.trim() else lineContent
        return sha256Short(canonical)
    }

    /**
     * Computes hunks between [baseText] (`null` if file did not exist in `origin/master`) and [currentText].
     */
    fun computeHunks(
        baseText: CharSequence?,
        currentText: CharSequence?,
        ignoreTrimWhitespace: Boolean = false
    ): List<DiffHunk> {
        val baseLines = if (baseText == null) emptyList() else splitLogicalLines(baseText)
        val currentLines = if (currentText == null) emptyList() else splitLogicalLines(currentText)

        val rawRanges = MyersLineDiff.diff(baseLines, currentLines, ignoreTrimWhitespace)
        if (rawRanges.isEmpty()) return emptyList()

        return rawRanges.mapIndexed { idx, range ->
            val hunkBaseLines = baseLines.subList(range.baseStart, range.baseEnd).toList()
            val hunkCurrLines = currentLines.subList(range.currentStart, range.currentEnd).toList()

            val kind = when {
                range.baseStart == range.baseEnd -> HunkKind.ADDED
                range.currentStart == range.currentEnd -> HunkKind.DELETED
                else -> HunkKind.MODIFIED
            }

            val occurrenceCounter = HashMap<String, Int>()
            val lineKeyMap = LinkedHashMap<Int, LineAnchorKey>()
            for (offset in hunkCurrLines.indices) {
                val docLine = range.currentStart + offset
                val contentHash = computeLineHash(hunkCurrLines[offset], ignoreTrimWhitespace)
                val occ = occurrenceCounter.getOrDefault(contentHash, 0)
                occurrenceCounter[contentHash] = occ + 1
                lineKeyMap[docLine] = LineAnchorKey(
                    hunkBaseStartLine = range.baseStart,
                    contentHash = contentHash,
                    occurrenceInHunk = occ
                )
            }

            val deletionKey = if (kind == HunkKind.DELETED) {
                val joinedDeleted = hunkBaseLines.joinToString("\n") {
                    if (ignoreTrimWhitespace) it.trim() else it
                }
                DeletionAnchorKey(
                    hunkBaseStartLine = range.baseStart,
                    deletedContentHash = sha256Short(joinedDeleted)
                )
            } else {
                null
            }

            DiffHunk(
                id = "hunk-$idx-${range.baseStart}-${range.currentStart}",
                kind = kind,
                baseStartLine = range.baseStart,
                baseEndLine = range.baseEnd,
                currentStartLine = range.currentStart,
                currentEndLine = range.currentEnd,
                baseLines = hunkBaseLines,
                currentLines = hunkCurrLines,
                currentLineKeys = lineKeyMap,
                deletionKey = deletionKey
            )
        }
    }

    /**
     * Builds a complete [FileReviewSnapshot] for a file given its base text, current text, and persisted review keys.
     */
    fun buildSnapshot(
        repoRootPath: String,
        relativePath: String,
        oldRelativePath: String? = null,
        changeType: FileChangeType,
        baseline: ReviewBaseline,
        baseRevision: String,
        baseText: CharSequence?,
        currentText: CharSequence?,
        reviewedLineKeys: Set<String>,
        reviewedDeletionKeys: Set<String>,
        deletedFileReviewed: Boolean = false,
        ignoreTrimWhitespace: Boolean = false,
        reviewScopeId: String = "",
        comparisonGeneration: Long = 0
    ): FileReviewSnapshot {
        val baseHash = if (baseText == null) "ABSENT" else sha256Short(normalizeNewlines(baseText))

        if (changeType == FileChangeType.DELETED || currentText == null) {
            val deletedCount = if (baseText == null) 0 else splitLogicalLines(baseText).size
            return FileReviewSnapshot(
                repoRootPath = repoRootPath,
                relativePath = relativePath,
                oldRelativePath = oldRelativePath,
                changeType = FileChangeType.DELETED,
                reviewScopeId = reviewScopeId,
                comparisonGeneration = comparisonGeneration,
                baseline = baseline,
                baseRevision = baseRevision,
                baseBlobHash = baseHash,
                hunks = emptyList(),
                lineStates = emptyMap(),
                deletedHunkReviewed = emptyMap(),
                deletedFileReviewed = deletedFileReviewed,
                addedLinesCount = 0,
                deletedLinesCount = deletedCount
            )
        }

        val hunks = computeHunks(baseText, currentText, ignoreTrimWhitespace)
        if (hunks.isEmpty()) {
            return FileReviewSnapshot(
                repoRootPath = repoRootPath,
                relativePath = relativePath,
                oldRelativePath = oldRelativePath,
                changeType = FileChangeType.UNCHANGED,
                reviewScopeId = reviewScopeId,
                comparisonGeneration = comparisonGeneration,
                baseline = baseline,
                baseRevision = baseRevision,
                baseBlobHash = baseHash,
                hunks = emptyList(),
                lineStates = emptyMap(),
                deletedHunkReviewed = emptyMap(),
                deletedFileReviewed = false,
                addedLinesCount = 0,
                deletedLinesCount = 0
            )
        }

        val lineStates = LinkedHashMap<Int, LineDiffState>()
        val deletedHunkStates = LinkedHashMap<String, Boolean>()
        var addedLines = 0
        var deletedLines = 0

        for (hunk in hunks) {
            addedLines += (hunk.currentEndLine - hunk.currentStartLine)
            deletedLines += (hunk.baseEndLine - hunk.baseStartLine)

            if (hunk.kind == HunkKind.DELETED) {
                val dKey = hunk.deletionKey?.serialize()
                if (dKey != null) {
                    deletedHunkStates[dKey] = reviewedDeletionKeys.contains(dKey)
                }
            } else {
                for ((lineNum, anchorKey) in hunk.currentLineKeys) {
                    val serialized = anchorKey.serialize()
                    lineStates[lineNum] = if (reviewedLineKeys.contains(serialized)) {
                        LineDiffState.CHANGED_REVIEWED
                    } else {
                        LineDiffState.CHANGED_UNREVIEWED
                    }
                }
            }
        }

        val effectiveChangeType = when {
            baseText == null -> FileChangeType.ADDED
            changeType == FileChangeType.RENAMED -> FileChangeType.RENAMED
            else -> FileChangeType.MODIFIED
        }

        return FileReviewSnapshot(
            repoRootPath = repoRootPath,
            relativePath = relativePath,
            oldRelativePath = oldRelativePath,
            changeType = effectiveChangeType,
            reviewScopeId = reviewScopeId,
            comparisonGeneration = comparisonGeneration,
            baseline = baseline,
            baseRevision = baseRevision,
            baseBlobHash = baseHash,
            hunks = hunks,
            lineStates = lineStates,
            deletedHunkReviewed = deletedHunkStates,
            deletedFileReviewed = false,
            addedLinesCount = addedLines,
            deletedLinesCount = deletedLines
        )
    }

    /**
     * When the upstream base blob changes (e.g. user rebased onto latest `origin/master`), `baseStartLine`
     * offsets in the base file may shift. This helper migrates previously reviewed keys whose content hashes
     * match unchanged reviewed lines in the new hunks so review progress is preserved across rebases.
     */
    fun migrateKeysOnBaseChange(
        previousReviewedLineKeys: Set<String>,
        previousReviewedDeletionKeys: Set<String>,
        newHunks: List<DiffHunk>
    ): Pair<Set<String>, Set<String>> {
        if (previousReviewedLineKeys.isEmpty() && previousReviewedDeletionKeys.isEmpty()) {
            return emptySet<String>() to emptySet()
        }

        // Count how many occurrences of each contentHash were reviewed previously
        val prevHashBudget = HashMap<String, Int>()
        for (raw in previousReviewedLineKeys) {
            val parsed = LineAnchorKey.deserialize(raw) ?: continue
            prevHashBudget[parsed.contentHash] = (prevHashBudget[parsed.contentHash] ?: 0) + 1
        }

        val migratedLineKeys = LinkedHashSet<String>()
        // First pass: exact key match
        for (hunk in newHunks) {
            for (anchor in hunk.currentLineKeys.values) {
                val serialized = anchor.serialize()
                if (previousReviewedLineKeys.contains(serialized)) {
                    val rem = prevHashBudget[anchor.contentHash] ?: 0
                    if (rem > 0) {
                        migratedLineKeys.add(serialized)
                        prevHashBudget[anchor.contentHash] = rem - 1
                    }
                }
            }
        }
        // Second pass: contentHash match for shifted hunks
        for (hunk in newHunks) {
            for (anchor in hunk.currentLineKeys.values) {
                val serialized = anchor.serialize()
                if (migratedLineKeys.contains(serialized)) continue
                val rem = prevHashBudget[anchor.contentHash] ?: 0
                if (rem > 0) {
                    migratedLineKeys.add(serialized)
                    prevHashBudget[anchor.contentHash] = rem - 1
                }
            }
        }

        val (exact, shifted) = newHunks.mapNotNull { it.deletionKey }
            .partition { it.serialize() in previousReviewedDeletionKeys }
        val migratedDeletionKeys = exact.mapTo(LinkedHashSet()) { it.serialize() }
        val remainingByHash = (previousReviewedDeletionKeys - migratedDeletionKeys)
            .mapNotNull { DeletionAnchorKey.deserialize(it)?.deletedContentHash }
            .groupingBy { it }.eachCount()
        for ((hash, candidates) in shifted.groupBy { it.deletedContentHash }) {
            // If several identical deletions compete for fewer old marks, they need review again.
            if (candidates.size <= remainingByHash.getOrDefault(hash, 0)) {
                candidates.mapTo(migratedDeletionKeys) { it.serialize() }
            }
        }

        return migratedLineKeys to migratedDeletionKeys
    }
}
