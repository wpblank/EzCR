package pub.izumi.ezcr.ui

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogBuilder
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.InputValidatorEx
import com.intellij.openapi.ui.Messages
import git4idea.repo.GitRepository
import pub.izumi.ezcr.git.EzCrGitService
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.service.EzCrProjectService
import pub.izumi.ezcr.state.EzCrSettingsService
import pub.izumi.ezcr.state.ReviewProject

object ReviewProjectUi {
    fun active(project: Project, repo: GitRepository): ReviewProject? =
        EzCrSettingsService.getInstance(project).projectFor(repo.root.path, repo.currentBranchName)?.takeIf { it.enabled }

    fun chooseRepository(project: Project, repos: List<GitRepository>): GitRepository? {
        if (repos.size <= 1) return repos.singleOrNull()
        val paths = repos.map { it.root.presentableUrl }.toTypedArray()
        val selector = ComboBox(paths)
        val confirmed = DialogBuilder(project).title(EzCrBundle.msg("projects.chooseRepo")).centerPanel(selector).showAndGet()
        return if (confirmed) repos.getOrNull(selector.selectedIndex) else null
    }

    fun createOrResume(project: Project, repo: GitRepository, branch: String?, target: String): Boolean {
        val service = EzCrProjectService.getInstance(project)
        if (branch == null) {
            service.notifyInfo(EzCrBundle.msg("projects.detached"))
            return false
        }
        val settings = EzCrSettingsService.getInstance(project)
        val git = EzCrGitService.getInstance(project)
        val root = repo.root.path
        val existing = settings.projectFor(root, branch)
        if (repo.currentBranchName != branch) {
            service.notifyInfo(EzCrBundle.msg("projects.changed"))
            return false
        }
        if (existing != null && existing.targetBranch != target.trim()) {
            service.notifyInfo(EzCrBundle.msg("projects.locked", existing.localBranch, existing.targetBranch))
            return false
        }
        val name = if (existing == null && settings.currentState.reviewProjects.any { it.repoRoot == root }) {
            askName(project, root, branch, target, "") ?: return false
        } else null
        if (repo !in git.getRepositories() || repo.currentBranchName != branch || existing !== settings.projectFor(root, branch)) {
            service.notifyInfo(EzCrBundle.msg("projects.changed"))
            return false
        }
        val saved = settings.createOrResumeProject(root, branch, target, name)
        if (saved && (existing?.targetBranch != target || !existing.enabled)) {
            service.notifyInfo(EzCrBundle.msg("notify.baselineCreated", settings.projectFor(root, branch)!!.description()))
        }
        return saved
    }

    private fun askName(project: Project, root: String, branch: String, target: String, initial: String): String? {
        val settings = EzCrSettingsService.getInstance(project)
        return Messages.showInputDialog(
            project, EzCrBundle.msg("projects.namePrompt", branch, target), EzCrBundle.msg("projects.title"),
            Messages.getQuestionIcon(), initial, object : InputValidatorEx {
                override fun checkInput(inputString: String) = settings.nameAvailable(root, branch, inputString)
                override fun canClose(inputString: String) = checkInput(inputString)
                override fun getErrorText(inputString: String): String? =
                    if (inputString.isNotBlank() && !checkInput(inputString)) EzCrBundle.msg("projects.duplicate") else null
            }
        )?.trim()
    }

    fun confirmReset(project: Project, entry: ReviewProject) {
        val answer = Messages.showYesNoDialog(project, EzCrBundle.msg("tw.clearAll.confirm.msg", entry.description()),
            EzCrBundle.msg("tw.clearAll.confirm.title"), Messages.getQuestionIcon())
        if (answer == Messages.YES) EzCrProjectService.getInstance(project).clearProjectReviews(entry)
    }

    private fun action(label: String, run: () -> Unit): AnAction = object : AnAction(label), DumbAware {
        override fun getActionUpdateThread() = ActionUpdateThread.BGT
        override fun actionPerformed(e: AnActionEvent) = run()
    }

