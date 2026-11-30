package pub.izumi.ezcr.actions

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.DumbAware
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.model.HunkKind
import pub.izumi.ezcr.model.LineDiffState
import pub.izumi.ezcr.service.EzCrProjectService
import pub.izumi.ezcr.state.EzCrPreferences
import pub.izumi.ezcr.ui.editor.EditorSelectionHelper
import javax.swing.Icon

/**
 * Action group in the Editor Right-Click Context Menu and Tools Menu.
 */
class EzCrActionGroup : DefaultActionGroup(EzCrBundle.pointer("action.group.title"), true), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.text = EzCrBundle.msg("action.group.title")
        e.presentation.isEnabledAndVisible = e.project != null
    }
}

/**
 * Right-click / shortcut action: Mark selected changed lines (or current caret line) as Reviewed.
 */
class MarkLinesReviewedAction : AnAction(
    EzCrBundle.pointer("action.markReviewed.text"),
    EzCrBundle.pointer("action.markReviewed.desc"),
    null as Icon?
), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.text = EzCrBundle.msg("action.markReviewed.text")
        e.presentation.description = EzCrBundle.msg("action.markReviewed.desc")

        val project = e.project
        val editor = e.getData(CommonDataKeys.EDITOR)
        if (project == null || editor == null) {
            e.presentation.isEnabledAndVisible = false
            return
        }
        val vf = FileDocumentManager.getInstance().getFile(editor.document)
        val snap = vf?.let { EzCrProjectService.getInstance(project).getSnapshotForVirtualFile(it) }
        if (snap == null || !snap.isChanged) {
            // Hide in popup menu if file has no changes; keep visible (disabled) in main menu/keymap
            e.presentation.isEnabled = false
            e.presentation.isVisible = !e.isFromContextMenu
            return
        }

        val selected = EditorSelectionHelper.getSelectedLines(editor)
        val minSel = selected.minOrNull() ?: 0
        val maxSel = selected.maxOrNull() ?: 0

        val hasUnreviewedInSelection = selected.any {
            snap.lineStates[it] == LineDiffState.CHANGED_UNREVIEWED
        } || snap.hunks.any { hunk ->
            hunk.kind == HunkKind.DELETED &&
                hunk.touchesSelectedRange(minSel, maxSel) &&
                hunk.deletionKey?.let { snap.deletedHunkReviewed[it.serialize()] != true } == true
        }

        e.presentation.isVisible = true
        e.presentation.isEnabled = hasUnreviewedInSelection
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val vf = FileDocumentManager.getInstance().getFile(editor.document) ?: return
        val selected = EditorSelectionHelper.getSelectedLines(editor)
        EzCrProjectService.getInstance(project).setLinesReviewed(vf, selected, reviewed = true)
    }
}

/**
 * Right-click / shortcut action: Release (unmark) Reviewed status on selected lines back to Unreviewed.
 */
class ReleaseLinesReviewAction : AnAction(
    EzCrBundle.pointer("action.releaseReview.text"),
    EzCrBundle.pointer("action.releaseReview.desc"),
    null as Icon?
), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.text = EzCrBundle.msg("action.releaseReview.text")
        e.presentation.description = EzCrBundle.msg("action.releaseReview.desc")

        val project = e.project
        val editor = e.getData(CommonDataKeys.EDITOR)
        if (project == null || editor == null) {
            e.presentation.isEnabledAndVisible = false
            return
        }
        val vf = FileDocumentManager.getInstance().getFile(editor.document)
        val snap = vf?.let { EzCrProjectService.getInstance(project).getSnapshotForVirtualFile(it) }
        if (snap == null || !snap.isChanged) {
            e.presentation.isEnabled = false
            e.presentation.isVisible = !e.isFromContextMenu
            return
        }

        val selected = EditorSelectionHelper.getSelectedLines(editor)
        val minSel = selected.minOrNull() ?: 0
        val maxSel = selected.maxOrNull() ?: 0

        val hasReviewedInSelection = selected.any {
            snap.lineStates[it] == LineDiffState.CHANGED_REVIEWED
        } || snap.hunks.any { hunk ->
            hunk.kind == HunkKind.DELETED &&
                hunk.touchesSelectedRange(minSel, maxSel) &&
                hunk.deletionKey?.let { snap.deletedHunkReviewed[it.serialize()] == true } == true
        }

        e.presentation.isVisible = true
        e.presentation.isEnabled = hasReviewedInSelection
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val vf = FileDocumentManager.getInstance().getFile(editor.document) ?: return
        val selected = EditorSelectionHelper.getSelectedLines(editor)
        EzCrProjectService.getInstance(project).setLinesReviewed(vf, selected, reviewed = false)
    }
}

