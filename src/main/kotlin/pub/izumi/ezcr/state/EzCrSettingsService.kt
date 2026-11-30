package pub.izumi.ezcr.state

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import pub.izumi.ezcr.i18n.EzCrBundle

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

/** Stores review projects and their branch bindings in the project directory. */
@Service(Service.Level.PROJECT)
@State(
    name = "EzCrSettingsState",
    storages = [Storage(EZCR_STORAGE_FILE)]
)
class EzCrSettingsService(private val project: Project) :
    PersistentStateComponent<EzCrSettingsService.StateBean> {

    class StateBean {
        @Volatile var reviewProjects: List<ReviewProject> = emptyList()
    }

    @Volatile private var stateBean = StateBean()

    override fun getState(): StateBean = stateBean

    override fun loadState(state: StateBean) {
        stateBean = state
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

    private fun publishSettingsChanged() {
        if (!project.isDisposed) {
            project.messageBus.syncPublisher(EzCrChangeListener.TOPIC).onSettingsChanged()
        }
    }

    companion object {
        fun getInstance(project: Project): EzCrSettingsService = project.service()
    }
}
