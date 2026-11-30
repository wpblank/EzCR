package pub.izumi.ezcr.ui

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.util.BackgroundTaskUtil
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogBuilder
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.InputValidatorEx
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.Computable
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.components.JBLabel
import com.intellij.util.concurrency.AppExecutorUtil
import git4idea.repo.GitRepository
import pub.izumi.ezcr.git.EzCrGitService
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.model.ReviewBaseline
import pub.izumi.ezcr.service.EzCrProjectService
import pub.izumi.ezcr.state.EzCrSettingsService
import pub.izumi.ezcr.state.ReviewProject
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

object ReviewProjectUi {
    fun active(project: Project, repo: GitRepository): ReviewProject? =
        EzCrSettingsService.getInstance(project).projectFor(repo.root.path, repo.currentBranchName)

    fun chooseRepository(project: Project, repos: List<GitRepository>): GitRepository? {
        if (repos.size <= 1) return repos.singleOrNull()
        val paths = repos.map { it.root.presentableUrl }.toTypedArray()
        val selector = ComboBox(paths)
        val confirmed = DialogBuilder(project).title(EzCrBundle.msg("projects.chooseRepo")).centerPanel(selector).showAndGet()
        return if (confirmed) repos.getOrNull(selector.selectedIndex) else null
    }

    fun resolveCommitInput(project: Project, repo: GitRepository, input: String): ReviewBaseline? {
        val lookup = BackgroundTaskUtil.submitTask(AppExecutorUtil.getAppExecutorService(), EzCrProjectService.getInstance(project), Computable {
            EzCrGitService.getInstance(project).resolveCommit(repo.root, input.trim())
        })
        val hash = try {
            lookup.future.get(75, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            val label = JBLabel(EzCrBundle.msg("git.resolveCommit")).apply { icon = AnimatedIcon.Default.INSTANCE }
            val dialog = DialogBuilder(project).title(EzCrBundle.msg("git.pinCommit")).centerPanel(label)
            dialog.addCancelAction()
            lookup.future.whenComplete { _, _ ->
                ApplicationManager.getApplication().invokeLater({
                    if (!dialog.dialogWrapper.isDisposed) dialog.dialogWrapper.close(DialogWrapper.OK_EXIT_CODE)
                }, ModalityState.any())
            }
            if (!dialog.showAndGet()) {
                lookup.indicator.cancel()
                throw ProcessCanceledException()
            }
            lookup.future.join()
        }
        return hash?.let(ReviewBaseline::commit)
    }

    fun createProject(project: Project, repo: GitRepository, branch: String?, target: ReviewBaseline): Boolean {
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
        if (existing != null && existing.baseline != target) {
            service.notifyInfo(EzCrBundle.msg("projects.locked", existing.localBranch, existing.baseline.label()))
            return false
        }
        val name = if (existing == null && settings.currentState.reviewProjects.any { it.repoRoot == root }) {
            askName(project, root, branch, target.label(), "") ?: return false
        } else null
        if (repo !in git.getRepositories() || repo.currentBranchName != branch || existing !== settings.projectFor(root, branch)) {
            service.notifyInfo(EzCrBundle.msg("projects.changed"))
            return false
        }
        val saved = settings.createProject(root, branch, target, name)
        if (saved && existing == null) {
            settings.projectFor(root, branch)?.let { service.notifyInfo(EzCrBundle.msg("notify.baselineCreated", it.description())) }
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

    private fun addProjectActions(menu: DefaultActionGroup, project: Project, entry: ReviewProject, afterAction: () -> Unit) {
        val settings = EzCrSettingsService.getInstance(project)
        menu.add(action(EzCrBundle.msg("projects.rename")) {
            askName(project, entry.repoRoot, entry.localBranch, entry.baseline.label(), entry.displayName())?.let {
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
                val label = entry.displayName()
                if (onSelect != null) {
                    menu.add(action(if (entry == selected) "✓ $label" else label) { onSelect(entry) })
                } else {
                    val actions = DefaultActionGroup(entry.description(), true)
                    addProjectActions(actions, project, entry, afterAction)
                    menu.add(actions)
                }
            }
            val branch = repo?.currentBranchName
            if (repo != null && branch != null && settings.projectFor(root, branch) == null) {
                val create = DefaultActionGroup(EzCrBundle.msg("projects.create", branch), true)
                fun selectBaseline(target: ReviewBaseline) {
                    if (createProject(project, repo, branch, target)) {
                        onSelect?.invoke(settings.projectFor(root, branch))
                        afterAction()
                    }
                }
                create.add(action(EzCrBundle.msg("git.pinCommit")) {
                    val input = Messages.showInputDialog(project, EzCrBundle.msg("git.commitPrompt"),
                        EzCrBundle.msg("git.pinCommit"), Messages.getQuestionIcon()) ?: return@action
                    val target = resolveCommitInput(project, repo, input)
                    if (target != null) selectBaseline(target)
                    else Messages.showErrorDialog(project, EzCrBundle.msg("git.invalidCommit"), EzCrBundle.msg("git.pinCommit"))
                })
                create.addSeparator(EzCrBundle.msg("baseline.branch"))
                for (target in git.listAvailableBranches(repo)) {
                    create.add(action(target.label()) { selectBaseline(target) })
                }
                menu.add(create)
            } else if (repo != null && branch == null && saved[root].isNullOrEmpty()) {
                menu.addSeparator(EzCrBundle.msg("projects.detached"))
            }
        }
        if (onSelect != null && selected != null) {
            group.addSeparator(selected.displayName())
            addProjectActions(group, project, selected, afterAction)
        }
        return group
    }
}
