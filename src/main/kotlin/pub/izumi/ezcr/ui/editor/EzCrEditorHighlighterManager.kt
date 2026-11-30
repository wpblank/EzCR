package pub.izumi.ezcr.ui.editor

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.editor.markup.ActiveGutterRenderer
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.LineMarkerRendererEx
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.ui.JBUI
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.model.DiffHunk
import pub.izumi.ezcr.model.FileReviewSnapshot
import pub.izumi.ezcr.model.HunkKind
import pub.izumi.ezcr.model.LineDiffState
import pub.izumi.ezcr.service.EzCrProjectService
import pub.izumi.ezcr.state.EzCrChangeListener
import pub.izumi.ezcr.state.EzCrPreferences
import pub.izumi.ezcr.ui.EzCrColors
import java.awt.Color
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Polygon
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.MouseEvent

/**
 * Renders EzCR's three-state line styling across open [Editor]s:
 * 1. Baseline unchanged lines -> Normal editor styling (zero highlighters).
 * 2. Changed & Unreviewed lines -> Soft amber line background + left gutter bar + scrollbar stripe.
 * 3. Changed & Reviewed lines -> Soft green line background + left gutter bar.
 * Plus interactive deletion markers for lines deleted relative to `origin/master`.
 */
@Service(Service.Level.PROJECT)
class EzCrEditorHighlighterManager(private val project: Project) : Disposable {

    companion object {
        private val HIGHLIGHTERS_KEY: Key<List<ReviewHighlight>> =
            Key.create("pub.izumi.ezcr.editor.highlighters")

        // Below Caret Row and Selection so cursor & mouse selections always stay clearly visible
        private val LINE_BG_LAYER: Int =
            minOf(HighlighterLayer.CARET_ROW, HighlighterLayer.SELECTION) - 15

        fun getInstance(project: Project): EzCrEditorHighlighterManager = project.service()
    }

    private data class HighlightStyle(
        val background: Color?,
        val gutter: Color?,
        val stripe: Color?,
        val reviewed: Boolean
    )

    private data class HighlightKey(val start: Int, val end: Int, val layer: Int, val style: HighlightStyle)

    private data class ReviewHighlight(val marker: RangeHighlighter, val style: HighlightStyle)

    @Volatile
    private var installed = false

    fun install() {
        if (installed || project.isDisposed) return
        installed = true

        EditorFactory.getInstance().addEditorFactoryListener(object : EditorFactoryListener {
            override fun editorCreated(event: EditorFactoryEvent) {
                val editor = event.editor
                if (editor.project == null || editor.project == project) {
                    applyHighlightersToEditor(editor)
                }
            }

            override fun editorReleased(event: EditorFactoryEvent) {
                clearHighlighters(event.editor)
            }
        }, this)

        project.messageBus.connect(this).subscribe(EzCrChangeListener.TOPIC, object : EzCrChangeListener {
            override fun onEditorHighlightingChanged() {
                ApplicationManager.getApplication().invokeLater(::refreshAllEditors, ModalityState.any())
            }

            override fun onLanguageChanged() {
                onEditorHighlightingChanged()
            }
        })

        refreshAllEditors()
    }

    fun refreshAllEditors() {
        if (project.isDisposed) return
        for (editor in EditorFactory.getInstance().allEditors) {
            if ((editor.project == null || editor.project == project) && !editor.isDisposed) {
                applyHighlightersToEditor(editor)
            }
        }
    }

    fun refreshFileEditors(file: VirtualFile) {
        if (project.isDisposed) return
        val fdm = FileDocumentManager.getInstance()
        for (editor in EditorFactory.getInstance().allEditors) {
            if ((editor.project == null || editor.project == project) && !editor.isDisposed) {
                val editorFile = fdm.getFile(editor.document)
                if (editorFile == file) {
                    applyHighlightersToEditor(editor)
                }
            }
        }
    }