/**
 * Smart single-shortcut action: Toggle Reviewed / Unreviewed status on selected changed lines.
 */
class ToggleLinesReviewAction : AnAction(
    EzCrBundle.pointer("action.toggleReview.text"),
    EzCrBundle.pointer("action.toggleReview.desc"),
    null as Icon?
), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.text = EzCrBundle.msg("action.toggleReview.text")
        e.presentation.description = EzCrBundle.msg("action.toggleReview.desc")

        val project = e.project
        val editor = e.getData(CommonDataKeys.EDITOR)
        if (project == null || editor == null) {
            e.presentation.isEnabledAndVisible = false
            return
        }
        val vf = FileDocumentManager.getInstance().getFile(editor.document)
        val snap = vf?.let { EzCrProjectService.getInstance(project).getSnapshotForVirtualFile(it) }
        val selected = EditorSelectionHelper.getSelectedLines(editor)
        val minSel = selected.minOrNull() ?: 0
        val maxSel = selected.maxOrNull() ?: 0

        val hasChangedInSelection = snap != null && (
            selected.any { snap.lineStates.containsKey(it) } ||
                snap.hunks.any { it.kind == HunkKind.DELETED && it.touchesSelectedRange(minSel, maxSel) }
            )

        e.presentation.isVisible = !e.isFromContextMenu || (snap?.isChanged == true)
        e.presentation.isEnabled = hasChangedInSelection
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val vf = FileDocumentManager.getInstance().getFile(editor.document) ?: return
        val selected = EditorSelectionHelper.getSelectedLines(editor)
        EzCrProjectService.getInstance(project).toggleLinesReviewed(vf, selected)
    }
}

/**
 * Jump to the next unreviewed hunk in the current file or next changed file.
 */
class NextUnreviewedChangeAction : AnAction(
    EzCrBundle.pointer("action.nextUnreviewed.text"),
    EzCrBundle.pointer("action.nextUnreviewed.desc"),
    null as Icon?
), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.text = EzCrBundle.msg("action.nextUnreviewed.text")
        e.presentation.description = EzCrBundle.msg("action.nextUnreviewed.desc")
        val project = e.project
        e.presentation.isEnabledAndVisible = project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR)
        EzCrProjectService.getInstance(project).navigateUnreviewed(editor, forward = true)
    }
}

/**
 * Jump to the previous unreviewed hunk in the current file or previous changed file.
 */
class PrevUnreviewedChangeAction : AnAction(
    EzCrBundle.pointer("action.prevUnreviewed.text"),
    EzCrBundle.pointer("action.prevUnreviewed.desc"),
    null as Icon?
), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.text = EzCrBundle.msg("action.prevUnreviewed.text")
        e.presentation.description = EzCrBundle.msg("action.prevUnreviewed.desc")
        val project = e.project
        e.presentation.isEnabledAndVisible = project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR)
        EzCrProjectService.getInstance(project).navigateUnreviewed(editor, forward = false)
    }
}

/**
 * Mark all changed lines in the current file as Reviewed.
 */
