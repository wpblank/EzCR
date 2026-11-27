package pub.izumi.ezcr.ui.editor

import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor

/**
 * Computes the exact set of 0-based lines selected by all carets in an [Editor].
 * Properly excludes the trailing line when a block selection ends at column 0 of the next line.
 */
object EditorSelectionHelper {

    fun getSelectedLines(editor: Editor): Set<Int> {
        val doc = editor.document
        val lineCount = doc.lineCount
        if (lineCount <= 0) return emptySet()

        val result = LinkedHashSet<Int>()
        for (caret in editor.caretModel.allCarets) {
            if (caret.hasSelection()) {
                val startOffset = caret.selectionStart.coerceIn(0, doc.textLength)
                val endOffset = caret.selectionEnd.coerceIn(0, doc.textLength)
                val startLine = doc.getLineNumber(startOffset)
                var endLine = doc.getLineNumber(endOffset)
                if (endOffset > startOffset && endLine > startLine && endOffset == doc.getLineStartOffset(endLine)) {
                    endLine -= 1
                }
                for (line in startLine..endLine) {
                    if (line in 0 until lineCount) {
                        result.add(line)
                    }
                }
            } else {
                val caretLine = caret.logicalPosition.line.coerceIn(0, lineCount - 1)
                result.add(caretLine)
            }
        }
        return result
    }

    fun getSafeLineRangeOffsets(doc: Document, line: Int): Pair<Int, Int>? {
        if (line < 0 || line >= doc.lineCount) return null
        val start = doc.getLineStartOffset(line)
        val end = doc.getLineEndOffset(line)
        return start to end
    }
}
