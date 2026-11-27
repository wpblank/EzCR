package pub.izumi.ezcr.service

import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity

/**
 * Initializes EzCR background listeners and baseline diff scan once a project opens.
 */
class EzCrStartupActivity : ProjectActivity {
    override suspend fun execute(project: Project) {
        if (!project.isDisposed) {
            EzCrProjectService.getInstance(project).initializeIfNeeded()
        }
    }
}
