package pub.izumi.ezcr.actions

import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.vcs.log.VcsLogDataKeys
import git4idea.GitBranch
import git4idea.GitReference
import git4idea.GitRemoteBranch
import git4idea.GitTag
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.service.EzCrProjectService
import pub.izumi.ezcr.state.EzCrSettingsService

/**
 * Action displayed in IDEA's `Git.Branch` popup menu:
 * - Git History (`Git -> Log`) left Branches tree (local & remote branches, tags)
 * - Top/Bottom Git Branches widget popup
 * - Git History commit row `Branch '...'` submenu
 */
class SetGitBranchAsBaselineAction : AnAction(), DumbAware {

    private data class SelectedRef(val ref: String, val isTag: Boolean)

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val selected = extractBranchOrTagFromEvent(e)
        if (project == null || selected == null) {
            e.presentation.isEnabledAndVisible = false
            return
        }

        val currentTarget = EzCrSettingsService.getInstance(project).currentState.targetBranch
        val isAlreadyActive = currentTarget.isNotBlank() && currentTarget == selected.ref

        e.presentation.text = when {
            isAlreadyActive -> EzCrBundle.msg("git.setBranchBaseline.active", selected.ref)
            selected.isTag -> EzCrBundle.msg("git.setTagBaseline", selected.ref)
            else -> EzCrBundle.msg("git.setBranchBaseline", selected.ref)
        }
        e.presentation.isEnabledAndVisible = true
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val selected = extractBranchOrTagFromEvent(e) ?: return
        applyOrResetBaseline(project, selected.ref, selected.ref)
    }

    private fun extractBranchOrTagFromEvent(e: AnActionEvent): SelectedRef? {
        when (val ref = e.getData(SELECTED_REF)) {
            is GitRemoteBranch -> return SelectedRef(ref.nameForLocalOperations, isTag = false)
            is GitBranch -> return SelectedRef(ref.name, isTag = false)
            is GitTag -> return SelectedRef(ref.name, isTag = true)
        }

        val gitBranches = e.getData(LEGACY_BRANCHES)
        if (!gitBranches.isNullOrEmpty()) {
            val single = gitBranches.singleOrNull() ?: return null
            val refName = if (single is GitRemoteBranch) single.nameForLocalOperations else single.name
            return SelectedRef(refName, isTag = false)
        }

        val gitTags = e.getData(LEGACY_TAGS)
        if (!gitTags.isNullOrEmpty()) {
            val tag = gitTags.singleOrNull() ?: return null
            return SelectedRef(tag.name, isTag = true)
        }

        val logBranches = e.getData(VcsLogDataKeys.VCS_LOG_BRANCHES)
            ?.filter { it.name != "HEAD" }
        if (!logBranches.isNullOrEmpty()) {
            val single = logBranches.singleOrNull() ?: return null
            return SelectedRef(single.name, isTag = false)
        }

        return null
    }

    companion object {
        // IDEA 2026.3 supplies one ref. Earlier Git menus supply separate branch and tag lists.
        private val SELECTED_REF = DataKey.create<GitReference>("Git.Selected.Ref")
        private val LEGACY_BRANCHES = DataKey.create<List<GitBranch>>("Git.Branches")
        private val LEGACY_TAGS = DataKey.create<List<GitTag>>("Git.Tags")

        fun applyOrResetBaseline(project: Project, ref: String, displayLabel: String) {
            val settings = EzCrSettingsService.getInstance(project)
            val service = EzCrProjectService.getInstance(project)
            if (settings.currentState.targetBranch == ref) {
                val answer = Messages.showYesNoDialog(
                    project,
                    EzCrBundle.msg("git.resetBaseline.confirm.msg", displayLabel),
                    EzCrBundle.msg("git.resetBaseline.confirm.title"),
                    Messages.getQuestionIcon()
                )
                if (answer == Messages.YES) {
                    service.clearAllCurrentScopeReviews()
                }
            } else {
                service.activateBaseline(ref, displayLabel)
            }
        }
    }
}

