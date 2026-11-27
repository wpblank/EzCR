package pub.izumi.ezcr.ui.editor

import com.intellij.openapi.editor.Editor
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
import java.awt.Dimension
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

    fun show(
        project: Project,
        editor: Editor,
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

        val lineDesc = if (hunk.kind == HunkKind.DELETED) {
            "L${hunk.currentStartLine + 1}"
        } else {
            "L${hunk.currentStartLine + 1}–${hunk.currentEndLine}"
        }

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
                snapshot.targetBranch,
                snapshot.baseRevision.take(7),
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
                    snapshot.targetBranch,
                    hunk.currentLines.size
                )
            ).apply {
                border = JBUI.Borders.empty(4, 2)
            }
            centerPanel.add(infoLabel, BorderLayout.CENTER)
        } else {
            val subHeaderText = if (hunk.kind == HunkKind.DELETED) {
                EzCrBundle.msg("popup.hunk.deletedInfo", snapshot.targetBranch, hunk.baseLines.size)
            } else {
                EzCrBundle.msg("popup.hunk.baseHeader", snapshot.targetBranch)
            }
            centerPanel.add(JBLabel(subHeaderText), BorderLayout.NORTH)

            val snippetText = hunk.baseLines.mapIndexed { i, line ->
                val baseLineNo = hunk.baseStartLine + i + 1
                String.format("%4d | %s", baseLineNo, line)
            }.joinToString("\n")

            val textArea = JTextArea(snippetText).apply {
                isEditable = false
                font = monoFont
                background = scheme.defaultBackground
                foreground = scheme.defaultForeground
                border = JBUI.Borders.empty(6, 8)
            }
            val scrollPane = JBScrollPane(textArea).apply {
                val rowsHeight = (minOf(hunk.baseLines.size.coerceAtLeast(1), 12) * 20) + 20
                preferredSize = Dimension(JBUI.scale(520), JBUI.scale(rowsHeight))
            }
            centerPanel.add(scrollPane, BorderLayout.CENTER)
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
                    service.setHunkReviewed(file, hunk, reviewed = true)
                    popupRef?.cancel()
                }
            }
            buttonBar.add(markBtn)
        }
        if (reviewedInHunk > 0) {
            val releaseBtn = JButton(EzCrBundle.msg("popup.hunk.releaseBtn")).apply {
                addActionListener {
                    service.setHunkReviewed(file, hunk, reviewed = false)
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
