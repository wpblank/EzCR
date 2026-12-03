package pub.izumi.ezcr.coverage

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.messages.Topic
import pub.izumi.ezcr.model.FileReviewSnapshot
import pub.izumi.ezcr.service.EzCrProjectService
import pub.izumi.ezcr.state.ReviewProject
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

internal enum class CoveragePhase { IDLE, LAUNCHING, RECORDING, STOPPED, ERROR }

@Service(Service.Level.PROJECT)
internal class EzCrCoverageService(private val project: Project) : Disposable {
    @Volatile var mode = EzCrDisplayMode.REVIEW
        private set
    @Volatile var phase = CoveragePhase.IDLE
        private set
    @Volatile var problemKey: String? = null
        private set
    @Volatile private var active: JacocoSession? = null
    private var polling: ScheduledFuture<*>? = null

    private data class Visible(val scope: String, val report: CoverageReport)
    @Volatile private var reports: Map<String, Visible> = emptyMap()
    private val viewVersion = AtomicLong()
    private val executor = AppExecutorUtil.createBoundedApplicationPoolExecutor("EzCR-Coverage", 1)
    private val history get() = CoverageHistory.getInstance(project)
    private val comparison get() = EzCrProjectService.getInstance(project)

    fun setMode(newMode: EzCrDisplayMode) {
        if (mode == newMode) return
        mode = newMode
        if (mode == EzCrDisplayMode.COVERAGE) restore()
        publish()
    }

    @Synchronized fun prepare(session: JacocoSession): Boolean {
        if (active != null) return false
        session.scopes = history.capture(comparison.activeCoverageProjects().map(CoverageHistory::scopeOf).toSet())
        if (session.scopes.isEmpty()) return false
        active = session
        problemKey = null
        phase = CoveragePhase.LAUNCHING
        onEdt { publish() }
        return true
    }

    fun launchReady(session: JacocoSession) = onEdt {
        if (active !== session || phase != CoveragePhase.LAUNCHING) return@onEdt
        if (session.launchTime == 0L || session.collectSource == null) {
            launchFailed(session, "coverage.error.notInstrumented")
            return@onEdt
        }
        phase = CoveragePhase.RECORDING
        polling?.cancel(false)
        polling = AppExecutorUtil.getAppScheduledExecutorService().scheduleWithFixedDelay(
            { queueSample(session) }, 0, 3, TimeUnit.SECONDS
        )
        publish()
    }

    fun launchFailed(session: JacocoSession, hint: String = "coverage.error.launch") = onEdt {
        if (active !== session) return@onEdt
        polling?.cancel(false)
        active = null
        problemKey = hint
        phase = CoveragePhase.ERROR
        publish()
    }

    fun launchStopped(session: JacocoSession) = onEdt {
        if (active !== session) return@onEdt
        polling?.cancel(false)
        active = null
        problemKey = null
        phase = CoveragePhase.STOPPED
        submit {
            try {
                session.lastSample()?.let { applySample(session, it) }
            } finally {
                session.close()
            }
        }
        publish()
    }

    fun canLaunch() = active == null
    fun isLaunching(session: JacocoSession) = active === session && phase == CoveragePhase.LAUNCHING
    fun isRecording(scope: String): Boolean =
        phase == CoveragePhase.RECORDING && active?.scopes?.get(scope)?.let { history.accepts(scope, it) } == true

    fun refreshNow() { active?.let(::queueSample) }

    fun paused(entry: ReviewProject) = history.isPaused(CoverageHistory.scopeOf(entry))
    fun resume(entry: ReviewProject) {
        history.resume(CoverageHistory.scopeOf(entry))
        publish()
    }

    fun clear(entry: ReviewProject, deleted: Boolean = false) {
        val scope = CoverageHistory.scopeOf(entry)
        history.clear(scope, deleted)
        onEdt {
            viewVersion.incrementAndGet()
            reports = reports.filterValues { it.scope != scope }
            active?.let { session ->
                if (session.scopes.none { (key, version) -> history.accepts(key, version) }) {
                    polling?.cancel(false)
                    submit { session.close() }
                }
            }
            publish()
        }
    }

    private fun queueSample(session: JacocoSession) {
        if (active !== session || !session.queued.compareAndSet(false, true)) return
        submit {
            try {
                val scopes = comparison.activeCoverageProjects().map(CoverageHistory::scopeOf).toSet()
                if (active !== session || session.scopes.none { (s, e) -> s in scopes && history.accepts(s, e) }) return@submit
                applySample(session, session.sample())
                onEdt {
                    if (active === session && problemKey != null) {
                        problemKey = null
                        publish()
                    }
                }
            } catch (_: com.intellij.openapi.project.IndexNotReadyException) {
                // The next tick retries after indexing. Do not wipe accumulated coverage.
            } catch (ex: IOException) {
                LOG.debug("Could not read the local Debug coverage session", ex)
                onEdt {
                    if (active === session && problemKey == null) {
                        problemKey = "coverage.error.read"
                        publish()
                    }
                }
            } finally {
                session.queued.set(false)
            }
        }
    }

