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
        settings.migrateLegacy(git.getRepositories().associate { it.root.path to it.currentBranchName })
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
        if (repo !in git.getRepositories() || repo.currentBranchName != branch || existing != settings.projectFor(root, branch)) {
            service.notifyInfo(EzCrBundle.msg("projects.changed"))
            return false
        }
        val saved = settings.createOrResumeProject(root, branch, target, name)
        if (saved && (existing?.targetBranch != target || !existing.enabled)) {
            service.notifyInfo(EzCrBundle.msg("notify.baselineCreated", settings.projectFor(root, branch)!!.description()))
        }
        return saved
    }

    // Older settings may store full Git refs. Keep that spelling so switching back finds the same review scope.
    private fun changeTargets(git: EzCrGitService, repo: GitRepository, entry: ReviewProject): List<String> {
        val ref = entry.targetBranch
        val qualified = ref.startsWith("refs/heads/") || ref.startsWith("refs/remotes/")
        return git.listAvailableBranchNames(repo, fullyQualified = qualified).filter { it != ref }
    }

    private fun confirmBaselineChange(project: Project, repo: GitRepository, entry: ReviewProject, target: String): Boolean {
        val settings = EzCrSettingsService.getInstance(project)
        val service = EzCrProjectService.getInstance(project)
        val git = EzCrGitService.getInstance(project)
        fun stillAvailable() = repo.root.path == entry.repoRoot && repo in git.getRepositories() &&
            repo.currentBranchName == entry.localBranch && settings.projectFor(entry.repoRoot, entry.localBranch) == entry &&
            target in changeTargets(git, repo, entry)

        if (target == entry.targetBranch) return false
        if (!stillAvailable()) {
            service.notifyInfo(EzCrBundle.msg("projects.changed"))
            return false
        }
        val answer = Messages.showDialog(
            project, EzCrBundle.msg("projects.changeConfirm", entry.displayName(), entry.localBranch, entry.targetBranch, target),
            EzCrBundle.msg("projects.changeTitle"), arrayOf(EzCrBundle.msg("projects.changeButton"), Messages.getCancelButton()),
            1, Messages.getWarningIcon()
        )
        if (answer != 0) return false
        if (stillAvailable() && settings.changeBaseline(entry, target)) return true
        service.notifyInfo(EzCrBundle.msg("projects.changed"))
        return false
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

    fun baselineMenu(project: Project, afterAction: () -> Unit = {}): DefaultActionGroup {
        fun action(label: String, run: () -> Unit): AnAction = object : AnAction(label), DumbAware {
            override fun getActionUpdateThread() = ActionUpdateThread.BGT
            override fun actionPerformed(e: AnActionEvent) {
                run()
                afterAction()
            }
        }

        val group = DefaultActionGroup()
        val git = EzCrGitService.getInstance(project)
        val repos = git.getRepositories()
        val settings = EzCrSettingsService.getInstance(project)
        for (repo in repos) {
            val menu = if (repos.size == 1) group else DefaultActionGroup(repo.root.presentableUrl, true).also { group.add(it) }
            val branch = repo.currentBranchName
            val entry = settings.projectFor(repo.root.path, branch)
            val saved = settings.currentState.reviewProjects.filter { it.repoRoot == repo.root.path && it.localBranch.isNotEmpty() }
            if (saved.isNotEmpty()) {
                val projects = DefaultActionGroup(EzCrBundle.msg("projects.saved"), true)
                for (item in saved) {
                    val label = when {
                        !item.enabled -> EzCrBundle.msg("projects.paused", item.description())
                        item == entry -> "✓ ${item.description()}"
                        else -> item.description()
                    }
                    val actions = DefaultActionGroup(label, true)
                    actions.add(action(EzCrBundle.msg("projects.rename")) {
                        askName(project, item.repoRoot, item.localBranch, item.baselineLabel(), item.displayName())?.let {
                            settings.renameProject(item, it)
                        }
                    })
                    if (item == entry) {
                        val alternatives = changeTargets(git, repo, item)
                        if (alternatives.isNotEmpty()) {
                            val change = DefaultActionGroup(EzCrBundle.msg("projects.changeMenu"), true)
                            for (target in alternatives) {
                                change.add(action(target) { confirmBaselineChange(project, repo, item, target) })
                            }
                            actions.add(change)
                        }
                    }
                    if (item == entry && !item.enabled) {
                        actions.add(action(EzCrBundle.msg("projects.resume")) {
                            createOrResume(project, repo, branch, item.targetBranch)
                        })
                    }
                    projects.add(actions)
                }
                menu.add(projects)
                menu.addSeparator()
            }
            if (entry?.enabled == true) {
                menu.add(action(EzCrBundle.msg("git.clearBaseline", entry.displayName())) {
                    EzCrProjectService.getInstance(project).closeProject(entry)
                })
            }
            if (entry != null) continue
            if (branch == null) {
                menu.addSeparator(EzCrBundle.msg("projects.detached"))
                continue
            }
            menu.addSeparator(branch)
            for (target in git.listAvailableBranchNames(repo)) {
                menu.add(action(target) { createOrResume(project, repo, branch, target) })
            }
        }
        return group
    }

}
