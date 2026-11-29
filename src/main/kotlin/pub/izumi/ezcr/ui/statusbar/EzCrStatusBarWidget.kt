package pub.izumi.ezcr.ui.statusbar

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.ListPopup
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.util.Consumer
import pub.izumi.ezcr.ui.ReviewProjectUi
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.service.EzCrProjectService
import pub.izumi.ezcr.state.EzCrChangeListener
import pub.izumi.ezcr.state.EzCrRefreshListener
import pub.izumi.ezcr.state.EzCrSettingsService
import pub.izumi.ezcr.ui.settings.EzCrSettingsConfigurable
import java.awt.event.MouseEvent

class EzCrStatusBarWidgetFactory : StatusBarWidgetFactory {
    override fun getId(): String = EzCrStatusBarWidget.WIDGET_ID

    override fun getDisplayName(): String = EzCrBundle.msg("plugin.name")

    override fun isAvailable(project: Project): Boolean = true

    override fun createWidget(project: Project): StatusBarWidget = EzCrStatusBarWidget(project)
}

class EzCrStatusBarWidget(private val project: Project) :
    StatusBarWidget,
    StatusBarWidget.MultipleTextValuesPresentation {

    companion object {
        const val WIDGET_ID = "EzCrStatusBarWidget"
    }

    private var statusBar: StatusBar? = null

    override fun ID(): String = WIDGET_ID

    override fun getPresentation(): StatusBarWidget.WidgetPresentation = this

    override fun install(statusBar: StatusBar) {
        this.statusBar = statusBar
        EzCrProjectService.getInstance(project).initializeIfNeeded()

        val connection = project.messageBus.connect(this)
        connection.subscribe(EzCrChangeListener.TOPIC, object : EzCrChangeListener {
            override fun onReviewSummaryUpdated() {
                this@EzCrStatusBarWidget.statusBar?.updateWidget(WIDGET_ID)
            }

            override fun onSettingsChanged() {
                this@EzCrStatusBarWidget.statusBar?.updateWidget(WIDGET_ID)
            }
        })
        connection.subscribe(EzCrRefreshListener.TOPIC, EzCrRefreshListener {
            this.statusBar?.updateWidget(WIDGET_ID)
        })
    }

    override fun getSelectedValue(): String {
        val service = EzCrProjectService.getInstance(project)
        service.refreshProgress?.let { progress ->
            return if (progress.totalFiles == null) {
                EzCrBundle.msg("status.refresh.scanning")
            } else {
                EzCrBundle.msg("status.refresh.comparing", progress.processedFiles, progress.totalFiles)
            }
        }
        val summary = service.getLatestSummary()
        val settings = EzCrSettingsService.getInstance(project).currentState

        if (!summary.hasGitRepo) {
            return EzCrBundle.msg("status.noGit")
        }
        if (!summary.hasActiveBaseline) {
            return EzCrBundle.msg("status.noBaseline")
        }
        if (summary.unresolvedProjects.isNotEmpty()) return EzCrBundle.msg("projects.unresolved", summary.unresolvedProjects.joinToString())
        if (!settings.highlightingEnabled) {
            return EzCrBundle.msg("status.off", summary.projectLabel)
        }
        if (summary.totalUnits == 0) {
            return EzCrBundle.msg("status.clean", summary.projectLabel)
        }
        return if (summary.unreviewedUnits == 0) {
            EzCrBundle.msg("status.allReviewed", summary.projectLabel, summary.totalUnits)
        } else {
            EzCrBundle.msg("status.pending", summary.projectLabel, summary.unreviewedUnits)
        }
    }

    override fun getTooltipText(): String {
        val service = EzCrProjectService.getInstance(project)
        service.refreshProgress?.let {
            return EzCrBundle.msg(if (it.totalFiles == null) "tw.refresh.scanning" else "tw.refresh.comparing", it.baselineLabel)
        }
        val summary = service.getLatestSummary()
        if (!summary.hasActiveBaseline) {
            return summary.inactiveHint.ifEmpty { EzCrBundle.msg("status.tooltip.noBaseline") }
        }
        return EzCrBundle.msg(
            "status.tooltip",
            summary.projectLabel,
            summary.reviewedUnits,
            summary.totalUnits
        )
    }

    override fun getPopup(): ListPopup {
        val group = DefaultActionGroup()
        val settingsService = EzCrSettingsService.getInstance(project)

        if (EzCrProjectService.getInstance(project).getLatestSummary().hasActiveBaseline) {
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

        val branchSubmenu = ReviewProjectUi.baselineMenu(project)
        branchSubmenu.templatePresentation.text = EzCrBundle.msg("projects.title")
        branchSubmenu.isPopup = true
        group.addSeparator()
        group.add(branchSubmenu)

        if (EzCrProjectService.getInstance(project).getLatestSummary().hasActiveBaseline) {
            group.add(object : AnAction(EzCrBundle.msg("action.toggleHighlight.text")) {
                override fun actionPerformed(e: AnActionEvent) {
                    settingsService.updateSettings {
                        it.highlightingEnabled = !it.highlightingEnabled
                    }
                }
            })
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
            DataContext.EMPTY_CONTEXT,
            JBPopupFactory.ActionSelectionAid.SPEEDSEARCH,
            true
        )
    }

    override fun getClickConsumer(): Consumer<MouseEvent>? = null

    override fun dispose() {
        statusBar = null
    }
}