    private fun applySample(session: JacocoSession, data: org.jacoco.core.data.ExecutionDataStore) {
        val sourceForFile = session.collectSource ?: return
        if (!comparison.isComparisonCurrent()) return
        val liveScopes = comparison.activeCoverageProjects().map(CoverageHistory::scopeOf).toSet()
        val inputs = comparison.getLatestSummary().files
        val samples = inputs.mapNotNull { snapshot ->
            val scope = snapshot.reviewScopeId
            val epoch = session.scopes[scope]?.takeIf { scope in liveScopes && history.accepts(scope, it) }
                ?: return@mapNotNull null
            val file = getSource(snapshot) ?: return@mapNotNull null
            try {
                val spec = ReadAction.compute<CoverageSource?, IOException> {
                    if (project.isDisposed || !file.isValid) null else sourceForFile(file)
                } ?: return@mapNotNull null
                val digest = digest(file) ?: return@mapNotNull null
                val report = ChangedLineCoverage.analyze(spec, session.classPaths, session.launchTime, data)
                    ?: return@mapNotNull null
                if (file.modificationStamp != spec.stamp || file.timeStamp != spec.fileTimestamp ||
                    !comparison.isComparisonCurrent() || comparison.getSnapshotForVirtualFile(file)?.reviewScopeId != scope
                ) return@mapNotNull null
                CoverageHistory.Sample(scope, epoch, snapshot.relativePath, digest, report.lines)
            } catch (ex: IOException) {
                LOG.debug("Cannot analyze coverage for a changed source", ex)
                null
            }
        }
        history.merge(samples)
        if (mode == EzCrDisplayMode.COVERAGE) restore()
    }

    /** Read exact disk content in the background; never reuse another revision's old line numbers. */
    fun restore() {
        if (mode != EzCrDisplayMode.COVERAGE) return
        val generation = viewVersion.incrementAndGet()
        submit {
            if (generation != viewVersion.get() || !comparison.isComparisonCurrent()) return@submit
            val restored = comparison.getLatestSummary().files.mapNotNull { snapshot ->
                val file = getSource(snapshot) ?: return@mapNotNull null
                if (!history.hasData(snapshot.reviewScopeId)) return@mapNotNull null
                val stamp = file.modificationStamp
                val timestamp = file.timeStamp
                val fingerprint = try { digest(file) } catch (_: IOException) { null } ?: return@mapNotNull null
                val lines = history.get(snapshot.reviewScopeId, snapshot.relativePath, fingerprint) ?: return@mapNotNull null
                if (file.modificationStamp != stamp || file.timeStamp != timestamp) return@mapNotNull null
                file.path to Visible(snapshot.reviewScopeId, CoverageReport(stamp, timestamp, lines))
            }.toMap()
            onEdt {
                if (generation == viewVersion.get() && comparison.isComparisonCurrent() && reports != restored) {
                    reports = restored
                    publish()
                }
            }
        }
    }

    fun reportFor(file: VirtualFile, scope: String? = comparison.getSnapshotForVirtualFile(file)?.reviewScopeId): CoverageReport? {
        val report = reports[file.path]?.takeIf { it.scope == scope }?.report ?: return null
        val fdm = FileDocumentManager.getInstance()
        val document = fdm.getCachedDocument(file)
        return report.takeIf { file.isValid && file.modificationStamp == it.stamp && file.timeStamp == it.fileTimestamp &&
            (document == null || !fdm.isDocumentUnsaved(document)) }
    }

    private fun getSource(snapshot: FileReviewSnapshot): VirtualFile? {
        if (snapshot.lineStates.isEmpty()) return null
        return LocalFileSystem.getInstance().findFileByPath(pathOf(snapshot))?.takeIf {
            it.isValid && it.extension == "java" && it.length <= 2 * 1024 * 1024L
        }
    }

    private fun digest(file: VirtualFile): String? =
        ReadAction.compute<ByteArray?, IOException> {
            val manager = FileDocumentManager.getInstance()
            val doc = manager.getCachedDocument(file)
            if (!file.isValid || (doc != null && manager.isDocumentUnsaved(doc))) null else file.contentsToByteArray()
        }?.let { java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(it)) }

    private fun submit(action: () -> Unit) {
        if (project.isDisposed) return
        try { executor.execute { if (!project.isDisposed) action() } }
        catch (_: java.util.concurrent.RejectedExecutionException) { /* Project disposal. */ }
    }

    private fun onEdt(action: () -> Unit) {
        ApplicationManager.getApplication().invokeLater({ if (!project.isDisposed) action() }, ModalityState.any())
    }

    private fun publish() {
        if (!project.isDisposed) project.messageBus.syncPublisher(CoverageListener.TOPIC).coverageChanged()
    }

    override fun dispose() {
        polling?.cancel(false)
        active?.close()
        executor.shutdownNow()
    }

    companion object {
        private val LOG = logger<EzCrCoverageService>()
        fun getInstance(project: Project): EzCrCoverageService = project.service()
        fun pathOf(snapshot: FileReviewSnapshot) = "${snapshot.repoRootPath}/${snapshot.relativePath}"
    }
}

internal fun interface CoverageListener {
    fun coverageChanged()

    companion object {
        @Topic.ProjectLevel
        val TOPIC: Topic<CoverageListener> = Topic.create("EzCR Coverage Change", CoverageListener::class.java)
    }
}
