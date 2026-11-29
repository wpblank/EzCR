package pub.izumi.ezcr.state

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.model.FileListViewMode
import pub.izumi.ezcr.model.UiLanguage

/** A saved comparison for one checkout. Empty name is the localized default project. */
data class ReviewProject(
    var repoRoot: String = "",
    var localBranch: String = "",
    var name: String = "",
    var targetBranch: String = "",
    var enabled: Boolean = true
) {
    fun displayName(): String = name.ifEmpty { EzCrBundle.msg("projects.default") }
    fun hasName(candidate: String): Boolean =
        if (name.isEmpty()) EzCrBundle.isDefaultProjectName(candidate) else name.equals(candidate, ignoreCase = true)

    fun branchPair(): String = "$localBranch → $targetBranch"
    fun description(): String = "${displayName()} · ${branchPair()}"
}

/**
 * Project-scoped EzCR settings stored strictly in `StoragePathMacros.WORKSPACE_FILE`
 * (`.idea/workspace.xml` / local IDE workspace storage), completely isolated from Git.
 */
@Service(Service.Level.PROJECT)
@State(
    name = "EzCrSettingsState",
    storages = [Storage(StoragePathMacros.WORKSPACE_FILE)]
)
class EzCrSettingsService(private val project: Project) :
    PersistentStateComponent<EzCrSettingsService.StateBean> {

    class StateBean {
        @Volatile var reviewProjects: List<ReviewProject> = emptyList()
        var includeUntrackedFiles: Boolean = false
        var language: UiLanguage = UiLanguage.ZH_CN
        var highlightingEnabled: Boolean = true
        var showLineBackground: Boolean = true
        var showGutterMarkers: Boolean = true
        var showScrollbarStripes: Boolean = true
        var decorateProjectTree: Boolean = true
        var ignoreTrimWhitespace: Boolean = false
        var fileListViewMode: FileListViewMode = FileListViewMode.LIST

        // Optional RGB overrides (-1 means use theme-aware default color)
        var customUnreviewedBgLightRgb: Int = -1
        var customUnreviewedBgDarkRgb: Int = -1
        var customUnreviewedGutterRgb: Int = -1
        var customReviewedBgLightRgb: Int = -1
        var customReviewedBgDarkRgb: Int = -1
        var customReviewedGutterRgb: Int = -1
    }

    @Volatile private var stateBean = StateBean()

    override fun getState(): StateBean = stateBean

    override fun loadState(state: StateBean) {
        stateBean = state
        EzCrBundle.configuredLanguage = stateBean.language
    }

    override fun noStateLoaded() {
        EzCrBundle.configuredLanguage = stateBean.language
    }

    val currentState: StateBean
        get() = stateBean

    fun projectFor(root: String, branch: String?): ReviewProject? =
        branch?.let { stateBean.reviewProjects.firstOrNull { it.repoRoot == root && it.localBranch == branch } }

    fun nameAvailable(root: String, branch: String, name: String): Boolean =
        name.isNotBlank() && stateBean.reviewProjects.none {
            it.repoRoot == root && it.localBranch != branch && it.hasName(name.trim())
        }

    /** Ordinary baseline selection can create a project or resume its original branch pair. */
    fun createOrResumeProject(root: String, branch: String, target: String, newName: String? = null): Boolean {
        val ref = target.trim()
        if (branch.isBlank() || ref.isEmpty()) return false
        synchronized(this) {
            val previous = projectFor(root, branch)
            if (previous != null) {
                if (previous.targetBranch != ref) return false
                if (previous.enabled) return true
                replaceProject(previous.copy(enabled = true))
            } else {
                val first = stateBean.reviewProjects.none { it.repoRoot == root }
                val name = when {
                    first -> ""
                    newName != null && nameAvailable(root, branch, newName) -> newName.trim()
                    else -> return false
                }
                replaceProject(ReviewProject(root, branch, name, ref))
            }
        }
        publishSettingsChanged()
        return true
    }

    fun renameProject(entry: ReviewProject, name: String): Boolean {
        synchronized(this) {
            val current = projectFor(entry.repoRoot, entry.localBranch)
            if (current !== entry) return false
            if (!nameAvailable(entry.repoRoot, entry.localBranch, name)) return false
            if (current.displayName() == name.trim()) return true
            replaceProject(current.copy(name = name.trim()))
        }
        if (!project.isDisposed) project.messageBus.syncPublisher(EzCrChangeListener.TOPIC).onProjectNamesChanged()
        return true
    }

    fun closeProject(entry: ReviewProject): Boolean {
        synchronized(this) {
            if (!entry.enabled || projectFor(entry.repoRoot, entry.localBranch) !== entry) return false
            replaceProject(entry.copy(enabled = false))
        }
        publishSettingsChanged()
        return true
    }

    @Synchronized
    internal fun deleteProject(entry: ReviewProject): Boolean {
        if (projectFor(entry.repoRoot, entry.localBranch) !== entry) return false
        EzCrReviewStateService.getInstance(project).clearProjectScopes(entry.repoRoot, entry.localBranch)
        stateBean.reviewProjects = stateBean.reviewProjects - entry
        return true
    }

    private fun replaceProject(entry: ReviewProject) {
        val existing = stateBean.reviewProjects
        val index = existing.indexOfFirst { it.repoRoot == entry.repoRoot && it.localBranch == entry.localBranch }
        stateBean.reviewProjects = existing.toMutableList().apply {
            if (index < 0) add(entry) else set(index, entry)
        }
    }

    /**
     * Persists tool-window file list presentation style without triggering a Git baseline re-diff.
     */
    fun setFileListViewMode(mode: FileListViewMode) {
        stateBean.fileListViewMode = mode
    }

    fun updateSettings(mutator: (StateBean) -> Unit) {
        mutator(stateBean)
        EzCrBundle.configuredLanguage = stateBean.language
        publishSettingsChanged()
    }

    private fun publishSettingsChanged() {
        if (!project.isDisposed) {
            project.messageBus.syncPublisher(EzCrChangeListener.TOPIC).onSettingsChanged()
        }
    }

    companion object {
        fun getInstance(project: Project): EzCrSettingsService = project.service()
    }
}
