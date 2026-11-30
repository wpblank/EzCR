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
import com.intellij.vcs.log.VcsRef
import git4idea.GitBranch
import git4idea.GitReference
import git4idea.log.GitRefManager
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.model.BaselineKind
import pub.izumi.ezcr.model.ReviewBaseline
import git4idea.repo.GitRepository
import pub.izumi.ezcr.git.EzCrGitService
import pub.izumi.ezcr.state.EzCrSettingsService
import pub.izumi.ezcr.ui.ReviewProjectUi
import javax.swing.Icon

private val selectedRepoKey = DataKey.create<GitRepository>("Git.Selected.Repository")
private val affectedReposKey = DataKey.create<List<GitRepository>>("Git.Repositories")

private fun repositories(e: AnActionEvent, project: Project): List<GitRepository> {
    e.getData(selectedRepoKey)?.let { return listOf(it) }
    val git = EzCrGitService.getInstance(project)
    val roots = e.getData(VcsLogDataKeys.VCS_LOG_BRANCHES).orEmpty().map { it.root }.toSet()
    if (roots.isNotEmpty()) return git.getRepositories().filter { it.root in roots }
    return e.getData(affectedReposKey)?.takeIf { it.isNotEmpty() } ?: git.getRepositories()
}

private fun VcsRef.branchTarget(): ReviewBaseline? = when (type) {
    GitRefManager.LOCAL_BRANCH -> ReviewBaseline("refs/heads/$name")
    GitRefManager.REMOTE_BRANCH -> ReviewBaseline("refs/remotes/$name")
    else -> null
}

private fun updateBaselineAction(presentation: Presentation, project: Project, repo: GitRepository?, target: ReviewBaseline) {
    val binding = repo?.let { EzCrSettingsService.getInstance(project).projectFor(it.root.path, it.currentBranchName) }
    val createKey = if (target.kind == BaselineKind.COMMIT) "git.setCommitBaseline" else "git.setBranchBaseline"
    presentation.text = when {
        binding == null -> EzCrBundle.msg(createKey, target.label())
        binding.baseline == target -> EzCrBundle.msg("git.activeBaseline", target.label())
        else -> EzCrBundle.msg("projects.boundBaseline", binding.baseline.label())
    }
    presentation.isEnabled = binding == null && (repo == null || repo.currentBranchName != null)
    presentation.description = when {
        binding != null -> EzCrBundle.msg("projects.locked", binding.localBranch, binding.baseline.label())
        target.kind == BaselineKind.COMMIT -> EzCrBundle.msg("git.setCommitBaseline.description")
        else -> EzCrBundle.msg("git.setBranchBaseline.description", target.label())
    }
}

/**
 * Action displayed in IDEA's `Git.Branch` popup menu:
 * - Git History (`Git -> Log`) left Branches tree (local & remote branches)
 * - Top/Bottom Git Branches widget popup
 * - Git History commit row `Branch '...'` submenu
 */
class SetGitBranchAsBaselineAction : AnAction(
    EzCrBundle.pointer("git.setBranchBaseline.text"),
    EzCrBundle.pointer("git.setBranchBaseline.desc"),
    null as Icon?
), DumbAware {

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
        ReviewProjectUi.createProject(project, repo, repo.currentBranchName, selected)
    }

    private fun extractBranchFromEvent(e: AnActionEvent): ReviewBaseline? {
        when (val ref = e.getData(SELECTED_REF)) {
            is GitBranch -> return ReviewBaseline(ref.fullName)
            null -> Unit
            else -> return null
        }

        val gitBranches = e.getData(LEGACY_BRANCHES)
        if (!gitBranches.isNullOrEmpty()) {
            val single = gitBranches.singleOrNull() ?: return null
            return ReviewBaseline(single.fullName)
        }

        return e.getData(VcsLogDataKeys.VCS_LOG_BRANCHES)
            ?.mapNotNull { it.branchTarget() }?.singleOrNull()
    }

    companion object {
        // IDEA 2026.3 supplies one ref. Earlier Git menus provide a branch list.
        private val SELECTED_REF = DataKey.create<GitReference>("Git.Selected.Ref")
        private val LEGACY_BRANCHES = DataKey.create<List<GitBranch>>("Git.Branches")

    }
}

/** The selected commit may have no branch pointing at it, or several. Offer each choice independently. */
class GitLogContextBaselineActionGroup : ActionGroup(), DumbAware {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun getChildren(e: AnActionEvent?): Array<AnAction> {
        val project = e?.project ?: return EMPTY_ARRAY
        val repos = EzCrGitService.getInstance(project).getRepositories().associateBy { it.root }
        val actions = ArrayList<AnAction>()
        fun addTarget(repo: GitRepository, target: ReviewBaseline) {
            val localBranch = repo.currentBranchName
            actions.add(object : AnAction(), DumbAware {
                override fun getActionUpdateThread() = ActionUpdateThread.BGT
                override fun update(ev: AnActionEvent) {
                    updateBaselineAction(ev.presentation, project, repo, target)
                    if (repos.size > 1) ev.presentation.text = "${repo.root.name} · ${ev.presentation.text}"
                    if (repo.currentBranchName != localBranch) ev.presentation.isEnabled = false
                }
                override fun actionPerformed(ev: AnActionEvent) {
                    ReviewProjectUi.createProject(project, repo, localBranch, target)
                }
            })
        }

        val commit = e.getData(VcsLogDataKeys.VCS_LOG_COMMIT_SELECTION)?.commits?.singleOrNull()
        if (commit != null) repos[commit.root]?.let { addTarget(it, ReviewBaseline.commit(commit.hash.asString())) }
        for (ref in e.getData(VcsLogDataKeys.VCS_LOG_BRANCHES).orEmpty().distinctBy { Triple(it.root, it.type, it.name) }) {
            val repo = repos[ref.root] ?: continue
            ref.branchTarget()?.let { addTarget(repo, it) }
        }
        if (actions.isEmpty()) return EMPTY_ARRAY
        return (listOf(Separator.getInstance()) + actions + listOf(Separator.getInstance())).toTypedArray()
    }
}