/**
 * Dynamic context menu group inside IDEA's Git History commit table (`Vcs.Log.ContextMenu`).
 * Allows right-clicking any commit row in Git History to create a Review Baseline from:
 * 1. Any branch pointing to that commit (e.g. `origin/develop`, `release/1.0`, `master`), and/or
 * 2. That exact commit hash directly!
 */
class GitLogContextBaselineActionGroup : ActionGroup(), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun getChildren(e: AnActionEvent?): Array<AnAction> {
        if (e == null) return EMPTY_ARRAY
        val project = e.project ?: return EMPTY_ARRAY

        val actions = ArrayList<AnAction>()

        // 1. Offer 1-click baseline creation for every branch badge on the right-clicked commit row
        val branchesOnCommit = e.getData(VcsLogDataKeys.VCS_LOG_BRANCHES)
            ?.map { it.name }
            ?.filter { it.isNotBlank() && it != "HEAD" }
            ?.distinct()
            .orEmpty()

        val activeRef = EzCrSettingsService.getInstance(project).currentState.targetBranch

        for (branchName in branchesOnCommit) {
            val label = if (branchName == activeRef) {
                EzCrBundle.msg("git.setBranchBaseline.active", branchName)
            } else {
                EzCrBundle.msg("git.setBranchBaseline", branchName)
            }
            actions.add(object : AnAction(label), DumbAware {
                override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
                override fun actionPerformed(ev: AnActionEvent) {
                    SetGitBranchAsBaselineAction.applyOrResetBaseline(project, branchName, branchName)
                }
            })
        }

        // 2. Offer baseline creation directly from the selected commit SHA as well
        val selectedCommit = e.getData(VcsLogDataKeys.VCS_LOG_COMMIT_SELECTION)
            ?.commits
            ?.singleOrNull()
        if (selectedCommit != null) {
            val fullSha = selectedCommit.hash.asString()
            val shortSha = selectedCommit.hash.toShortString()
            val commitDisplay = "commit $shortSha"
            val label = if (activeRef == fullSha) {
                EzCrBundle.msg("git.setBranchBaseline.active", commitDisplay)
            } else {
                EzCrBundle.msg("git.setCommitBaseline", shortSha)
            }
            actions.add(object : AnAction(label), DumbAware {
                override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
                override fun actionPerformed(ev: AnActionEvent) {
                    SetGitBranchAsBaselineAction.applyOrResetBaseline(project, fullSha, commitDisplay)
                }
            })
        }

        // 3. If a baseline is currently active, allow closing it right from Git History
        if (activeRef.isNotBlank() && actions.isNotEmpty()) {
            val activeLabel = EzCrSettingsService.getInstance(project).currentState.targetDisplayLabel
                .ifBlank { activeRef }
            actions.add(object : AnAction(EzCrBundle.msg("git.clearBaseline", activeLabel)), DumbAware {
                override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
                override fun actionPerformed(ev: AnActionEvent) {
                    EzCrProjectService.getInstance(project).closeActiveBaseline()
                }
            })
        }

        if (actions.isEmpty()) return EMPTY_ARRAY
        return (listOf(Separator.getInstance()) + actions + listOf(Separator.getInstance())).toTypedArray()
    }
}

/**
 * Closes/clears the currently active Review Baseline (preserving saved review records in workspace state).
 */
class CloseActiveBaselineAction : AnAction(), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        if (project == null) {
            e.presentation.isEnabledAndVisible = false
            return
        }
        val settings = EzCrSettingsService.getInstance(project)
        val hasBase = settings.hasActiveBaseline
        val activeLabel = settings.currentState.targetDisplayLabel
            .ifBlank { settings.currentState.targetBranch }

        e.presentation.text = if (hasBase) {
            EzCrBundle.msg("git.clearBaseline", activeLabel)
        } else {
            EzCrBundle.msg("git.clearBaseline.short")
        }
        e.presentation.isEnabled = hasBase
        e.presentation.isVisible = hasBase || !e.isFromContextMenu
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        EzCrProjectService.getInstance(project).closeActiveBaseline()
    }
}
