package pub.izumi.ezcr.ui.projectview

import com.intellij.ide.projectView.PresentationData
import com.intellij.ide.projectView.ProjectView
import com.intellij.ide.projectView.ProjectViewNode
import com.intellij.ide.projectView.ProjectViewNodeDecorator
import com.intellij.openapi.project.Project
import com.intellij.ui.SimpleTextAttributes
import pub.izumi.ezcr.coverage.CoverageListener
import pub.izumi.ezcr.coverage.EzCrCoverageService
import pub.izumi.ezcr.coverage.EzCrDisplayMode
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.service.EzCrProjectService
import pub.izumi.ezcr.state.EzCrChangeListener
import pub.izumi.ezcr.state.EzCrPreferences
import pub.izumi.ezcr.ui.EzCrColors
import java.util.Collections
import java.util.WeakHashMap

/**
 * Appends compact review status indicators (`[✓ 已Review]` / `[待Review:N]`) next to modified
 * files in IDEA's Project View file explorer without altering VCS file colors.
 */
class EzCrProjectViewNodeDecorator : ProjectViewNodeDecorator {

    companion object {
        private val subscribedProjects: MutableSet<Project> =
            Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap()))
    }

    override fun decorate(node: ProjectViewNode<*>, data: PresentationData) {
        val project = node.project ?: return
        if (project.isDisposed) return

        ensureSubscribed(project)

        if (EzCrCoverageService.getInstance(project).mode != EzCrDisplayMode.REVIEW) return
        if (!EzCrPreferences.getInstance().currentState.decorateProjectTree) return

        val vf = node.virtualFile ?: return
        if (vf.isDirectory) return

        val snap = EzCrProjectService.getInstance(project).getSnapshotForVirtualFile(vf) ?: return
        if (!snap.isChanged) return

        if (data.coloredText.isEmpty() && data.presentableText != null) {
            data.addText(data.presentableText, SimpleTextAttributes.REGULAR_ATTRIBUTES)
        }

        if (snap.isFullyReviewed) {
            data.addText(
                "  [${EzCrBundle.msg("projectView.reviewed")}]",
                SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, EzCrColors.BADGE_REVIEWED_FG)
            )
        } else {
            data.addText(
                "  [${EzCrBundle.msg("projectView.unreviewed", snap.unreviewedUnits)}]",
                SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, EzCrColors.BADGE_UNREVIEWED_FG)
            )
        }
    }

    private fun ensureSubscribed(project: Project) {
        if (!subscribedProjects.add(project)) return
        val service = EzCrProjectService.getInstance(project)
        val connection = project.messageBus.connect(service)
        connection.subscribe(CoverageListener.TOPIC, CoverageListener {
            if (!project.isDisposed) ProjectView.getInstance(project)?.refresh()
        })
        connection.subscribe(EzCrChangeListener.TOPIC, object : EzCrChangeListener {
            override fun onReviewSummaryUpdated() {
                if (!project.isDisposed) {
                    ProjectView.getInstance(project)?.refresh()
                }
            }

            override fun onSettingsChanged() {
                if (!project.isDisposed) {
                    ProjectView.getInstance(project)?.refresh()
                }
            }

            override fun onLanguageChanged() {
                onSettingsChanged()
            }
        })
    }
}
