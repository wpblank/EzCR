package pub.izumi.ezcr.coverage

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import pub.izumi.ezcr.state.ReviewProject

/** Local workspace data, isolated by the same identity as a Review project. */
@Service(Service.Level.PROJECT)
@State(name = "EzCrTrafficCoverage", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
internal class CoverageHistory : PersistentStateComponent<CoverageHistory.Data> {
    data class Version(
        var executed: String = "",
        var missed: String = ""
    ) {
        fun lines(): Map<Int, CoverageLine> = buildMap {
            for (line in missed.split(',')) line.toIntOrNull()?.let { put(it, CoverageLine.MISSED) }
            for (line in executed.split(',')) line.toIntOrNull()?.let { put(it, CoverageLine.EXECUTED) }
        }
    }

    data class Scope(
        var paused: Boolean = false,
        var versions: Map<String, Version> = emptyMap()
    )

    data class Data(var scopes: Map<String, Scope> = emptyMap())

    @Volatile private var data = Data()
    // A capture from before deletion/clear must never recreate data, even after re-enabling.
    private val epochs = mutableMapOf<String, Long>()

    override fun getState(): Data = data
    @Synchronized override fun loadState(state: Data) { data = state }

    fun isPaused(scope: String): Boolean = data.scopes[scope]?.paused == true
    fun hasData(scope: String): Boolean = !data.scopes[scope]?.versions.isNullOrEmpty()

    @Synchronized fun capture(scopes: Set<String>): Map<String, Long> =
        scopes.filterNot(::isPaused).associateWith { epochs[it] ?: 0L }

    @Synchronized fun accepts(scope: String, epoch: Long): Boolean =
        !isPaused(scope) && (epochs[scope] ?: 0L) == epoch

    @Synchronized fun resume(scope: String) {
        val old = data.scopes[scope] ?: return
        data = Data(data.scopes + (scope to old.copy(paused = false)))
    }

    @Synchronized fun clear(scope: String, deleted: Boolean) {
        epochs[scope] = (epochs[scope] ?: 0L) + 1L
        data = if (deleted) Data(data.scopes - scope) else Data(data.scopes + (scope to Scope(paused = true)))
    }

    data class Sample(val scope: String, val epoch: Long, val path: String, val digest: String, val lines: Map<Int, CoverageLine>)

    /** Within an exact source revision an observed execution wins over any later miss. */
    @Synchronized fun merge(samples: List<Sample>) {
        val grouped = samples.filter { it.lines.isNotEmpty() && accepts(it.scope, it.epoch) }.groupBy { it.scope }
        if (grouped.isEmpty()) return
        val scopes = data.scopes.toMutableMap()
        for ((id, entries) in grouped) {
            val scope = scopes[id] ?: Scope()
            val versions = scope.versions.toMutableMap()
            for (sample in entries) {
                val key = versionKey(sample.path, sample.digest)
                val merged = versions[key]?.lines()?.toMutableMap() ?: mutableMapOf()
                for ((line, state) in sample.lines) {
                    if (state != CoverageLine.UNKNOWN && merged[line] != CoverageLine.EXECUTED) merged[line] = state
                }
                versions[key] = Version(
                    merged.filterValues { it == CoverageLine.EXECUTED }.keys.sorted().joinToString(","),
                    merged.filterValues { it == CoverageLine.MISSED }.keys.sorted().joinToString(",")
                )
            }
            if (versions != scope.versions) scopes[id] = scope.copy(versions = versions)
        }
        if (scopes != data.scopes) data = Data(scopes)
    }

    fun get(scope: String, path: String, digest: String): Map<Int, CoverageLine>? =
        data.scopes[scope]?.versions?.get(versionKey(path, digest))?.lines()

    companion object {
        fun getInstance(project: Project): CoverageHistory = project.service()
        fun scopeOf(project: ReviewProject) =
            "${project.repoRoot.trimEnd('/')}::${project.localBranch}::${project.baseline.scopeKey()}"
        private fun versionKey(path: String, digest: String) = "$digest:$path"
    }
}
