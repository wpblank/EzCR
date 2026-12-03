package pub.izumi.ezcr.service

import pub.izumi.ezcr.coverage.EzCrCoverageService

import com.intellij.dvcs.repo.VcsRepositoryManager
import com.intellij.dvcs.repo.VcsRepositoryMappingListener
import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.colors.EditorColorsListener
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import com.intellij.util.Alarm
import com.intellij.util.concurrency.AppExecutorUtil
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryChangeListener
import org.jetbrains.annotations.TestOnly
import pub.izumi.ezcr.diff.LineReviewDiffEngine
import pub.izumi.ezcr.git.EzCrGitService
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.model.BaselineRefreshProgress
import pub.izumi.ezcr.model.DiffHunk
import pub.izumi.ezcr.model.FileChangeType
import pub.izumi.ezcr.model.FileReviewSnapshot
import pub.izumi.ezcr.model.LineDiffState
import pub.izumi.ezcr.model.ProjectReviewSummary
import pub.izumi.ezcr.state.EzCrChangeListener
import pub.izumi.ezcr.state.EzCrRefreshListener
import pub.izumi.ezcr.state.EzCrReviewStateService
import pub.izumi.ezcr.state.ReviewProject
import pub.izumi.ezcr.state.EzCrPreferences
import pub.izumi.ezcr.state.EzCrSettingsService
import pub.izumi.ezcr.ui.editor.EzCrEditorHighlighterManager
import java.io.File
import java.nio.charset.Charset
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService

/**
 * Central project coordinator connecting user-selected Git baselines, persistent review state,
 * live editor buffers, diff viewer, and UI listeners.
 */
@Service(Service.Level.PROJECT)
class EzCrProjectService(private val project: Project) : Disposable {

    private val log = Logger.getInstance(EzCrProjectService::class.java)

    private val bgExecutor: ExecutorService =
        AppExecutorUtil.createBoundedApplicationPoolExecutor("EzCR-Coordinator", 1)

    private val fullRefreshAlarm = Alarm(Alarm.ThreadToUse.POOLED_THREAD, this)
    private val docUpdateAlarm = Alarm(Alarm.ThreadToUse.POOLED_THREAD, this)
    private val pendingFileRefreshes = LinkedHashMap<VirtualFile, Document?>()
    private val refreshLock = Any()
    private var refreshQueued = false

    @Volatile
    private var refreshGeneration = 0L

    @Volatile
    private var publishedGeneration = -1L

    @Volatile
    var refreshProgress: BaselineRefreshProgress? = null
        private set

    // Keyed by "$repoRootPath::$relativePath"
    private val snapshotMap = ConcurrentHashMap<String, FileReviewSnapshot>()

    // Cached baseline per repoRootPath
    private val repoBaselines = ConcurrentHashMap<String, EzCrGitService.ResolvedBaseline>()

    @Volatile
    private var latestSummary: ProjectReviewSummary = ProjectReviewSummary(
        hasGitRepo = false,
        hasActiveBaseline = false,
        baselineLabel = "",
        baseCommitShort = "",
        files = emptyList()
    )

    private var observedBranches: Map<String, String?> = emptyMap()

    @Volatile
    private var initialized = false

