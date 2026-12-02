package pub.izumi.ezcr.ui.editor

import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.JBColor
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.model.DiffHunk
import pub.izumi.ezcr.model.FileReviewSnapshot
import pub.izumi.ezcr.model.HunkKind
import pub.izumi.ezcr.model.LineDiffState
import pub.izumi.ezcr.service.EzCrProjectService
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.Font
import java.awt.event.MouseEvent
import javax.swing.JButton
import javax.swing.JPanel
import javax.swing.JTextArea

/**
 * Lightweight interactive popup opened when clicking an EzCR gutter marker.
 * Displays the original baseline (`origin/master`) code for the hunk alongside 1-click
 * buttons to mark/release hunk review or open the full side-by-side Diff viewer.
 */
object EzCrHunkPopup {

    private const val MAX_PREVIEW_LINES = 80
    private const val MAX_PREVIEW_LINE_LENGTH = 500

    internal data class BaselinePreview(val text: String, val truncated: Boolean)

    internal fun baselinePreview(hunk: DiffHunk): BaselinePreview {
        val visibleLines = minOf(hunk.baseLines.size, MAX_PREVIEW_LINES)
        val numberWidth = (hunk.baseStartLine + visibleLines).toString().length
        var truncated = visibleLines < hunk.baseLines.size
        val text = buildString {
            for (index in 0 until visibleLines) {
                if (index > 0) append('\n')
                append((hunk.baseStartLine + index + 1).toString().padStart(numberWidth)).append(" | ")
                val line = hunk.baseLines[index]
                if (line.length > MAX_PREVIEW_LINE_LENGTH) {
                    append(line.take(MAX_PREVIEW_LINE_LENGTH).trimEnd(Char::isHighSurrogate)).append('…')
                    truncated = true
                } else {
                    append(line)
                }
            }
        }
        return BaselinePreview(text, truncated)
    }

    fun show(
        project: Project,
        file: VirtualFile,
        snapshot: FileReviewSnapshot,
        hunk: DiffHunk,
        mouseEvent: MouseEvent
    ) {
        val service = EzCrProjectService.getInstance(project)

        val (reviewedInHunk, totalInHunk) = if (hunk.kind == HunkKind.DELETED) {
            val dKey = hunk.deletionKey?.serialize()
            val rev = if (dKey != null && snapshot.deletedHunkReviewed[dKey] == true) 1 else 0
            rev to 1
        } else {
            val total = (hunk.currentEndLine - hunk.currentStartLine).coerceAtLeast(1)
            val rev = (hunk.currentStartLine until hunk.currentEndLine)
                .count { snapshot.lineStates[it] == LineDiffState.CHANGED_REVIEWED }
            rev to total
        }

        val deleted = hunk.kind == HunkKind.DELETED
        val start = (if (deleted) hunk.baseStartLine else hunk.currentStartLine) + 1
        val end = if (deleted) hunk.baseEndLine else hunk.currentEndLine
        val range = if (start == end) "L$start" else "L$start–L$end"
        val lineDesc = EzCrBundle.msg(if (deleted) "popup.hunk.baseRange" else "popup.hunk.currentRange", range)

        val rootPanel = JPanel(BorderLayout(0, JBUI.scale(6))).apply {
            border = JBUI.Borders.empty(8, 10)
        }

        // Header bar
        val headerPanel = JPanel(BorderLayout(JBUI.scale(12), 0)).apply {
            isOpaque = false
        }
        val titleLabel = JBLabel(
            EzCrBundle.msg(
                "popup.hunk.title",
                snapshot.baseline.labelAt(snapshot.baseRevision),
                lineDesc
            )
        ).apply {
            font = font.deriveFont(Font.BOLD)
        }
        val statsLabel = JBLabel(EzCrBundle.msg("popup.hunk.stats", reviewedInHunk, totalInHunk)).apply {
            foreground = JBColor.GRAY
        }
        headerPanel.add(titleLabel, BorderLayout.WEST)
        headerPanel.add(statsLabel, BorderLayout.EAST)
        rootPanel.add(headerPanel, BorderLayout.NORTH)

        // Center base code preview
        val scheme = EditorColorsManager.getInstance().globalScheme
        val monoFont = scheme.getFont(EditorFontType.PLAIN)

        val centerPanel = JPanel(BorderLayout(0, JBUI.scale(4))).apply {
            isOpaque = false
        }

        if (hunk.kind == HunkKind.ADDED) {
            val infoLabel = JBLabel(
                EzCrBundle.msg(
                    "popup.hunk.addedInfo",
                    snapshot.baseline.label(),
                    hunk.currentLines.size
                )
            ).apply {
                border = JBUI.Borders.empty(4, 2)
            }
            centerPanel.add(infoLabel, BorderLayout.CENTER)
        } else {
            val subHeaderText = if (hunk.kind == HunkKind.DELETED) {
                EzCrBundle.msg("popup.hunk.deletedInfo", snapshot.baseline.label(), hunk.baseLines.size)
            } else {
                EzCrBundle.msg("popup.hunk.baseHeader", snapshot.baseline.label())
            }
            centerPanel.add(JBLabel(subHeaderText), BorderLayout.NORTH)

            val preview = baselinePreview(hunk)
            val textArea = JTextArea(preview.text, minOf(hunk.baseLines.size, 12), 64).apply {
                isEditable = false
                font = monoFont
                background = scheme.defaultBackground
                foreground = scheme.defaultForeground
                border = JBUI.Borders.empty(6, 8)
                caretPosition = 0
            }
            centerPanel.add(JBScrollPane(textArea), BorderLayout.CENTER)
            if (preview.truncated) {
                centerPanel.add(JBLabel(EzCrBundle.msg("popup.hunk.previewLimited")), BorderLayout.SOUTH)
            }
        }
        rootPanel.add(centerPanel, BorderLayout.CENTER)

        // Action buttons bar
        var popupRef: JBPopup? = null
        val buttonBar = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0)).apply {
            isOpaque = false
        }

        if (reviewedInHunk < totalInHunk) {
            val markBtn = JButton(EzCrBundle.msg("popup.hunk.markBtn")).apply {
                addActionListener {
                    service.setHunkReviewed(file, snapshot, hunk, reviewed = true)
                    popupRef?.cancel()
                }
            }
            buttonBar.add(markBtn)
        }
        if (reviewedInHunk > 0) {
            val releaseBtn = JButton(EzCrBundle.msg("popup.hunk.releaseBtn")).apply {
                addActionListener {
                    service.setHunkReviewed(file, snapshot, hunk, reviewed = false)
                    popupRef?.cancel()
                }
            }
            buttonBar.add(releaseBtn)
        }

        val diffBtn = JButton(EzCrBundle.msg("popup.hunk.diffBtn")).apply {
            addActionListener {
                popupRef?.cancel()
                service.openDiffWithBase(snapshot)
            }
        }
        buttonBar.add(diffBtn)
        rootPanel.add(buttonBar, BorderLayout.SOUTH)

        val popup = JBPopupFactory.getInstance()
            .createComponentPopupBuilder(rootPanel, rootPanel)
            .setRequestFocus(true)
            .setResizable(true)
            .setMovable(true)
            .createPopup()
        popupRef = popup
        popup.show(RelativePoint(mouseEvent))
    }
}