    private fun applyHighlightersToEditor(editor: Editor) {
        if (project.isDisposed || editor.isDisposed) return

        val kind = editor.editorKind
        if (kind == EditorKind.CONSOLE || kind == EditorKind.PREVIEW) {
            clearHighlighters(editor)
            return
        }

        val settings = EzCrPreferences.getInstance().currentState
        val doc = editor.document
        val file = FileDocumentManager.getInstance().getFile(doc)
        if (!settings.highlightingEnabled || file == null || doc.lineCount == 0) {
            clearHighlighters(editor)
            return
        }
        val snapshot = EzCrProjectService.getInstance(project).getSnapshotForVirtualFile(file)
        if (snapshot?.isChanged != true) {
            clearHighlighters(editor)
            return
        }

        val markup = editor.markupModel
        val active = ArrayList<ReviewHighlight>()
        val unused = HashMap<HighlightKey, ArrayDeque<ReviewHighlight>>()
        // IntelliJ range markers already track document edits, so match their current offsets.
        for (highlight in editor.getUserData(HIGHLIGHTERS_KEY).orEmpty()) {
            val marker = highlight.marker
            if (marker.isValid) {
                val key = HighlightKey(marker.startOffset, marker.endOffset, marker.layer, highlight.style)
                unused.getOrPut(key) { ArrayDeque(1) }.addLast(highlight)
            }
        }

        // In Diff Viewer, avoid overriding Diff's own line background tint; still draw EzCR gutter bar!
        val drawBackground = settings.showLineBackground && kind != EditorKind.DIFF
        val drawGutter = settings.showGutterMarkers
        val drawStripe = settings.showScrollbarStripes

        val unreviewedGutterColor = EzCrColors.unreviewedGutterColor()
        val pending = HighlightStyle(
            background = if (drawBackground) EzCrColors.unreviewedLineBackground() else null,
            gutter = if (drawGutter) unreviewedGutterColor else null,
            stripe = if (drawStripe) unreviewedGutterColor else null,
            reviewed = false
        )
        val reviewed = HighlightStyle(
            background = if (drawBackground) EzCrColors.reviewedLineBackground() else null,
            gutter = if (drawGutter) EzCrColors.reviewedGutterColor() else null,
            stripe = null,
            reviewed = true
        )
        val pendingDeletion = pending.copy(background = null)
        val reviewedDeletion = reviewed.copy(background = null)
        val pendingTooltip = if (drawStripe) EzCrBundle.msg("state.unreviewed") else null
        val pendingDeletionTooltip = if (drawStripe) EzCrBundle.msg("state.deleted.unreviewed") else null

        fun updateRange(start: Int, end: Int, layer: Int, style: HighlightStyle, hunk: DiffHunk) {
            if (style.background == null && style.gutter == null && style.stripe == null) return
            val tooltip = when {
                style.stripe == null -> null
                hunk.kind == HunkKind.DELETED -> pendingDeletionTooltip
                else -> pendingTooltip
            }
            val existing = unused[HighlightKey(start, end, layer, style)]?.removeFirstOrNull()
            if (existing != null) {
                (existing.marker.lineMarkerRenderer as? EzCrGutterRenderer)?.updateSnapshot(project, file, snapshot, hunk)
                if (existing.marker.errorStripeTooltip != tooltip) existing.marker.errorStripeTooltip = tooltip
                active.add(existing)
                return
            }

            val attrs = style.background?.let { TextAttributes().apply { backgroundColor = it } }
            val marker = markup.addRangeHighlighter(start, end, layer, attrs, HighlighterTargetArea.LINES_IN_RANGE)
            if (style.gutter != null) {
                marker.lineMarkerRenderer = EzCrGutterRenderer(
                    project, file, snapshot, hunk, style.gutter, hunk.kind == HunkKind.DELETED, style.reviewed
                )
            }
            if (style.stripe != null) {
                marker.setErrorStripeMarkColor(style.stripe)
                marker.errorStripeTooltip = tooltip
            }
            active.add(ReviewHighlight(marker, style))
        }

        for (hunk in snapshot.hunks) {
            if (hunk.kind == HunkKind.DELETED) {
                if (!drawGutter && !drawStripe) continue
                val dKey = hunk.deletionKey?.serialize() ?: continue
                val isReviewed = snapshot.deletedHunkReviewed[dKey] == true
                val anchorLine = hunk.currentStartLine.coerceIn(0, doc.lineCount - 1)
                val offsets = EditorSelectionHelper.getSafeLineRangeOffsets(doc, anchorLine) ?: continue
                val style = if (isReviewed) reviewedDeletion else pendingDeletion
                updateRange(offsets.first, offsets.first, LINE_BG_LAYER + 1, style, hunk)
                continue
            }

            // Group contiguous lines in the hunk that share the same review state for cleaner gutter bars
            var runStart = hunk.currentStartLine
            while (runStart < hunk.currentEndLine && runStart < doc.lineCount) {
                val runState = snapshot.stateForLine(runStart)
                var runEndExclusive = runStart + 1
                while (runEndExclusive < hunk.currentEndLine &&
                    runEndExclusive < doc.lineCount &&
                    snapshot.stateForLine(runEndExclusive) == runState
                ) {
                    runEndExclusive++
                }

                if (runState != LineDiffState.BASELINE) {
                    val startOffset = doc.getLineStartOffset(runStart)
                    val endOffset = doc.getLineEndOffset(runEndExclusive - 1)
                    val style = if (runState == LineDiffState.CHANGED_REVIEWED) reviewed else pending
                    updateRange(startOffset, endOffset, LINE_BG_LAYER, style, hunk)
                }
                runStart = runEndExclusive
            }
        }

        // Install replacements before removing obsolete ranges to keep the editor covered during updates.
        for (highlights in unused.values) {
            for (highlight in highlights) {
                markup.removeHighlighter(highlight.marker)
            }
        }
        editor.putUserData(HIGHLIGHTERS_KEY, active)
    }