    fun initializeIfNeeded() {
        if (initialized || project.isDisposed) return
        synchronized(this) {
            if (initialized) return
            initialized = true
        }

        EzCrEditorHighlighterManager.getInstance(project).install()

        val conn = project.messageBus.connect(this)

        conn.subscribe(VcsRepositoryManager.VCS_REPOSITORY_MAPPING_UPDATED, VcsRepositoryMappingListener {
            // IDEA can publish a mapping event even when the Git repositories did not change.
            // Invalidating a live comparison on those events clears review markers and actions.
            synchronized(refreshLock) {
                if (project.isDisposed) return@VcsRepositoryMappingListener
                val repositories = EzCrGitService.getInstance(project).getRepositories()
                val branches = repositories.associate { it.root.path to it.currentBranchName }
                val replacedActiveRepository = repositories.any { repo ->
                    repoBaselines[repo.root.path]?.let { it.repository !== repo } == true
                }
                if (branches != observedBranches || replacedActiveRepository) {
                    observedBranches = branches
                    scheduleFullRefresh(0, settingsChanged = true)
                }
            }
        })
        conn.subscribe(GitRepository.GIT_REPO_CHANGE, GitRepositoryChangeListener { repo ->
            synchronized(refreshLock) {
                val root = repo.root.path
                if (root !in observedBranches || observedBranches[root] != repo.currentBranchName) {
                    observedBranches = observedBranches + (root to repo.currentBranchName)
                    invalidateComparison()
                }
                scheduleFullRefresh(200)
            }
        })

        conn.subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                if (isComparisonCurrent() && !latestSummary.hasActiveBaseline) return
                val repositories = EzCrGitService.getInstance(project).getRepositories()
                val roots = repositories.map { it.root.path }
                fun affectsRepository(path: String): Boolean {
                    if (path.endsWith("/index") && repositories.any { it.repositoryFiles.isIndexFile(path) }) return true
                    if (roots.none { path == it || path.startsWith("${it.trimEnd('/')}/") }) return false
                    return path.endsWith("/.gitignore") || path.endsWith("/.git/info/exclude") ||
                        (!path.contains("/.git/") && !path.contains("/.idea/"))
                }
                fun isRegularSave(event: VFileEvent): Boolean = event is VFileContentChangeEvent && event.isFromSave &&
                    event.file.name != ".gitignore" && event.file.name != ".gitattributes" &&
                    !event.path.endsWith("/.git/info/exclude")

                val requiresFullRefresh = events.any { ev ->
                    if (isRegularSave(ev)) return@any false
                    affectsRepository(ev.path) || when (ev) {
                        is VFileMoveEvent -> affectsRepository(ev.oldPath) || affectsRepository(ev.newPath)
                        is VFilePropertyChangeEvent -> ev.propertyName == VirtualFile.PROP_NAME &&
                            (affectsRepository(ev.oldPath) || affectsRepository(ev.newPath))
                        else -> false
                    }
                }
                if (requiresFullRefresh) {
                    scheduleFullRefresh(350)
                } else {
                    // Saved editor text uses the same per-file comparison as unsaved edits.
                    for (event in events) {
                        if (event is VFileContentChangeEvent && isRegularSave(event) && affectsRepository(event.path)) {
                            scheduleSingleFileRefresh(event.file)
                        }
                    }
                }
            }
        })

        conn.subscribe(EzCrChangeListener.TOPIC, object : EzCrChangeListener {
            override fun onSettingsChanged() {
                scheduleFullRefresh(30, settingsChanged = true)
            }

            override fun onLanguageChanged() {
                onProjectNamesChanged()
            }

            override fun onProjectNamesChanged() {
                bgExecutor.submit {
                    synchronized(refreshLock) {
                        if (!isComparisonCurrent() || project.isDisposed) return@submit
                        latestSummary = buildSummary(observedBranches, repoBaselines, latestSummary.files)
                    }
                    ApplicationManager.getApplication().invokeLater({
                        if (!project.isDisposed) project.messageBus.syncPublisher(EzCrChangeListener.TOPIC).onReviewSummaryUpdated()
                    }, ModalityState.any())
                }
            }
        })

        conn.subscribe(EditorColorsManager.TOPIC, EditorColorsListener {
            if (!project.isDisposed) {
                EzCrEditorHighlighterManager.getInstance(project).refreshAllEditors()
            }
        })

        EditorFactory.getInstance().eventMulticaster.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                if (project.isDisposed) return
                if (isComparisonCurrent() && !latestSummary.hasActiveBaseline) return
                val vf = FileDocumentManager.getInstance().getFile(event.document) ?: return
                if (!vf.isInLocalFileSystem) return
                scheduleSingleFileRefresh(vf, event.document)
            }
        }, this)

        scheduleFullRefresh(100)
    }

    fun deleteProject(entry: ReviewProject, afterDeletion: () -> Unit) {
        if (project.isDisposed) return
        bgExecutor.submit {
            if (EzCrSettingsService.getInstance(project).deleteProject(entry)) {
                EzCrCoverageService.getInstance(project).clear(entry, deleted = true)
                scheduleFullRefresh(0, settingsChanged = true)
            } else {
                notifyInfo(EzCrBundle.msg("projects.changed"))
            }
            ApplicationManager.getApplication().invokeLater({
                if (!project.isDisposed) afterDeletion()
            }, ModalityState.any())
        }
    }

    private fun isCheckedOut(entry: ReviewProject): Boolean =
        EzCrGitService.getInstance(project).getRepositories().any {
            it.root.path == entry.repoRoot && it.currentBranchName == entry.localBranch
        }

    fun getLatestSummary(): ProjectReviewSummary = latestSummary

    internal fun activeCoverageProjects(): List<ReviewProject> {
        val settings = EzCrSettingsService.getInstance(project)
        return EzCrGitService.getInstance(project).getRepositories().mapNotNull {
            settings.projectFor(it.root.path, it.currentBranchName)
        }
    }

    fun summaryForProject(entry: ReviewProject, repo: GitRepository?): ProjectReviewSummary = synchronized(refreshLock) {
        val root = entry.repoRoot
        if (repo?.currentBranchName != entry.localBranch || observedBranches[root] != entry.localBranch) {
            return ProjectReviewSummary(
                hasGitRepo = repo != null, hasActiveBaseline = false,
                baselineLabel = entry.baseline.label(), baseCommitShort = "", files = emptyList(),
                inactiveHint = if (repo == null) EzCrBundle.msg("projects.missingRepo", root)
                    else EzCrBundle.msg("projects.checkoutHint", entry.localBranch)
            )
        }
        if (observedBranches.size == 1) return latestSummary
        buildSummary(mapOf(root to entry.localBranch), repoBaselines.filterKeys { it == root },
            latestSummary.files.filter { it.repoRootPath == root })
    }

    fun isComparisonCurrent(): Boolean = publishedGeneration == refreshGeneration

    fun getSnapshotForVirtualFile(file: VirtualFile): FileReviewSnapshot? {
        if (!file.isInLocalFileSystem) return null
        synchronized(refreshLock) {
            if (!latestSummary.hasActiveBaseline || !isComparisonCurrent()) return null

            val path = file.path
            val matchedRoot = repoBaselines.keys
                .filter { root -> path.startsWith("$root/") }
                .maxByOrNull { it.length }
            if (matchedRoot != null) {
                val relPath = path.substring(matchedRoot.length + 1)
                return snapshotMap[fileKey(matchedRoot, relPath)]?.takeIf { isLive(it) }
            }
        }

        val gitService = EzCrGitService.getInstance(project)
        val repo = gitService.findRepositoryForFile(file) ?: return null
        val relPath = VfsUtilCore.getRelativePath(file, repo.root, '/') ?: return null
        return synchronized(refreshLock) { snapshotMap[fileKey(repo.root.path, relPath)]?.takeIf { isLive(it) } }
    }

    private fun isLive(snapshot: FileReviewSnapshot): Boolean {
        if (snapshot.comparisonGeneration != refreshGeneration || !isComparisonCurrent()) return false
        val baseline = repoBaselines[snapshot.repoRootPath] ?: return false
        return baseline.repository.currentBranchName == baseline.localBranchOrHead &&
            baseline.baseCommitHash == snapshot.baseRevision &&
            snapshotMap[fileKey(snapshot.repoRootPath, snapshot.relativePath)]?.reviewScopeId == snapshot.reviewScopeId
    }

    @TestOnly
    fun refreshSynchronouslyForTest(file: VirtualFile? = null) {
        bgExecutor.submit {
            if (file == null) runFullRefreshInternal() else refreshSingleVirtualFileInternal(file)
        }.get()
    }

    fun scheduleFullRefresh(delayMs: Int = 100) = scheduleFullRefresh(delayMs, settingsChanged = false)

    private fun scheduleFullRefresh(delayMs: Int, settingsChanged: Boolean) {
        synchronized(refreshLock) {
            if (project.isDisposed) return
            fullRefreshAlarm.cancelAllRequests()
            if (settingsChanged) {
                invalidateComparison()
                enqueueFullRefresh()
                return
            }
            fullRefreshAlarm.addRequest(::enqueueFullRefresh, delayMs)
        }
    }

    // Called under refreshLock. Clear visible rows and editor marks before the debounced Git scan.
    private fun invalidateComparison() {
        refreshGeneration++
        latestSummary = ProjectReviewSummary(
            hasGitRepo = latestSummary.hasGitRepo, hasActiveBaseline = false,
            baselineLabel = "", baseCommitShort = "", files = emptyList()
        )
        updateRefreshProgress(refreshGeneration, null)
        publishSummaryUpdateOnEdt()
    }

    private fun enqueueFullRefresh() {
        synchronized(refreshLock) {
            if (project.isDisposed || refreshQueued) return
            refreshQueued = true
            bgExecutor.submit {
                val generation = synchronized(refreshLock) {
                    refreshQueued = false
                    refreshGeneration
                }
                runFullRefreshInternal(generation)
            }
        }
    }

    private fun scheduleSingleFileRefresh(vf: VirtualFile, doc: Document? = null) {
        synchronized(pendingFileRefreshes) {
            if (project.isDisposed) return
            pendingFileRefreshes[vf] = doc
            docUpdateAlarm.cancelAllRequests()
            docUpdateAlarm.addRequest({
                val pending = synchronized(pendingFileRefreshes) {
                    pendingFileRefreshes.toMap().also { pendingFileRefreshes.clear() }
                }
                if (pending.isNotEmpty() && !project.isDisposed) {
                    bgExecutor.submit {
                        for ((file, document) in pending) refreshSingleVirtualFileInternal(file, document)
                    }
                }
            }, 120)
        }
    }

    fun setLinesReviewed(file: VirtualFile, selectedLines: Set<Int>, reviewed: Boolean) =
        updateSelectedLines(file, selectedLines, reviewed)

    fun toggleLinesReviewed(file: VirtualFile, selectedLines: Set<Int>) =
        updateSelectedLines(file, selectedLines, reviewed = null)

    private fun updateSelectedLines(file: VirtualFile, selectedLines: Set<Int>, reviewed: Boolean?) {
        if (selectedLines.isEmpty() || project.isDisposed || !latestSummary.hasActiveBaseline) return
        val generation = publishedGeneration
        bgExecutor.submit {
            if (generation != refreshGeneration) return@submit
            val snap = getSnapshotForVirtualFile(file)
                ?: run {
                    refreshSingleVirtualFileInternal(file)
                    getSnapshotForVirtualFile(file)
                } ?: return@submit

            val lineKeys = ArrayList<String>()
            for (hunk in snap.hunks) {
                val keys = hunk.currentLineKeys
                if (keys.size <= selectedLines.size) {
                    for ((line, key) in keys) {
                        if (line in selectedLines) lineKeys.add(key.serialize())
                    }
                } else {
                    for (line in selectedLines) {
                        keys[line]?.let { lineKeys.add(it.serialize()) }
                    }
                }
            }
            val deletionKeys = snap.selectedDeletionKeys(selectedLines).toList()
            if (lineKeys.isEmpty() && deletionKeys.isEmpty()) return@submit

            val markReviewed = reviewed ?: snap.hasSelectedChanges(selectedLines, LineDiffState.CHANGED_UNREVIEWED)
            if (!isLive(snap)) return@submit
            updateReviewKeys(snap, lineKeys, deletionKeys, markReviewed)
            refreshSingleVirtualFileInternal(file)
        }
    }

    fun setHunkReviewed(file: VirtualFile, snapshot: FileReviewSnapshot, hunk: DiffHunk, reviewed: Boolean) {
        if (project.isDisposed) return
        bgExecutor.submit {
            val snap = getSnapshotForVirtualFile(file) ?: return@submit
            if (!isLive(snapshot) || hunk !in snap.hunks) return@submit
            updateReviewKeys(snap, hunk.currentLineKeys.values.map { it.serialize() },
                listOfNotNull(hunk.deletionKey?.serialize()), reviewed)
            refreshSingleVirtualFileInternal(file)
        }
    }

    private fun updateReviewKeys(snap: FileReviewSnapshot, lines: Collection<String>, deletions: Collection<String>, reviewed: Boolean) {
        val state = EzCrReviewStateService.getInstance(project)
        if (reviewed) {
            state.updateKeys(snap.reviewScopeId, snap.relativePath, snap.baseBlobHash,
                lineKeysToAdd = lines, deletionKeysToAdd = deletions)
        } else {
            state.updateKeys(snap.reviewScopeId, snap.relativePath, snap.baseBlobHash,
                lineKeysToRemove = lines, deletionKeysToRemove = deletions)
        }
    }

    fun setSnapshotsReviewed(snapshots: Collection<FileReviewSnapshot>, reviewed: Boolean) {
        if (snapshots.isEmpty() || project.isDisposed) return
        bgExecutor.submit {
            val stateService = EzCrReviewStateService.getInstance(project)
            for (snap in snapshots) {
                if (isLive(snap) && snapshotMap[fileKey(snap.repoRootPath, snap.relativePath)] == snap) {
                    stateService.setSnapshotReviewed(snap.reviewScopeId, snap, reviewed)
                }
            }
            runFullRefreshInternal()
        }
    }

    fun clearProjectReviews(entry: ReviewProject) {
        if (project.isDisposed) return
        bgExecutor.submit {
            val settings = EzCrSettingsService.getInstance(project)
            val state = EzCrReviewStateService.getInstance(project)
            if (!isCheckedOut(entry) || settings.projectFor(entry.repoRoot, entry.localBranch) !== entry) return@submit
            state.clearScope(state.buildScopeId(entry.repoRoot, entry.localBranch, entry.baseline.scopeKey()))
            runFullRefreshInternal()
        }
    }

    fun navigateUnreviewed(currentEditor: Editor?, forward: Boolean) {
        if (!isComparisonCurrent()) return
        val summary = latestSummary
        if (!summary.hasActiveBaseline) {
            notifyInfo(EzCrBundle.msg("notify.noBaselineYet"))
            return
        }
        if (summary.unreviewedUnits == 0 && summary.unresolvedProjects.isNotEmpty()) {
            notifyInfo(EzCrBundle.msg("projects.unresolved", summary.unresolvedProjects.joinToString()))
            return
        }
        if (summary.unreviewedUnits == 0) {
            notifyInfo(EzCrBundle.msg("notify.allReviewed", summary.baselineLabel))
            return
        }

        val currentVf = currentEditor?.document?.let { FileDocumentManager.getInstance().getFile(it) }
        val currentSnap = currentVf?.let { getSnapshotForVirtualFile(it) }

        if (currentEditor != null && currentSnap != null && currentSnap.unreviewedUnits > 0) {
            val caretLine = currentEditor.caretModel.logicalPosition.line
            val targetLine = if (forward) {
                currentSnap.nextUnreviewedLine(caretLine)
            } else {
                currentSnap.prevUnreviewedLine(caretLine)
            }
            if (targetLine != null) {
                scrollToLine(currentEditor, targetLine)
                return
            }
        }

        val unreviewedFiles = summary.files.filter { it.unreviewedUnits > 0 }
        if (unreviewedFiles.isEmpty()) return

        val currentIdx = if (currentSnap != null) {
            unreviewedFiles.indexOfFirst {
                it.repoRootPath == currentSnap.repoRootPath && it.relativePath == currentSnap.relativePath
            }
        } else {
            -1
        }

        val nextSnap = if (unreviewedFiles.size == 1 && currentIdx == 0) {
            unreviewedFiles[0]
        } else if (forward) {
            unreviewedFiles[(currentIdx + 1).mod(unreviewedFiles.size)]
        } else {
            val idx = if (currentIdx <= 0) unreviewedFiles.size - 1 else currentIdx - 1
            unreviewedFiles[idx]
        }

        openSnapshotAndJumpToUnreviewed(nextSnap, preferLast = !forward)
    }

    fun openSnapshotAndJumpToUnreviewed(snap: FileReviewSnapshot, preferLast: Boolean = false) {
        if (snap.changeType == FileChangeType.DELETED) {
            openDiffWithBase(snap)
            return
        }
        val ioFile = File(snap.repoRootPath, snap.relativePath)
        val vf = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(ioFile) ?: return
        val anchors = snap.unreviewedAnchorLines()
        val targetLine = when {
            anchors.isEmpty() -> snap.hunks.firstOrNull()?.currentStartLine ?: 0
            preferLast -> anchors.last()
            else -> anchors.first()
        }.coerceAtLeast(0)

        ApplicationManager.getApplication().invokeLater({
            if (project.isDisposed || !vf.isValid || !isLive(snap)) return@invokeLater
            OpenFileDescriptor(project, vf, targetLine, 0).navigateInEditor(project, true)
        }, ModalityState.nonModal())
    }

    fun openDiffWithBase(snap: FileReviewSnapshot) {
        bgExecutor.submit {
            val gitService = EzCrGitService.getInstance(project)
            val repo = gitService.getRepositories().firstOrNull { it.root.path == snap.repoRootPath }
                ?: return@submit
            val lookupBasePath = snap.oldRelativePath ?: snap.relativePath
            val baseBlob = gitService.getBaseFileContent(repo.root, snap.baseRevision, lookupBasePath)
            val baseText = (baseBlob as? EzCrGitService.BaseBlobResult.Text)?.content

            val ioFile = File(snap.repoRootPath, snap.relativePath)
            val vf = if (snap.changeType != FileChangeType.DELETED) {
                LocalFileSystem.getInstance().refreshAndFindFileByIoFile(ioFile)
            } else {
                null
            }

            ApplicationManager.getApplication().invokeLater({
                if (project.isDisposed || !isLive(snap)) return@invokeLater
                val factory = DiffContentFactory.getInstance()
                val fileType = vf?.fileType
                    ?: FileTypeManager.getInstance().getFileTypeByFileName(ioFile.name)

                val leftContent = if (baseText != null) {
                    factory.create(project, baseText, fileType)
                } else {
                    factory.createEmpty()
                }
                val rightContent = if (vf != null) {
                    factory.create(project, vf)
                } else {
                    factory.createEmpty()
                }

                val leftTitle = snap.baseline.labelAt(snap.baseRevision)
                val rightTitle = if (vf != null) {
                    EzCrBundle.msg("diff.local", snap.relativePath)
                } else {
                    EzCrBundle.msg("diff.deletedLocally")
                }
                val dialogTitle = EzCrBundle.msg("diff.title", snap.relativePath, leftTitle)

                val request = SimpleDiffRequest(
                    dialogTitle,
                    leftContent,
                    rightContent,
                    leftTitle,
                    rightTitle
                )
                DiffManager.getInstance().showDiff(project, request)
            }, ModalityState.nonModal())
        }
    }

    private fun scrollToLine(editor: Editor, line: Int) {
        ApplicationManager.getApplication().invokeLater({
            if (editor.isDisposed) return@invokeLater
            val safeLine = line.coerceIn(0, (editor.document.lineCount - 1).coerceAtLeast(0))
            val offset = editor.document.getLineStartOffset(safeLine)
            editor.caretModel.moveToOffset(offset)
            editor.scrollingModel.scrollToCaret(ScrollType.CENTER)
        }, ModalityState.any())
    }

    private fun runFullRefreshInternal(generation: Long = refreshGeneration) {
        if (project.isDisposed) return
        try {
            val projectSettings = EzCrSettingsService.getInstance(project)
            val settings = EzCrPreferences.getInstance().currentState
            val ignoreTrimWhitespace = settings.ignoreTrimWhitespace
            val includeUntracked = settings.includeUntrackedFiles
            val gitService = EzCrGitService.getInstance(project)
            val repos = gitService.getRepositories()

            val checkedOut = repos.associate { it.root.path to it.currentBranchName }
            val active = synchronized(refreshLock) {
                if (generation != refreshGeneration || repos.any { it.currentBranchName != checkedOut[it.root.path] }) return
                observedBranches = checkedOut
                repos.mapNotNull { repo ->
                    projectSettings.projectFor(repo.root.path, checkedOut[repo.root.path])
                        ?.let { repo to it }
                }
            }
            if (active.isEmpty()) {
                publishRefreshResult(generation, checkedOut, emptyMap(), emptyMap())
                return
            }

            val single = active.singleOrNull()?.second
            val progress = BaselineRefreshProgress(single?.baseline, projectCount = active.size)
            if (!updateRefreshProgress(generation, progress)) return
            val unsavedDocs = ReadAction.nonBlocking<Map<String, Pair<VirtualFile, CharSequence>>> {
                val fdm = FileDocumentManager.getInstance()
                fdm.unsavedDocuments.mapNotNull { doc ->
                    val vf = fdm.getFile(doc)
                    if (vf == null || !vf.isInLocalFileSystem || vf.fileType.isBinary) null
                    else vf.path to (vf to doc.immutableCharSequence)
                }.toMap()
            }.executeSynchronously()
            val pending = LinkedHashMap<EzCrGitService.ResolvedBaseline, List<EzCrGitService.RawChangedFile>>()
            for ((repo, entry) in active) {
                if (generation != refreshGeneration) return
                val baseline = gitService.resolveBaseline(repo, entry.baseline) ?: continue
                if (baseline.localBranchOrHead != entry.localBranch) return
                val changedEntries = gitService.listChangedFilesAgainstWorkingTree(repo, baseline.baseCommitHash, includeUntracked)
                    .associateByTo(LinkedHashMap()) { it.relativePath }

                val unsavedPaths = unsavedDocs.values.mapNotNull { (vf, _) ->
                    val relPath = VfsUtilCore.getRelativePath(vf, repo.root, '/') ?: return@mapNotNull null
                    relPath.takeIf { it !in changedEntries && gitService.findRepositoryForFile(vf) == repo }
                }
                val eligiblePaths = if (includeUntracked) unsavedPaths else gitService.findTrackedPaths(repo.root, unsavedPaths)
                for (relPath in eligiblePaths) {
                    changedEntries[relPath] = EzCrGitService.RawChangedFile(relPath, changeType = FileChangeType.MODIFIED)
                }
                val candidatePaths = changedEntries.values.flatMapTo(mutableSetOf()) { entry ->
                    listOfNotNull(entry.relativePath, entry.oldRelativePath)
                }
                val ignoredPaths = gitService.findExcludedReviewPaths(repo.root, candidatePaths)
                pending[baseline] = changedEntries.values.mapNotNull { it.excludingIgnoredPaths(ignoredPaths) }
            }

            val total = pending.values.sumOf { it.size }
            if (!updateRefreshProgress(generation, progress.copy(totalFiles = total))) return
            var processed = 0
            var lastPercent = 0
            val newSnapshots = LinkedHashMap<String, FileReviewSnapshot>()
            for ((baseline, entries) in pending) {
                val repo = baseline.repository
                for (batch in entries.chunked(64)) {
                    if (generation != refreshGeneration) return
                    val basePaths = batch.filter { it.changeType != FileChangeType.ADDED }
                        .mapTo(mutableSetOf()) { it.oldRelativePath ?: it.relativePath }
                    gitService.preloadBaseFiles(repo.root, baseline.baseCommitHash, basePaths)
                    for (entry in batch) {
                        if (generation != refreshGeneration || project.isDisposed) return
                        val snap = computeSnapshotForEntry(
                            repo = repo,
                            baseline = baseline,
                            generation = generation,
                            entry = entry,
                            inMemoryText = unsavedDocs["${repo.root.path.trimEnd('/')}/${entry.relativePath}"]?.second?.toString(),
                            ignoreTrimWhitespace = ignoreTrimWhitespace
                        )
                        if (snap != null && snap.isChanged) {
                            newSnapshots[fileKey(repo.root.path, snap.relativePath)] = snap
                        }
                        processed++
                        val percent = (processed.toLong() * 100 / total).toInt()
                        if (percent != lastPercent) {
                            updateRefreshProgress(generation, progress.copy(processedFiles = processed, totalFiles = total))
                            lastPercent = percent
                        }
                    }
                }
            }
            publishRefreshResult(generation, checkedOut, pending.keys.associateBy { it.repository.root.path }, newSnapshots)
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (error: Throwable) {
            if (error !is Exception && error !is LinkageError) throw error
            log.warn("EzCR full refresh encountered an unexpected error", error)
            if (generation == refreshGeneration && !project.isDisposed) {
                notify(EzCrBundle.msg("notify.refreshFailed"), NotificationType.WARNING)
            }
        } finally {
            updateRefreshProgress(generation, null)
        }
    }

    private fun publishRefreshResult(
        generation: Long,
        checkedOut: Map<String, String?>,
        baselines: Map<String, EzCrGitService.ResolvedBaseline>,
        snapshots: Map<String, FileReviewSnapshot>
    ) {
        val sortedFiles = snapshots.values.sortedWith(compareBy<FileReviewSnapshot> { it.isFullyReviewed }.thenBy { it.relativePath })
        val summary = buildSummary(checkedOut, baselines, sortedFiles)
        synchronized(refreshLock) {
            if (project.isDisposed || generation != refreshGeneration) return
            repoBaselines.clear()
            repoBaselines.putAll(baselines)
            snapshotMap.clear()
            snapshotMap.putAll(snapshots)
            latestSummary = summary
            publishedGeneration = generation
            publishSummaryUpdateOnEdt()
        }
    }

    private fun buildSummary(
        checkedOut: Map<String, String?>,
        baselines: Map<String, EzCrGitService.ResolvedBaseline>,
        files: List<FileReviewSnapshot>
    ): ProjectReviewSummary {
        val settings = EzCrSettingsService.getInstance(project)
        val active = checkedOut.mapNotNull { (root, branch) -> settings.projectFor(root, branch) }
        val single = active.singleOrNull()
        val label = when (active.size) {
            0 -> ""
            1 -> active.first().baseline.label()
            else -> EzCrBundle.msg("projects.count", active.size)
        }
        val inactiveHint = if (active.isEmpty() && checkedOut.size == 1) {
            val branch = checkedOut.values.single()
            if (branch == null) EzCrBundle.msg("projects.detachedHint") else EzCrBundle.msg("projects.unbound", branch)
        } else ""
        return ProjectReviewSummary(
            hasGitRepo = checkedOut.isNotEmpty(),
            hasActiveBaseline = active.isNotEmpty(),
            baselineValid = active.isEmpty() || baselines.isNotEmpty(),
            baselineLabel = label,
            baseCommitShort = if (single == null) "" else baselines[single.repoRoot]?.baseCommitHash?.take(7).orEmpty(),
            files = files,
            projectLabel = single?.description() ?: label,
            unresolvedProjects = active.filter { it.repoRoot !in baselines }.map { it.description() },
            inactiveHint = inactiveHint
        )
    }

    private fun updateRefreshProgress(generation: Long, progress: BaselineRefreshProgress?): Boolean {
        synchronized(refreshLock) {
            if (project.isDisposed || generation != refreshGeneration) return false
            if (refreshProgress == progress) return true
            refreshProgress = progress
            ApplicationManager.getApplication().invokeLater({
                if (!project.isDisposed && generation == refreshGeneration) {
                    project.messageBus.syncPublisher(EzCrRefreshListener.TOPIC).onRefreshProgressChanged(progress)
                }
            }, ModalityState.any())
            return true
        }
    }

    private fun refreshSingleVirtualFileInternal(vf: VirtualFile, docHint: Document? = null) {
        if (project.isDisposed || !vf.isValid || vf.fileType.isBinary) return
        val generation = refreshGeneration
        if (publishedGeneration != generation) return

        val gitService = EzCrGitService.getInstance(project)
        val repo = gitService.findRepositoryForFile(vf) ?: return
        val relPath = VfsUtilCore.getRelativePath(vf, repo.root, '/') ?: return
        val settings = EzCrPreferences.getInstance().currentState
        val baseline = repoBaselines[repo.root.path] ?: return

        if (baseline.localBranchOrHead != repo.currentBranchName) return

        val mapKey = fileKey(repo.root.path, relPath)
        val existingSnap = snapshotMap[mapKey]
        val entry = if (settings.includeUntrackedFiles || existingSnap?.changeType == FileChangeType.DELETED ||
            relPath in gitService.findTrackedPaths(repo.root, listOf(relPath))
        ) {
            val ignoredPaths = gitService.findExcludedReviewPaths(repo.root, setOfNotNull(relPath, existingSnap?.oldRelativePath))
            EzCrGitService.RawChangedFile(
                relativePath = relPath,
                oldRelativePath = existingSnap?.oldRelativePath,
                changeType = existingSnap?.changeType ?: FileChangeType.MODIFIED
            ).excludingIgnoredPaths(ignoredPaths)
        } else {
            null
        }

        val newSnap = if (entry?.relativePath == relPath) {
            val currentText = ReadAction.nonBlocking<String?> {
                val doc = docHint ?: FileDocumentManager.getInstance().getDocument(vf)
                doc?.immutableCharSequence?.toString()
            }.executeSynchronously() ?: readDiskFileSafely(File(vf.path), vf.charset)

            computeSnapshotForEntry(
                repo = repo,
                baseline = baseline,
                generation = generation,
                entry = entry,
                inMemoryText = currentText,
                ignoreTrimWhitespace = settings.ignoreTrimWhitespace
            )
        } else {
            null
        }
        if (existingSnap == null && newSnap?.isChanged != true) return

        synchronized(refreshLock) {
            if (generation != refreshGeneration || project.isDisposed) return
            if (newSnap != null && newSnap.isChanged) {
                snapshotMap[mapKey] = newSnap
            } else {
                snapshotMap.remove(mapKey)
            }

            val sortedFiles = snapshotMap.values.sortedWith(
                compareBy<FileReviewSnapshot> { it.isFullyReviewed }.thenBy { it.relativePath }
            )
            latestSummary = latestSummary.copy(files = sortedFiles)
        }

        ApplicationManager.getApplication().invokeLater({
            if (project.isDisposed) return@invokeLater
            EzCrEditorHighlighterManager.getInstance(project).refreshFileEditors(vf)
            val publisher = project.messageBus.syncPublisher(EzCrChangeListener.TOPIC)
            publisher.onFileSnapshotUpdated(repo.root.path, relPath)
            publisher.onReviewSummaryUpdated()
        }, ModalityState.any())
    }

    private fun EzCrGitService.RawChangedFile.excludingIgnoredPaths(
        ignoredPaths: Set<String>
    ): EzCrGitService.RawChangedFile? {
        val oldPath = oldRelativePath
        return when {
            relativePath in ignoredPaths -> {
                if (oldPath != null && oldPath !in ignoredPaths) {
                    EzCrGitService.RawChangedFile(oldPath, changeType = FileChangeType.DELETED)
                } else {
                    null
                }
            }
            oldPath != null && oldPath in ignoredPaths -> copy(oldRelativePath = null, changeType = FileChangeType.ADDED)
            else -> this
        }
    }

    private fun computeSnapshotForEntry(
        repo: GitRepository,
        baseline: EzCrGitService.ResolvedBaseline,
        generation: Long,
        entry: EzCrGitService.RawChangedFile,
        inMemoryText: String?,
        ignoreTrimWhitespace: Boolean
    ): FileReviewSnapshot? {
        val gitService = EzCrGitService.getInstance(project)
        val stateService = EzCrReviewStateService.getInstance(project)
        val scopeId = stateService.buildScopeId(
            repo.root.path,
            baseline.localBranchOrHead,
            baseline.target.scopeKey()
        )

        if (entry.oldRelativePath != null) {
            synchronized(refreshLock) {
                if (generation != refreshGeneration || repo.currentBranchName != baseline.localBranchOrHead) return null
                stateService.copyFromOldPathIfMissing(scopeId, entry.oldRelativePath, entry.relativePath)
            }
        }

        val ioFile = File(repo.root.path, entry.relativePath)
        val vf = LocalFileSystem.getInstance().findFileByIoFile(ioFile)
        if (vf != null && vf.fileType.isBinary) return null
        val charset = vf?.charset ?: Charsets.UTF_8

        val baseBlob = if (entry.changeType == FileChangeType.ADDED) {
            EzCrGitService.BaseBlobResult.Absent
        } else {
            gitService.getBaseFileContent(repo.root, baseline.baseCommitHash, entry.oldRelativePath ?: entry.relativePath, charset)
        }
        if (baseBlob is EzCrGitService.BaseBlobResult.Binary) return null
        val baseText = (baseBlob as? EzCrGitService.BaseBlobResult.Text)?.content

        val currentText: String? = when {
            entry.changeType == FileChangeType.DELETED && !ioFile.exists() -> null
            inMemoryText != null -> inMemoryText
            ioFile.isFile -> {
                val cachedText = vf?.let {
                    ReadAction.nonBlocking<String?> {
                        FileDocumentManager.getInstance().getCachedDocument(it)?.immutableCharSequence?.toString()
                    }.executeSynchronously()
                }
                cachedText ?: readDiskFileSafely(ioFile, charset) ?: return null
            }
            else -> null
        }

        if (baseText == null && currentText == null) return null

        var record = stateService.getFileRecord(scopeId, entry.relativePath)
        val currentBaseHash = if (baseText == null) {
            "ABSENT"
        } else {
            LineReviewDiffEngine.sha256Short(LineReviewDiffEngine.normalizeNewlines(baseText))
        }

        if (currentText != null &&
            record.lastBaseBlobHash.isNotEmpty() &&
            record.lastBaseBlobHash != currentBaseHash &&
            (record.reviewedLineKeys.isNotEmpty() || record.reviewedDeletionKeys.isNotEmpty())
        ) {
            val newHunks = LineReviewDiffEngine.computeHunks(baseText, currentText, ignoreTrimWhitespace)
            val (migratedLines, migratedDels) = LineReviewDiffEngine.migrateKeysOnBaseChange(
                record.reviewedLineKeys,
                record.reviewedDeletionKeys,
                newHunks
            )
            synchronized(refreshLock) {
                if (generation != refreshGeneration || repo.currentBranchName != baseline.localBranchOrHead) return null
                stateService.saveMigratedKeys(
                    scopeId = scopeId,
                    relativePath = entry.relativePath,
                    newBaseBlobHash = currentBaseHash,
                    migratedLineKeys = migratedLines,
                    migratedDeletionKeys = migratedDels
                )
            }
            record = stateService.getFileRecord(scopeId, entry.relativePath)
        }

        return LineReviewDiffEngine.buildSnapshot(
            repoRootPath = repo.root.path,
            relativePath = entry.relativePath,
            oldRelativePath = entry.oldRelativePath,
            changeType = entry.changeType,
            baseline = baseline.target,
            reviewScopeId = scopeId,
            comparisonGeneration = generation,
            baseRevision = baseline.baseCommitHash,
            baseText = baseText,
            currentText = currentText,
            reviewedLineKeys = record.reviewedLineKeys,
            reviewedDeletionKeys = record.reviewedDeletionKeys,
            deletedFileReviewed = record.deletedFileReviewed && record.lastBaseBlobHash == currentBaseHash,
            ignoreTrimWhitespace = ignoreTrimWhitespace
        )
    }

    private fun readDiskFileSafely(file: File, charset: Charset): String? {
        return try {
            if (!file.isFile || file.length() > 10 * 1024 * 1024) return null
            val bytes = Files.readAllBytes(file.toPath())
            if (EzCrGitService.isProbablyBinary(bytes)) null else String(bytes, charset)
        } catch (_: Throwable) {
            null
        }
    }

    private fun publishSummaryUpdateOnEdt() {
        ApplicationManager.getApplication().invokeLater({
            if (project.isDisposed) return@invokeLater
            EzCrEditorHighlighterManager.getInstance(project).refreshAllEditors()
            project.messageBus.syncPublisher(EzCrChangeListener.TOPIC).onReviewSummaryUpdated()
            EzCrCoverageService.getInstance(project).restore()
        }, ModalityState.any())
    }

    fun notifyInfo(content: String) {
        notify(content, NotificationType.INFORMATION)
    }

    private fun notify(content: String, type: NotificationType) {
        ApplicationManager.getApplication().invokeLater({
            if (project.isDisposed) return@invokeLater
            try {
                NotificationGroupManager.getInstance()
                    .getNotificationGroup("EzCR.Notifications")
                    .createNotification(EzCrBundle.msg("plugin.name"), content, type)
                    .notify(project)
            } catch (_: Throwable) {
            }
        }, ModalityState.any())
    }

    private fun fileKey(repoRootPath: String, relativePath: String): String {
        return "${repoRootPath.trimEnd('/')}::$relativePath"
    }

    override fun dispose() {
        snapshotMap.clear()
        repoBaselines.clear()
        bgExecutor.shutdownNow()
    }

    companion object {
        fun getInstance(project: Project): EzCrProjectService = project.service()
    }
}
