package pub.izumi.ezcr.actions

import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.vcs.log.VcsLogDataKeys
import git4idea.GitBranch
import git4idea.GitReference
import git4idea.GitRemoteBranch
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.service.EzCrProjectService
import git4idea.repo.GitRepository
import pub.izumi.ezcr.git.EzCrGitService
import pub.izumi.ezcr.state.EzCrSettingsService
import pub.izumi.ezcr.ui.ReviewProjectUi

private val selectedRepoKey = DataKey.create<GitRepository>("Git.Selected.Repository")
private val affectedReposKey = DataKey.create<List<GitRepository>>("Git.Repositories")

private fun repositories(e: AnActionEvent, project: Project): List<GitRepository> {
    e.getData(selectedRepoKey)?.let { return listOf(it) }
    val git = EzCrGitService.getInstance(project)
    val roots = e.getData(VcsLogDataKeys.VCS_LOG_BRANCHES).orEmpty().map { it.root }.toSet()
    if (roots.isNotEmpty()) return git.getRepositories().filter { it.root in roots }
    return e.getData(affectedReposKey)?.takeIf { it.isNotEmpty() } ?: git.getRepositories()
}

/** A saved pair is managed in its project menu, even while its comparison is closed. */
private fun updateBaselineAction(presentation: Presentation, project: Project, repo: GitRepository?, target: String) {
    val binding = repo?.let { EzCrSettingsService.getInstance(project).projectFor(it.root.path, it.currentBranchName) }
    presentation.text = when {
        binding == null -> EzCrBundle.msg("git.setBranchBaseline", target)
        binding.targetBranch != target -> EzCrBundle.msg("projects.boundBaseline", binding.targetBranch)
        binding.enabled -> EzCrBundle.msg("git.setBranchBaseline.active", target)
        else -> EzCrBundle.msg("projects.resume")
    }
    presentation.isEnabled = binding == null || (!binding.enabled && binding.targetBranch == target)
    presentation.description = if (binding == null) {
        EzCrBundle.msg("git.setBranchBaseline.description", target)
    } else {
        EzCrBundle.msg("projects.locked", binding.localBranch, binding.targetBranch)
    }
}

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

        e.presentation.isVisible = true
        updateBaselineAction(e.presentation, project, repositories(e, project).singleOrNull(), selected)
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val selected = extractBranchFromEvent(e) ?: return
        val repo = ReviewProjectUi.chooseRepository(project, repositories(e, project)) ?: return
        ReviewProjectUi.createOrResume(project, repo, repo.currentBranchName, selected)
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

        val git = EzCrGitService.getInstance(project)
        val branches = e.getData(VcsLogDataKeys.VCS_LOG_BRANCHES).orEmpty()
            .filter { it.type.isBranch && it.name.isNotBlank() && it.name != "HEAD" }
            .distinctBy { it.root to it.name }
        val repos = git.getRepositories().associateBy { it.root }
        for (ref in branches) {
            val repo = repos[ref.root] ?: continue
            val localBranch = repo.currentBranchName
            actions.add(object : AnAction(), DumbAware {
                override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
                override fun update(ev: AnActionEvent) {
                    updateBaselineAction(ev.presentation, project, repo, ref.name)
                    if (repos.size > 1) ev.presentation.text = "${repo.root.name} · ${ev.presentation.text}"
                    if (repo.currentBranchName != localBranch) ev.presentation.isEnabled = false
                }
                override fun actionPerformed(ev: AnActionEvent) {
                    ReviewProjectUi.createOrResume(project, repo, localBranch, ref.name)
                }
            })
        }
        for (root in branches.map { it.root }.distinct()) {
            val repo = repos[root] ?: continue
            val active = ReviewProjectUi.active(project, repo) ?: continue
            actions.add(object : AnAction(EzCrBundle.msg("git.clearBaseline", active.description())), DumbAware {
                override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
                override fun actionPerformed(ev: AnActionEvent) {
                    EzCrProjectService.getInstance(project).closeProject(active)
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
        val entries = repositories(e, project).mapNotNull { ReviewProjectUi.active(project, it) }
        val hasBase = entries.isNotEmpty()
        val activeLabel = entries.singleOrNull()?.description() ?: EzCrBundle.msg("projects.count", entries.size)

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
        val choices = repositories(e, project).filter { ReviewProjectUi.active(project, it) != null }
        val repo = ReviewProjectUi.chooseRepository(project, choices) ?: return
        ReviewProjectUi.active(project, repo)?.let { EzCrProjectService.getInstance(project).closeProject(it) }
    }
}
