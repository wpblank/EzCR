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
    var targetDisplayLabel: String = "",
    var enabled: Boolean = true
) {
    fun displayName(): String = name.ifEmpty { EzCrBundle.msg("projects.default") }
    fun hasName(candidate: String): Boolean =
        if (name.isEmpty()) EzCrBundle.isDefaultProjectName(candidate) else name.equals(candidate, ignoreCase = true)

    fun baselineLabel(): String = targetDisplayLabel.ifBlank { targetBranch }
    fun description(): String = "${displayName()} · $localBranch → ${baselineLabel()}"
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
        // Read legacy workspace XML until Git roots are available for migration.
        var targetBranch: String = ""
        var targetDisplayLabel: String = ""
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

    /** Detached roots keep their legacy baseline pending until a local branch is checked out. */
    @Synchronized
    fun migrateLegacy(checkedOut: Map<String, String?>) {
        if (checkedOut.isEmpty()) return
        val s = stateBean
        if (s.targetBranch.isNotBlank()) {
            val progress = EzCrReviewStateService.getInstance(project)
            val migrated = mutableListOf<ReviewProject>()
            for ((root, branch) in checkedOut) {
                if (s.reviewProjects.any { it.repoRoot == root }) continue
                val reviewed = progress.reviewedBranchesFor(root, s.targetBranch)
                val defaultBranch = branch ?: reviewed.firstOrNull().orEmpty()
                migrated += ReviewProject(root, defaultBranch, targetBranch = s.targetBranch, targetDisplayLabel = s.targetDisplayLabel)
                for (previous in reviewed.filter { it != defaultBranch }) {
                    var name = previous
                    var suffix = 2
                    while (migrated.any { it.repoRoot == root && it.hasName(name) }) {
                        name = "$previous (${suffix++})"
                    }
                    migrated += ReviewProject(root, previous, name, s.targetBranch, s.targetDisplayLabel)
                }
            }
            s.reviewProjects = s.reviewProjects + migrated
            s.targetBranch = ""
            s.targetDisplayLabel = ""
        }
        if (s.reviewProjects.any { it.localBranch.isEmpty() && checkedOut[it.repoRoot] != null }) {
            s.reviewProjects = s.reviewProjects.map {
                if (it.localBranch.isEmpty()) it.copy(localBranch = checkedOut[it.repoRoot].orEmpty()) else it
            }
        }
    }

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

    /** Compare against the binding shown in the confirmation dialog, including its closed state. */
    fun changeBaseline(expected: ReviewProject, target: String): Boolean {
        val ref = target.trim()
        synchronized(this) {
            if (ref.isEmpty() || ref == expected.targetBranch || projectFor(expected.repoRoot, expected.localBranch) != expected) {
                return false
            }
            replaceProject(expected.copy(targetBranch = ref, targetDisplayLabel = ""))
        }
        publishSettingsChanged()
        return true
    }

    fun renameProject(entry: ReviewProject, name: String): Boolean {
        synchronized(this) {
            val current = projectFor(entry.repoRoot, entry.localBranch) ?: return false
            if (!nameAvailable(entry.repoRoot, entry.localBranch, name)) return false
            if (current.displayName() == name.trim()) return true
            replaceProject(current.copy(name = name.trim()))
        }
        if (!project.isDisposed) project.messageBus.syncPublisher(EzCrChangeListener.TOPIC).onProjectNamesChanged()
        return true
    }

    fun closeProject(entry: ReviewProject): Boolean {
        synchronized(this) {
            if (!entry.enabled || projectFor(entry.repoRoot, entry.localBranch) != entry) return false
            replaceProject(entry.copy(enabled = false))
        }
        publishSettingsChanged()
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