class MarkCurrentFileReviewedAction : AnAction(
    EzCrBundle.pointer("action.markFileReviewed.text"),
    EzCrBundle.pointer("action.markFileReviewed.desc"),
    null as Icon?
), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.text = EzCrBundle.msg("action.markFileReviewed.text")
        e.presentation.description = EzCrBundle.msg("action.markFileReviewed.desc")

        val project = e.project
        val vf = e.getData(CommonDataKeys.VIRTUAL_FILE)
        val snap = if (project != null && vf != null) {
            EzCrProjectService.getInstance(project).getSnapshotForVirtualFile(vf)
        } else {
            null
        }
        e.presentation.isVisible = !e.isFromContextMenu || (snap?.isChanged == true)
        e.presentation.isEnabled = snap != null && snap.unreviewedUnits > 0
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val vf = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        val snap = EzCrProjectService.getInstance(project).getSnapshotForVirtualFile(vf) ?: return
        EzCrProjectService.getInstance(project).setSnapshotsReviewed(listOf(snap), reviewed = true)
    }
}

/**
 * Release all Reviewed marks in the current file.
 */
class ReleaseCurrentFileReviewAction : AnAction(
    EzCrBundle.pointer("action.releaseFileReview.text"),
    EzCrBundle.pointer("action.releaseFileReview.desc"),
    null as Icon?
), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.text = EzCrBundle.msg("action.releaseFileReview.text")
        e.presentation.description = EzCrBundle.msg("action.releaseFileReview.desc")

        val project = e.project
        val vf = e.getData(CommonDataKeys.VIRTUAL_FILE)
        val snap = if (project != null && vf != null) {
            EzCrProjectService.getInstance(project).getSnapshotForVirtualFile(vf)
        } else {
            null
        }
        e.presentation.isVisible = !e.isFromContextMenu || (snap?.isChanged == true)
        e.presentation.isEnabled = snap != null && snap.reviewedUnits > 0
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val vf = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        val snap = EzCrProjectService.getInstance(project).getSnapshotForVirtualFile(vf) ?: return
        EzCrProjectService.getInstance(project).setSnapshotsReviewed(listOf(snap), reviewed = false)
    }
}

/**
 * Open side-by-side Diff view comparing the current file against the baseline branch (`origin/master`).
 */
class CompareFileWithBaseAction : AnAction(
    EzCrBundle.pointer("action.compareWithBase.text"),
    EzCrBundle.pointer("action.compareWithBase.desc"),
    null as Icon?
), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.text = EzCrBundle.msg("action.compareWithBase.text")
        e.presentation.description = EzCrBundle.msg("action.compareWithBase.desc")

        val project = e.project
        val vf = e.getData(CommonDataKeys.VIRTUAL_FILE)
        val snap = if (project != null && vf != null) {
            EzCrProjectService.getInstance(project).getSnapshotForVirtualFile(vf)
        } else {
            null
        }
        e.presentation.isVisible = !e.isFromContextMenu || (snap?.isChanged == true)
        e.presentation.isEnabled = snap != null && snap.isChanged
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val vf = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        val snap = EzCrProjectService.getInstance(project).getSnapshotForVirtualFile(vf) ?: return
        EzCrProjectService.getInstance(project).openDiffWithBase(snap)
    }
}

/**
 * Toggle editor review line highlighting on/off without clearing saved review progress.
 */
class ToggleReviewHighlightingAction : ToggleAction(
    EzCrBundle.pointer("action.toggleHighlight.text"),
    EzCrBundle.pointer("action.toggleHighlight.desc"),
    AllIcons.Actions.Show
), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        super.update(e)
        val textKey = if (e.isFromActionToolbar) {
            if (isSelected(e)) "tw.editorMarks.hide" else "tw.editorMarks.show"
        } else {
            "action.toggleHighlight.text"
        }
        e.presentation.text = EzCrBundle.msg(textKey)
        e.presentation.description = EzCrBundle.msg("action.toggleHighlight.desc")
    }

    override fun isSelected(e: AnActionEvent): Boolean = EzCrPreferences.getInstance().currentState.highlightingEnabled

    override fun setSelected(e: AnActionEvent, state: Boolean) {
        EzCrPreferences.getInstance().setHighlightingEnabled(state)
    }
}