    private fun clearHighlighters(editor: Editor) {
        val existing = editor.getUserData(HIGHLIGHTERS_KEY) ?: return
        val markup = editor.markupModel
        for (highlight in existing) {
            if (highlight.marker.isValid) {
                markup.removeHighlighter(highlight.marker)
            }
        }
        editor.putUserData(HIGHLIGHTERS_KEY, null)
    }

    override fun dispose() {
        for (editor in EditorFactory.getInstance().allEditors) {
            if (editor.project == project) {
                clearHighlighters(editor)
            }
        }
    }

    private class EzCrGutterRenderer(
        private var project: Project,
        private var file: VirtualFile,
        private var snapshot: FileReviewSnapshot,
        private var hunk: DiffHunk,
        private val color: Color,
        private val isDeletionTriangle: Boolean,
        private val isReviewed: Boolean
    ) : ActiveGutterRenderer, LineMarkerRendererEx {

        fun updateSnapshot(project: Project, file: VirtualFile, snapshot: FileReviewSnapshot, hunk: DiffHunk) {
            this.project = project
            this.file = file
            this.snapshot = snapshot
            this.hunk = hunk
        }

        override fun getPosition(): LineMarkerRendererEx.Position = LineMarkerRendererEx.Position.LEFT

        override fun paint(editor: Editor, g: Graphics, r: Rectangle) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = color
                if (isDeletionTriangle) {
                    val size = JBUI.scale(6)
                    val x = r.x + JBUI.scale(1)
                    val yMid = r.y
                    val poly = Polygon(
                        intArrayOf(x, x + size, x),
                        intArrayOf(yMid - size / 2, yMid, yMid + size / 2),
                        3
                    )
                    g2.fillPolygon(poly)
                } else {
                    val barWidth = JBUI.scale(4)
                    val x = r.x + JBUI.scale(1)
                    val arc = JBUI.scale(2)
                    g2.fillRoundRect(x, r.y, barWidth, r.height.coerceAtLeast(JBUI.scale(4)), arc, arc)
                }
            } finally {
                g2.dispose()
            }
        }

        override fun getTooltipText(): String {
            return when {
                isDeletionTriangle && isReviewed -> EzCrBundle.msg("state.deleted.reviewed")
                isDeletionTriangle -> EzCrBundle.msg("state.deleted.unreviewed")
                isReviewed -> EzCrBundle.msg("state.reviewed")
                else -> EzCrBundle.msg("state.unreviewed")
            }
        }

        override fun canDoAction(editor: Editor, e: MouseEvent): Boolean = true

        override fun doAction(editor: Editor, e: MouseEvent) {
            e.consume()
            EzCrHunkPopup.show(project, file, snapshot, hunk, e)
        }
    }
}
