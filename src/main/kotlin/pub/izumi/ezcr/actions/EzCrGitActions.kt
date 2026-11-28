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
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.service.EzCrProjectService
import pub.izumi.ezcr.state.EzCrSettingsService

/**
 * Action displayed in IDEA's `Git.Branch` popup menu:
 * - Git History (`Git -> Log`) left Branches tree (local & remote branches)
 * - Top/Bottom Git Branches widget popup
 * - Git History commit row `Branch '...'` submenu
 */
class SetGitBranchAsBaselineAction : AnAction(), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val selected = extractBranchFromEvent(e)
        if (project == null || selected == null) {
            e.presentation.isEnabledAndVisible = false
            return
        }

        val currentTarget = EzCrSettingsService.getInstance(project).currentState.targetBranch
        val isAlreadyActive = currentTarget == selected

        e.presentation.text = when {
            isAlreadyActive -> EzCrBundle.msg("git.setBranchBaseline.active", selected)
            else -> EzCrBundle.msg("git.setBranchBaseline", selected)
        }
        e.presentation.isEnabledAndVisible = true
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val selected = extractBranchFromEvent(e) ?: return
        applyOrResetBaseline(project, selected)
    }

    private fun extractBranchFromEvent(e: AnActionEvent): String? {
        when (val ref = e.getData(SELECTED_REF)) {
            is GitRemoteBranch -> return ref.nameForLocalOperations
            is GitBranch -> return ref.name
            null -> Unit
            else -> return null
        }

        val gitBranches = e.getData(LEGACY_BRANCHES)
        if (!gitBranches.isNullOrEmpty()) {
            val single = gitBranches.singleOrNull() ?: return null
            return if (single is GitRemoteBranch) single.nameForLocalOperations else single.name
        }

        return e.getData(VcsLogDataKeys.VCS_LOG_BRANCHES)
            ?.filter { it.type.isBranch && it.name != "HEAD" }
            ?.singleOrNull()?.name
    }

    companion object {
        // IDEA 2026.3 supplies one ref. Earlier Git menus provide a branch list.
        private val SELECTED_REF = DataKey.create<GitReference>("Git.Selected.Ref")
        private val LEGACY_BRANCHES = DataKey.create<List<GitBranch>>("Git.Branches")

        fun applyOrResetBaseline(project: Project, branch: String) {
            val settings = EzCrSettingsService.getInstance(project)
            val service = EzCrProjectService.getInstance(project)
            if (settings.currentState.targetBranch == branch) {
                val answer = Messages.showYesNoDialog(
                    project,
                    EzCrBundle.msg("git.resetBaseline.confirm.msg", branch),
                    EzCrBundle.msg("git.resetBaseline.confirm.title"),
                    Messages.getQuestionIcon()
                )
                if (answer == Messages.YES) {
                    service.clearAllCurrentScopeReviews()
                }
            } else {
                service.activateBaseline(branch)
            }
        }
    }
}

/**
 * Dynamic context menu group inside IDEA's Git History commit table (`Vcs.Log.ContextMenu`).
 * Offers branches pointing to the selected commit as Review Baselines.
 */
class GitLogContextBaselineActionGroup : ActionGroup(), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun getChildren(e: AnActionEvent?): Array<AnAction> {
        if (e == null) return EMPTY_ARRAY
        val project = e.project ?: return EMPTY_ARRAY

        val actions = ArrayList<AnAction>()

        val branchesOnCommit = e.getData(VcsLogDataKeys.VCS_LOG_BRANCHES)
            ?.filter { it.type.isBranch && it.name.isNotBlank() && it.name != "HEAD" }
            ?.map { it.name }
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
                    SetGitBranchAsBaselineAction.applyOrResetBaseline(project, branchName)
                }
            })
        }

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
