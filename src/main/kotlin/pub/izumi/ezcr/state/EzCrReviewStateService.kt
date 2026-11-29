package pub.izumi.ezcr.state

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import pub.izumi.ezcr.model.FileChangeType
import pub.izumi.ezcr.model.FileReviewSnapshot

/**
 * Persists line-level review confirmation state in `StoragePathMacros.WORKSPACE_FILE`.
 *
 * Isolation Guarantees:
 * - Never writes into `.git/`, Git index, Git config, Git notes, or working tree files.
 * - Scoped by `(repoRootPath, localBranchName, targetBranch)` so switching local feature branches
 *   preserves each branch's review progress independently.
 */
@Service(Service.Level.PROJECT)
@State(
    name = "EzCrReviewProgressState",
    storages = [Storage(StoragePathMacros.WORKSPACE_FILE)]
)
class EzCrReviewStateService : PersistentStateComponent<EzCrReviewStateService.RootState> {

    class FileStateBean {
        var lastBaseBlobHash: String = ""
        var deletedFileReviewed: Boolean = false
        var reviewedLineKeys: MutableList<String> = ArrayList()
        var reviewedDeletionKeys: MutableList<String> = ArrayList()
    }

    class ScopeStateBean {
        var files: MutableMap<String, FileStateBean> = LinkedHashMap()
    }

    class RootState {
        var scopes: MutableMap<String, ScopeStateBean> = LinkedHashMap()
    }

    data class FileReviewRecord(
        val lastBaseBlobHash: String,
        val deletedFileReviewed: Boolean,
        val reviewedLineKeys: Set<String>,
        val reviewedDeletionKeys: Set<String>
    )

    private val lock = Any()
    private var rootState = RootState()

    override fun getState(): RootState = synchronized(lock) { rootState }

    override fun loadState(state: RootState) {
        synchronized(lock) {
            rootState = state
        }
    }

    fun buildScopeId(repoRootPath: String, localBranch: String, targetBranch: String): String {
        return "${repoRootPath.trimEnd('/')}::$localBranch::$targetBranch"
    }

    /** Old versions recorded branch pairs before they supported named projects. */
    fun reviewedBranchesFor(repoRoot: String, targetBranch: String): List<String> = synchronized(lock) {
        val prefix = "${repoRoot.trimEnd('/')}::"
        val suffix = "::$targetBranch"
        rootState.scopes.mapNotNull { (id, scope) ->
            if (scope.files.isEmpty() || !id.startsWith(prefix) || !id.endsWith(suffix)) return@mapNotNull null
            id.removePrefix(prefix).removeSuffix(suffix).takeIf { it.isNotEmpty() && it != "DETACHED" && ':' !in it }
        }.sorted()
    }

    fun getFileRecord(scopeId: String, relativePath: String): FileReviewRecord = synchronized(lock) {
        val bean = rootState.scopes[scopeId]?.files?.get(relativePath)
            ?: return FileReviewRecord("", false, emptySet(), emptySet())
        FileReviewRecord(
            lastBaseBlobHash = bean.lastBaseBlobHash,
            deletedFileReviewed = bean.deletedFileReviewed,
            reviewedLineKeys = bean.reviewedLineKeys.toSet(),
            reviewedDeletionKeys = bean.reviewedDeletionKeys.toSet()
        )
    }

    fun copyFromOldPathIfMissing(
        scopeId: String,
        oldRelativePath: String,
        newRelativePath: String
    ) = synchronized(lock) {
        val scope = rootState.scopes[scopeId] ?: return
        if (scope.files.containsKey(newRelativePath)) return
        val oldBean = scope.files[oldRelativePath] ?: return
        val copy = FileStateBean().apply {
            lastBaseBlobHash = oldBean.lastBaseBlobHash
            deletedFileReviewed = oldBean.deletedFileReviewed
            reviewedLineKeys = ArrayList(oldBean.reviewedLineKeys)
            reviewedDeletionKeys = ArrayList(oldBean.reviewedDeletionKeys)
        }
        scope.files[newRelativePath] = copy
    }

    fun updateKeys(
        scopeId: String,
        relativePath: String,
        baseBlobHash: String,
        lineKeysToAdd: Collection<String> = emptyList(),
        lineKeysToRemove: Collection<String> = emptyList(),
        deletionKeysToAdd: Collection<String> = emptyList(),
        deletionKeysToRemove: Collection<String> = emptyList()
    ) = synchronized(lock) {
        val scope = rootState.scopes.getOrPut(scopeId) { ScopeStateBean() }
        val bean = scope.files.getOrPut(relativePath) { FileStateBean() }
        bean.lastBaseBlobHash = baseBlobHash

        val lineSet = LinkedHashSet(bean.reviewedLineKeys)
        lineSet.removeAll(lineKeysToRemove.toSet())
        lineSet.addAll(lineKeysToAdd)
        bean.reviewedLineKeys = ArrayList(lineSet)

        val delSet = LinkedHashSet(bean.reviewedDeletionKeys)
        delSet.removeAll(deletionKeysToRemove.toSet())
        delSet.addAll(deletionKeysToAdd)
        bean.reviewedDeletionKeys = ArrayList(delSet)

        pruneIfEmpty(scope, relativePath, bean)
    }

    fun saveMigratedKeys(
        scopeId: String,
        relativePath: String,
        newBaseBlobHash: String,
        migratedLineKeys: Set<String>,
        migratedDeletionKeys: Set<String>
    ) = synchronized(lock) {
        val scope = rootState.scopes.getOrPut(scopeId) { ScopeStateBean() }
        val bean = scope.files.getOrPut(relativePath) { FileStateBean() }
        bean.lastBaseBlobHash = newBaseBlobHash
        bean.reviewedLineKeys = ArrayList(migratedLineKeys)
        bean.reviewedDeletionKeys = ArrayList(migratedDeletionKeys)
        pruneIfEmpty(scope, relativePath, bean)
    }

    fun setSnapshotReviewed(
        scopeId: String,
        snapshot: FileReviewSnapshot,
        reviewed: Boolean
    ) = synchronized(lock) {
        val scope = rootState.scopes.getOrPut(scopeId) { ScopeStateBean() }
        if (!reviewed) {
            scope.files.remove(snapshot.relativePath)
            return
        }
        val bean = scope.files.getOrPut(snapshot.relativePath) { FileStateBean() }
        bean.lastBaseBlobHash = snapshot.baseBlobHash
        if (snapshot.changeType == FileChangeType.DELETED) {
            bean.deletedFileReviewed = true
            bean.reviewedLineKeys.clear()
            bean.reviewedDeletionKeys.clear()
        } else {
            bean.deletedFileReviewed = false
            val allLines = LinkedHashSet<String>()
            val allDels = LinkedHashSet<String>()
            for (hunk in snapshot.hunks) {
                for (anchor in hunk.currentLineKeys.values) {
                    allLines.add(anchor.serialize())
                }
                hunk.deletionKey?.let { allDels.add(it.serialize()) }
            }
            bean.reviewedLineKeys = ArrayList(allLines)
            bean.reviewedDeletionKeys = ArrayList(allDels)
        }
    }

    fun clearScope(scopeId: String) = synchronized(lock) {
        rootState.scopes.remove(scopeId)
    }

    private fun pruneIfEmpty(scope: ScopeStateBean, path: String, bean: FileStateBean) {
        if (!bean.deletedFileReviewed && bean.reviewedLineKeys.isEmpty() && bean.reviewedDeletionKeys.isEmpty()) {
            scope.files.remove(path)
        }
    }

    companion object {
        fun getInstance(project: Project): EzCrReviewStateService = project.service()
    }
}
