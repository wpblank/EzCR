package pub.izumi.ezcr.ui.statusbar

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.ListPopup
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.impl.status.EditorBasedStatusBarPopup
import kotlinx.coroutines.CoroutineScope
import pub.izumi.ezcr.coverage.CoverageListener
import pub.izumi.ezcr.coverage.EzCrCoverageService
import pub.izumi.ezcr.coverage.EzCrDisplayMode
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.service.EzCrProjectService
import pub.izumi.ezcr.state.EzCrChangeListener
import pub.izumi.ezcr.state.EzCrRefreshListener
import pub.izumi.ezcr.ui.ReviewProjectUi
import pub.izumi.ezcr.ui.settings.EzCrSettingsConfigurable

class EzCrStatusBarWidgetFactory : StatusBarWidgetFactory {
    override fun getId(): String = EzCrStatusBarWidget.WIDGET_ID

    override fun getDisplayName(): String = EzCrBundle.msg("plugin.name")

    override fun isAvailable(project: Project): Boolean = true

    override fun createWidget(project: Project, scope: CoroutineScope): StatusBarWidget =
        EzCrStatusBarWidget(project, scope)
}

class EzCrStatusBarWidget(project: Project, scope: CoroutineScope) :
    EditorBasedStatusBarPopup(project, false, scope) {

    companion object {
        const val WIDGET_ID = "EzCrStatusBarWidget"
    }

    override fun ID(): String = WIDGET_ID

    override fun createInstance(project: Project): StatusBarWidget = EzCrStatusBarWidget(project, scope)

    override fun install(statusBar: StatusBar) {
        super.install(statusBar)
        EzCrProjectService.getInstance(project).initializeIfNeeded()

        val connection = project.messageBus.connect(this)
        connection.subscribe(EzCrChangeListener.TOPIC, object : EzCrChangeListener {
            override fun onReviewSummaryUpdated() {
                update()
            }

            override fun onSettingsChanged() {
                update()
            }

            override fun onLanguageChanged() {
                update()
            }
        })
        connection.subscribe(CoverageListener.TOPIC, CoverageListener { update() })
        connection.subscribe(EzCrRefreshListener.TOPIC, EzCrRefreshListener { update() })
    }

    override fun getWidgetState(file: VirtualFile?): WidgetState {
        val coverage = EzCrCoverageService.getInstance(project)
        if (coverage.mode == EzCrDisplayMode.COVERAGE) {
            return WidgetState(EzCrBundle.msg("coverage.phase.${coverage.phase.name.lowercase()}"),
                EzCrBundle.msg("coverage.mode.traffic"), true)
        }
        val service = EzCrProjectService.getInstance(project)
        service.refreshProgress?.let { progress ->
            return if (progress.totalFiles == null) {
                WidgetState(
                    EzCrBundle.msg("tw.refresh.scanning", EzCrBundle.baselineLabel(progress)),
                    EzCrBundle.msg("status.refresh.scanning"),
                    true
                )
            } else {
                WidgetState(
                    EzCrBundle.msg("tw.refresh.comparing", EzCrBundle.baselineLabel(progress)),
                    EzCrBundle.msg("status.refresh.comparing", progress.processedFiles, progress.totalFiles),
                    true
                )
            }
        }
        val summary = service.getLatestSummary()

        val text = when {
            !summary.hasGitRepo -> EzCrBundle.msg("status.noGit")
            !summary.hasActiveBaseline -> EzCrBundle.msg("status.noBaseline")
            summary.unresolvedProjects.isNotEmpty() ->
                EzCrBundle.msg("projects.unresolved", summary.unresolvedProjects.joinToString())
            summary.totalUnits == 0 -> EzCrBundle.msg("status.clean", summary.projectLabel)
            summary.unreviewedUnits == 0 -> EzCrBundle.msg("status.allReviewed", summary.projectLabel, summary.totalUnits)
            else -> EzCrBundle.msg("status.pending", summary.projectLabel, summary.unreviewedUnits)
        }
        val tooltip = if (summary.hasActiveBaseline) {
            EzCrBundle.msg("status.tooltip", summary.projectLabel, summary.reviewedUnits, summary.totalUnits)
        } else {
            summary.inactiveHint.ifEmpty { EzCrBundle.msg("status.tooltip.noBaseline") }
        }
        return WidgetState(tooltip, text, true)
    }

    override fun createPopup(context: DataContext): ListPopup {
        val group = DefaultActionGroup()

        if (EzCrCoverageService.getInstance(project).mode == EzCrDisplayMode.REVIEW &&
            EzCrProjectService.getInstance(project).getLatestSummary().hasActiveBaseline) {
            group.add(object : AnAction(EzCrBundle.msg("tw.nextUnreviewed")) {
                override fun actionPerformed(e: AnActionEvent) {
                    EzCrProjectService.getInstance(project).navigateUnreviewed(null, forward = true)
                }
            })
        }

        group.add(object : AnAction(EzCrBundle.msg("toolwindow.title")) {
            override fun actionPerformed(e: AnActionEvent) {
                ToolWindowManager.getInstance(project).getToolWindow("EzCR")?.show()
            }
        })

        val branchSubmenu = ReviewProjectUi.projectMenu(project)
        branchSubmenu.templatePresentation.text = EzCrBundle.msg("projects.title")
        branchSubmenu.isPopup = true
        group.addSeparator()
        group.add(branchSubmenu)

        if (EzCrCoverageService.getInstance(project).mode == EzCrDisplayMode.REVIEW &&
            EzCrProjectService.getInstance(project).getLatestSummary().hasActiveBaseline) {
            group.add(ActionManager.getInstance().getAction("EzCR.ToggleReviewHighlighting"))
            group.add(object : AnAction(EzCrBundle.msg("tw.refresh")) {
                override fun actionPerformed(e: AnActionEvent) {
                    EzCrProjectService.getInstance(project).scheduleFullRefresh(10)
                }
            })
        }

        group.addSeparator()
        group.add(object : AnAction(EzCrBundle.msg("tw.openSettings")) {
            override fun actionPerformed(e: AnActionEvent) {
                ShowSettingsUtil.getInstance().showSettingsDialog(project, EzCrSettingsConfigurable::class.java)
            }
        })

        return JBPopupFactory.getInstance().createActionGroupPopup(
            EzCrBundle.msg("plugin.name"),
            group,
            context,
            JBPopupFactory.ActionSelectionAid.SPEEDSEARCH,
            true
        )
    }
}
