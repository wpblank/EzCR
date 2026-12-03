package pub.izumi.ezcr.coverage

import com.intellij.openapi.project.Project

/** Optional Java integration; other IntelliJ-based IDEs can keep using Review. */
interface CoverageLauncher {
    fun canLaunch(): Boolean
    fun launch()

    companion object {
        fun getInstance(project: Project): CoverageLauncher? = project.getService(CoverageLauncher::class.java)
    }
}