    private fun addProjectActions(menu: DefaultActionGroup, project: Project, repo: GitRepository?, entry: ReviewProject, afterAction: () -> Unit) {
        val settings = EzCrSettingsService.getInstance(project)
        if (repo?.currentBranchName == entry.localBranch) {
            if (entry.enabled) {
                menu.add(action(EzCrBundle.msg("git.clearBaseline.short")) {
                    EzCrProjectService.getInstance(project).closeProject(entry)
                    afterAction()
                })
            } else {
                menu.add(action(EzCrBundle.msg("projects.resume")) {
                    if (settings.projectFor(entry.repoRoot, entry.localBranch) === entry) {
                        createOrResume(project, repo, entry.localBranch, entry.targetBranch)
                    }
                    afterAction()
                })
            }
        }
        menu.add(action(EzCrBundle.msg("projects.rename")) {
            askName(project, entry.repoRoot, entry.localBranch, entry.targetBranch, entry.displayName())?.let {
                settings.renameProject(entry, it)
            }
            afterAction()
        })
        menu.add(action(EzCrBundle.msg("projects.delete")) {
            val answer = Messages.showDialog(project,
                EzCrBundle.msg("projects.deleteConfirm", entry.displayName(), entry.localBranch, entry.repoRoot),
                EzCrBundle.msg("projects.deleteTitle"), arrayOf(EzCrBundle.msg("projects.deleteButton"), Messages.getCancelButton()),
                1, Messages.getWarningIcon())
            if (answer == 0) EzCrProjectService.getInstance(project).deleteProject(entry, afterAction)
        })
    }

    /** In the tool window project rows select the visible review. Other entry points open its actions. */
    fun projectMenu(
        project: Project,
        selected: ReviewProject? = null,
        onSelect: ((ReviewProject?) -> Unit)? = null,
        afterAction: () -> Unit = {}
    ): DefaultActionGroup {
        val group = DefaultActionGroup()
        val git = EzCrGitService.getInstance(project)
        val repos = git.getRepositories().associateBy { it.root.path }
        val settings = EzCrSettingsService.getInstance(project)
        val saved = settings.currentState.reviewProjects.groupBy { it.repoRoot }
        val roots = repos.keys + saved.keys
        if (onSelect != null && repos.values.count { active(project, it) != null } > 1) {
            group.add(action(EzCrBundle.msg("projects.all")) { onSelect(null) })
        }
        for (root in roots) {
            val repo = repos[root]
            val menu = if (roots.size == 1) group else DefaultActionGroup(repo?.root?.presentableUrl ?: root, true).also { group.add(it) }
            for (entry in saved[root].orEmpty()) {
                val label = if (!entry.enabled) EzCrBundle.msg("projects.paused", entry.displayName()) else entry.displayName()
                if (onSelect != null) {
                    menu.add(action(if (entry == selected) "✓ $label" else label) { onSelect(entry) })
                } else {
                    val actions = DefaultActionGroup(entry.description(), true)
                    addProjectActions(actions, project, repo, entry, afterAction)
                    menu.add(actions)
                }
            }
            val branch = repo?.currentBranchName
            if (repo != null && branch != null && settings.projectFor(root, branch) == null) {
                val create = DefaultActionGroup(EzCrBundle.msg("projects.create", branch), true)
                for (target in git.listAvailableBranchNames(repo)) {
                    create.add(action(target) {
                        if (createOrResume(project, repo, branch, target)) {
                            onSelect?.invoke(settings.projectFor(root, branch))
                            afterAction()
                        }
                    })
                }
                menu.add(create)
            } else if (repo != null && branch == null && saved[root].isNullOrEmpty()) {
                menu.addSeparator(EzCrBundle.msg("projects.detached"))
            }
        }
        if (onSelect != null && selected != null) {
            group.addSeparator(selected.displayName())
            addProjectActions(group, project, repos[selected.repoRoot], selected, afterAction)
        }
        return group
    }
}
