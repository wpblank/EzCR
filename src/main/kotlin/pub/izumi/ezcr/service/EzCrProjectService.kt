package pub.izumi.ezcr.service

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
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.util.Alarm
import com.intellij.util.concurrency.AppExecutorUtil
import git4idea.fetch.GitFetchSupport
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryChangeListener
import org.jetbrains.annotations.TestOnly
import pub.izumi.ezcr.diff.LineReviewDiffEngine
import pub.izumi.ezcr.git.EzCrGitService
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.model.DiffHunk
import pub.izumi.ezcr.model.FileChangeType
import pub.izumi.ezcr.model.FileReviewSnapshot
import pub.izumi.ezcr.model.HunkKind
import pub.izumi.ezcr.model.LineDiffState
import pub.izumi.ezcr.model.ProjectReviewSummary
import pub.izumi.ezcr.state.EzCrChangeListener
import pub.izumi.ezcr.state.EzCrReviewStateService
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

    // Keyed by "$repoRootPath::$relativePath"
    private val snapshotMap = ConcurrentHashMap<String, FileReviewSnapshot>()

    // Cached baseline per repoRootPath
    private val repoBaselines = ConcurrentHashMap<String, EzCrGitService.ResolvedBaseline>()

    @Volatile
    private var latestSummary: ProjectReviewSummary = ProjectReviewSummary(
        hasGitRepo = false,
        hasActiveBaseline = EzCrSettingsService.getInstance(project).hasActiveBaseline,
        resolvedTargetBranch = EzCrSettingsService.getInstance(project).currentState.targetBranch,
        baseCommitShort = "",
        comparisonMode = EzCrSettingsService.getInstance(project).currentState.comparisonMode,
        files = emptyList()
    )

    @Volatile
    private var initialized = false

    fun initializeIfNeeded() {
        if (initialized || project.isDisposed) return
        synchronized(this) {
            if (initialized) return
            initialized = true
        }

        EzCrBundle.configuredLanguage = EzCrSettingsService.getInstance(project).currentState.language
        EzCrEditorHighlighterManager.getInstance(project).install()

        val conn = project.messageBus.connect(this)

        conn.subscribe(GitRepository.GIT_REPO_CHANGE, GitRepositoryChangeListener {
            scheduleFullRefresh(200)
        })

        conn.subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                if (!EzCrSettingsService.getInstance(project).hasActiveBaseline) return
                val relevant = events.any { ev ->
                    val path = ev.path
                    !path.contains("/.git/") && !path.contains("/.idea/")
                }
                if (relevant) {
                    scheduleFullRefresh(350)
                }
            }
        })

        conn.subscribe(EzCrChangeListener.TOPIC, object : EzCrChangeListener {
            override fun onSettingsChanged() {
                scheduleFullRefresh(30)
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
                if (!EzCrSettingsService.getInstance(project).hasActiveBaseline) return
                val vf = FileDocumentManager.getInstance().getFile(event.document) ?: return
                if (!vf.isInLocalFileSystem) return
                scheduleSingleFileRefresh(vf, event.document, 120)
            }
        }, this)

        scheduleFullRefresh(100)
    }

    /**
     * Sets a branch, tag, or commit selected in Git History (or branch picker) as the active Review Baseline.
     */
    fun activateBaseline(ref: String, displayLabel: String = ref) {
        if (project.isDisposed || ref.isBlank()) return
        EzCrSettingsService.getInstance(project).setBaseline(ref, displayLabel)
        notifyInfo(EzCrBundle.msg("notify.baselineCreated", displayLabel))
    }

    /**
     * Closes the currently active Review Baseline (preserving review records in local workspace storage).
     */
    fun closeActiveBaseline() {
        if (project.isDisposed) return
        EzCrSettingsService.getInstance(project).clearBaseline()
        notifyInfo(EzCrBundle.msg("notify.baselineCleared"))
    }

    fun getLatestSummary(): ProjectReviewSummary = latestSummary

    fun getSnapshotForVirtualFile(file: VirtualFile): FileReviewSnapshot? {
        if (!file.isInLocalFileSystem) return null
        if (!EzCrSettingsService.getInstance(project).hasActiveBaseline) return null

        val path = file.path
        val matchedRoot = repoBaselines.keys
            .filter { root -> path.startsWith("$root/") }
            .maxByOrNull { it.length }
        if (matchedRoot != null) {
            val relPath = path.substring(matchedRoot.length + 1)
            return snapshotMap[fileKey(matchedRoot, relPath)]
        }

        val gitService = EzCrGitService.getInstance(project)
        val repo = gitService.findRepositoryForFile(file) ?: return null
        val relPath = VfsUtilCore.getRelativePath(file, repo.root, '/') ?: return null
        return snapshotMap[fileKey(repo.root.path, relPath)]
    }

    @TestOnly
    fun refreshSynchronouslyForTest() {
        runFullRefreshInternal()
    }

    fun scheduleFullRefresh(delayMs: Int = 100) {
        if (project.isDisposed) return
        fullRefreshAlarm.cancelAllRequests()
        fullRefreshAlarm.addRequest({
            if (!project.isDisposed) {
                bgExecutor.submit { runFullRefreshInternal() }
            }
        }, delayMs)
    }

    private fun scheduleSingleFileRefresh(vf: VirtualFile, doc: Document, delayMs: Int) {
        if (project.isDisposed) return
        docUpdateAlarm.cancelAllRequests()
        docUpdateAlarm.addRequest({
            if (!project.isDisposed) {
                bgExecutor.submit { refreshSingleVirtualFileInternal(vf, doc) }
            }
        }, delayMs)
    }

    fun setLinesReviewed(file: VirtualFile, selectedLines: Set<Int>, reviewed: Boolean) {
        if (selectedLines.isEmpty() || project.isDisposed) return
        if (!EzCrSettingsService.getInstance(project).hasActiveBaseline) return
        val doc = ReadAction.compute<Document?, Throwable> {
            FileDocumentManager.getInstance().getDocument(file)
        }
        bgExecutor.submit {
            val snap = getSnapshotForVirtualFile(file)
                ?: run {
                    refreshSingleVirtualFileInternal(file, doc)
                    getSnapshotForVirtualFile(file)
                } ?: return@submit

            val baseline = repoBaselines[snap.repoRootPath] ?: return@submit
            val stateService = EzCrReviewStateService.getInstance(project)
            val scopeId = stateService.buildScopeId(
                snap.repoRootPath,
                baseline.localBranchOrHead,
                EzCrSettingsService.getInstance(project).currentState.targetBranch
            )

            val minSel = selectedLines.minOrNull() ?: return@submit
            val maxSel = selectedLines.maxOrNull() ?: return@submit

            val lineKeys = LinkedHashSet<String>()
            val delKeys = LinkedHashSet<String>()

            for (hunk in snap.hunks) {
                if (hunk.kind == HunkKind.DELETED) {
                    if (hunk.touchesSelectedRange(minSel, maxSel)) {
                        hunk.deletionKey?.let { delKeys.add(it.serialize()) }
                    }
                } else {
                    for (line in selectedLines) {
                        hunk.currentLineKeys[line]?.let { lineKeys.add(it.serialize()) }
                    }
                }
            }

            if (lineKeys.isEmpty() && delKeys.isEmpty()) return@submit

            if (reviewed) {
                stateService.updateKeys(
                    scopeId = scopeId,
                    relativePath = snap.relativePath,
                    baseBlobHash = snap.baseBlobHash,
                    lineKeysToAdd = lineKeys,
                    deletionKeysToAdd = delKeys
                )
            } else {
                stateService.updateKeys(
                    scopeId = scopeId,
                    relativePath = snap.relativePath,
                    baseBlobHash = snap.baseBlobHash,
                    lineKeysToRemove = lineKeys,
                    deletionKeysToRemove = delKeys
                )
            }

            refreshSingleVirtualFileInternal(file, doc)
        }
    }

    fun toggleLinesReviewed(file: VirtualFile, selectedLines: Set<Int>) {
        if (selectedLines.isEmpty() || project.isDisposed) return
        val snap = getSnapshotForVirtualFile(file)
        if (snap == null) {
            setLinesReviewed(file, selectedLines, true)
            return
        }
        val minSel = selectedLines.minOrNull() ?: return
        val maxSel = selectedLines.maxOrNull() ?: return

        var hasUnreviewed = false
        for (line in selectedLines) {
            if (snap.lineStates[line] == LineDiffState.CHANGED_UNREVIEWED) {
                hasUnreviewed = true
                break
            }
        }
        if (!hasUnreviewed) {
            for (hunk in snap.hunks) {
                if (hunk.kind == HunkKind.DELETED && hunk.touchesSelectedRange(minSel, maxSel)) {
                    val dKey = hunk.deletionKey?.serialize()
                    if (dKey != null && snap.deletedHunkReviewed[dKey] != true) {
                        hasUnreviewed = true
                        break
                    }
                }
            }
        }
        setLinesReviewed(file, selectedLines, reviewed = hasUnreviewed)
    }

    fun setHunkReviewed(file: VirtualFile, hunk: DiffHunk, reviewed: Boolean) {
        if (project.isDisposed) return
        val doc = ReadAction.compute<Document?, Throwable> {
            FileDocumentManager.getInstance().getDocument(file)
        }
        bgExecutor.submit {
            val snap = getSnapshotForVirtualFile(file) ?: return@submit
            val baseline = repoBaselines[snap.repoRootPath] ?: return@submit
            val stateService = EzCrReviewStateService.getInstance(project)
            val scopeId = stateService.buildScopeId(
                snap.repoRootPath,
                baseline.localBranchOrHead,
                EzCrSettingsService.getInstance(project).currentState.targetBranch
            )

            val lineKeys = hunk.currentLineKeys.values.map { it.serialize() }
            val delKeys = listOfNotNull(hunk.deletionKey?.serialize())

            if (reviewed) {
                stateService.updateKeys(
                    scopeId = scopeId,
                    relativePath = snap.relativePath,
                    baseBlobHash = snap.baseBlobHash,
                    lineKeysToAdd = lineKeys,
                    deletionKeysToAdd = delKeys
                )
            } else {
                stateService.updateKeys(
                    scopeId = scopeId,
                    relativePath = snap.relativePath,
                    baseBlobHash = snap.baseBlobHash,
                    lineKeysToRemove = lineKeys,
                    deletionKeysToRemove = delKeys
                )
            }
            refreshSingleVirtualFileInternal(file, doc)
        }
    }

    fun setSnapshotsReviewed(snapshots: Collection<FileReviewSnapshot>, reviewed: Boolean) {
        if (snapshots.isEmpty() || project.isDisposed) return
        bgExecutor.submit {
            val stateService = EzCrReviewStateService.getInstance(project)
            val rawRef = EzCrSettingsService.getInstance(project).currentState.targetBranch
            for (snap in snapshots) {
                val baseline = repoBaselines[snap.repoRootPath] ?: continue
                val scopeId = stateService.buildScopeId(
                    snap.repoRootPath,
                    baseline.localBranchOrHead,
                    rawRef
                )
                stateService.setSnapshotReviewed(scopeId, snap, reviewed)
            }
            runFullRefreshInternal()
        }
    }

    fun clearAllCurrentScopeReviews() {
        if (project.isDisposed) return
        bgExecutor.submit {
            val stateService = EzCrReviewStateService.getInstance(project)
            val rawRef = EzCrSettingsService.getInstance(project).currentState.targetBranch
            for ((repoPath, baseline) in repoBaselines) {
                val scopeId = stateService.buildScopeId(
                    repoPath,
                    baseline.localBranchOrHead,
                    rawRef
                )
                stateService.clearScope(scopeId)
            }
            runFullRefreshInternal()
        }
    }

    fun fetchRemoteBranches() {
        val repos = EzCrGitService.getInstance(project).getRepositories()
        if (repos.isEmpty()) return

        ProgressManager.getInstance().run(object : Task.Backgroundable(
            project,
            EzCrBundle.msg("tw.fetchRunning"),
            true
        ) {
            override fun run(indicator: ProgressIndicator) {
                GitFetchSupport.fetchSupport(project).fetchDefaultRemote(repos)
                scheduleFullRefresh(50)
                notifyInfo(EzCrBundle.msg("tw.fetchDone"))
            }
        })
    }

    fun navigateUnreviewed(currentEditor: Editor?, forward: Boolean) {
        val summary = latestSummary
        if (!summary.hasActiveBaseline) {
            notifyInfo(EzCrBundle.msg("notify.noBaselineYet"))
            return
        }
        if (summary.unreviewedUnits == 0) {
            notifyInfo(EzCrBundle.msg("notify.allReviewed", summary.resolvedTargetBranch))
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
            if (project.isDisposed) return@invokeLater
            val descriptor = OpenFileDescriptor(project, vf, targetLine, 0)
            FileEditorManager.getInstance(project).openTextEditor(descriptor, true)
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
                if (project.isDisposed) return@invokeLater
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

                val leftTitle = "${snap.targetBranch} (${snap.baseRevision.take(7)})"
                val rightTitle = if (vf != null) "Local (${snap.relativePath})" else "Deleted Locally"
                val dialogTitle = "EzCR Diff: ${snap.relativePath} ($leftTitle)"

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

    private fun runFullRefreshInternal() {
        if (project.isDisposed) return
        try {
            val settingsService = EzCrSettingsService.getInstance(project)
            val settings = settingsService.currentState
            val gitService = EzCrGitService.getInstance(project)
            val repos = gitService.getRepositories()

            if (repos.isEmpty()) {
                snapshotMap.clear()
                repoBaselines.clear()
                latestSummary = ProjectReviewSummary(
                    hasGitRepo = false,
                    hasActiveBaseline = false,
                    resolvedTargetBranch = "",
                    baseCommitShort = "",
                    comparisonMode = settings.comparisonMode,
                    files = emptyList()
                )
                publishSummaryUpdateOnEdt()
                return
            }

            if (!settingsService.hasActiveBaseline) {
                snapshotMap.clear()
                repoBaselines.clear()
                latestSummary = ProjectReviewSummary(
                    hasGitRepo = true,
                    hasActiveBaseline = false,
                    resolvedTargetBranch = "",
                    baseCommitShort = "",
                    comparisonMode = settings.comparisonMode,
                    files = emptyList()
                )
                publishSummaryUpdateOnEdt()
                return
            }

            val newSnapshots = LinkedHashMap<String, FileReviewSnapshot>()
            val displayLabel = settings.targetDisplayLabel.ifBlank { settings.targetBranch }
            var primaryResolvedBranch = displayLabel
            var primaryBaseShort = ""
            var anyBaselineResolved = false

            val openDocsByPath: Map<String, Pair<VirtualFile, String>> = ReadAction.compute<Map<String, Pair<VirtualFile, String>>, Throwable> {
                val map = HashMap<String, Pair<VirtualFile, String>>()
                val fdm = FileDocumentManager.getInstance()
                for (editor in EditorFactory.getInstance().allEditors) {
                    if (editor.project != null && editor.project != project) continue
                    val vf = fdm.getFile(editor.document) ?: continue
                    if (vf.isInLocalFileSystem && !vf.fileType.isBinary) {
                        map[vf.path] = vf to editor.document.immutableCharSequence.toString()
                    }
                }
                for (doc in fdm.unsavedDocuments) {
                    val vf = fdm.getFile(doc) ?: continue
                    if (vf.isInLocalFileSystem && !vf.fileType.isBinary) {
                        map[vf.path] = vf to doc.immutableCharSequence.toString()
                    }
                }
                map
            }

            repoBaselines.clear()
            for (repo in repos) {
                val baseline = gitService.resolveBaseline(
                    repo = repo,
                    configuredTarget = settings.targetBranch,
                    displayLabel = displayLabel,
                    mode = settings.comparisonMode
                ) ?: continue

                repoBaselines[repo.root.path] = baseline
                if (!anyBaselineResolved) {
                    anyBaselineResolved = true
                    primaryResolvedBranch = baseline.resolvedTargetBranch
                    primaryBaseShort = baseline.baseCommitHash.take(7)
                }

                val changedEntries = LinkedHashMap<String, EzCrGitService.RawChangedFile>()
                for (entry in gitService.listChangedFilesAgainstWorkingTree(repo, baseline.baseCommitHash)) {
                    changedEntries[entry.relativePath] = entry
                }

                for ((_, pair) in openDocsByPath) {
                    val vf = pair.first
                    val relPath = VfsUtilCore.getRelativePath(vf, repo.root, '/') ?: continue
                    if (!changedEntries.containsKey(relPath)) {
                        if (!gitService.isFileIgnoredOrUntrackedCheck(repo.root, relPath)) {
                            changedEntries[relPath] = EzCrGitService.RawChangedFile(
                                relativePath = relPath,
                                changeType = FileChangeType.MODIFIED
                            )
                        }
                    }
                }

                for (entry in changedEntries.values) {
                    val snap = computeSnapshotForEntry(
                        repo = repo,
                        baseline = baseline,
                        rawRefKey = settings.targetBranch,
                        entry = entry,
                        inMemoryText = openDocsByPath["${repo.root.path}/${entry.relativePath}"]?.second,
                        ignoreTrimWhitespace = settings.ignoreTrimWhitespace
                    )
                    if (snap != null && snap.isChanged) {
                        newSnapshots[fileKey(repo.root.path, snap.relativePath)] = snap
                    }
                }
            }

            snapshotMap.clear()
            snapshotMap.putAll(newSnapshots)

            val sortedFiles = newSnapshots.values.sortedWith(
                compareBy<FileReviewSnapshot> { it.isFullyReviewed }
                    .thenBy { it.relativePath }
            )

            latestSummary = ProjectReviewSummary(
                hasGitRepo = true,
                hasActiveBaseline = true,
                baselineValid = anyBaselineResolved,
                resolvedTargetBranch = primaryResolvedBranch,
                baseCommitShort = primaryBaseShort,
                comparisonMode = settings.comparisonMode,
                files = sortedFiles
            )
            publishSummaryUpdateOnEdt()
        } catch (t: Throwable) {
            log.warn("EzCR full refresh encountered an unexpected error", t)
        }
    }

    private fun refreshSingleVirtualFileInternal(vf: VirtualFile, docHint: Document?) {
        if (project.isDisposed || vf.fileType.isBinary) return
        val settingsService = EzCrSettingsService.getInstance(project)
        if (!settingsService.hasActiveBaseline) return

        val gitService = EzCrGitService.getInstance(project)
        val repo = gitService.findRepositoryForFile(vf) ?: return
        val relPath = VfsUtilCore.getRelativePath(vf, repo.root, '/') ?: return
        val settings = settingsService.currentState
        val displayLabel = settings.targetDisplayLabel.ifBlank { settings.targetBranch }

        val baseline = repoBaselines[repo.root.path]
            ?: gitService.resolveBaseline(repo, settings.targetBranch, displayLabel, settings.comparisonMode)?.also {
                repoBaselines[repo.root.path] = it
            } ?: return

        val existingSnap = snapshotMap[fileKey(repo.root.path, relPath)]
        if (existingSnap == null && gitService.isFileIgnoredOrUntrackedCheck(repo.root, relPath)) {
            return
        }

        val currentText = ReadAction.compute<String?, Throwable> {
            val doc = docHint ?: FileDocumentManager.getInstance().getDocument(vf)
            doc?.immutableCharSequence?.toString()
        } ?: readDiskFileSafely(File(vf.path), vf.charset)

        val entry = EzCrGitService.RawChangedFile(
            relativePath = relPath,
            oldRelativePath = existingSnap?.oldRelativePath,
            changeType = existingSnap?.changeType ?: FileChangeType.MODIFIED
        )

        val newSnap = computeSnapshotForEntry(
            repo = repo,
            baseline = baseline,
            rawRefKey = settings.targetBranch,
            entry = entry,
            inMemoryText = currentText,
            ignoreTrimWhitespace = settings.ignoreTrimWhitespace
        )

        val mapKey = fileKey(repo.root.path, relPath)
        if (newSnap != null && newSnap.isChanged) {
            snapshotMap[mapKey] = newSnap
        } else {
            snapshotMap.remove(mapKey)
        }

        val sortedFiles = snapshotMap.values.sortedWith(
            compareBy<FileReviewSnapshot> { it.isFullyReviewed }
                .thenBy { it.relativePath }
        )
        latestSummary = ProjectReviewSummary(
            hasGitRepo = true,
            hasActiveBaseline = true,
            baselineValid = true,
            resolvedTargetBranch = baseline.resolvedTargetBranch,
            baseCommitShort = baseline.baseCommitHash.take(7),
            comparisonMode = settings.comparisonMode,
            files = sortedFiles
        )

        ApplicationManager.getApplication().invokeLater({
            if (project.isDisposed) return@invokeLater
            EzCrEditorHighlighterManager.getInstance(project).refreshFileEditors(vf)
            val publisher = project.messageBus.syncPublisher(EzCrChangeListener.TOPIC)
            publisher.onFileSnapshotUpdated(repo.root.path, relPath)
            publisher.onReviewSummaryUpdated()
        }, ModalityState.any())
    }

    private fun computeSnapshotForEntry(
        repo: GitRepository,
        baseline: EzCrGitService.ResolvedBaseline,
        rawRefKey: String,
        entry: EzCrGitService.RawChangedFile,
        inMemoryText: String?,
        ignoreTrimWhitespace: Boolean
    ): FileReviewSnapshot? {
        val gitService = EzCrGitService.getInstance(project)
        val stateService = EzCrReviewStateService.getInstance(project)
        val scopeId = stateService.buildScopeId(
            repo.root.path,
            baseline.localBranchOrHead,
            rawRefKey
        )

        if (entry.oldRelativePath != null) {
            stateService.copyFromOldPathIfMissing(scopeId, entry.oldRelativePath, entry.relativePath)
        }

        val ioFile = File(repo.root.path, entry.relativePath)
        val vf = LocalFileSystem.getInstance().findFileByIoFile(ioFile)
        if (vf != null && vf.fileType.isBinary) return null
        val charset = vf?.charset ?: Charsets.UTF_8

        val baseLookupPath = entry.oldRelativePath ?: entry.relativePath
        val baseBlob = gitService.getBaseFileContent(repo.root, baseline.baseCommitHash, baseLookupPath, charset)
        if (baseBlob is EzCrGitService.BaseBlobResult.Binary) return null
        val baseText = (baseBlob as? EzCrGitService.BaseBlobResult.Text)?.content

        val currentText: String? = when {
            entry.changeType == FileChangeType.DELETED && !ioFile.exists() -> null
            inMemoryText != null -> inMemoryText
            ioFile.isFile -> readDiskFileSafely(ioFile, charset) ?: return null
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
            stateService.saveMigratedKeys(
                scopeId = scopeId,
                relativePath = entry.relativePath,
                newBaseBlobHash = currentBaseHash,
                migratedLineKeys = migratedLines,
                migratedDeletionKeys = migratedDels
            )
            record = stateService.getFileRecord(scopeId, entry.relativePath)
        }

        return LineReviewDiffEngine.buildSnapshot(
            repoRootPath = repo.root.path,
            relativePath = entry.relativePath,
            oldRelativePath = entry.oldRelativePath,
            changeType = entry.changeType,
            targetBranch = baseline.resolvedTargetBranch,
            baseRevision = baseline.baseCommitHash,
            baseText = baseText,
            currentText = currentText,
            reviewedLineKeys = record.reviewedLineKeys,
            reviewedDeletionKeys = record.reviewedDeletionKeys,
            deletedFileReviewed = record.deletedFileReviewed,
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
        }, ModalityState.any())
    }

    fun notifyInfo(content: String) {
        ApplicationManager.getApplication().invokeLater({
            if (project.isDisposed) return@invokeLater
            try {
                NotificationGroupManager.getInstance()
                    .getNotificationGroup("EzCR.Notifications")
                    .createNotification(EzCrBundle.msg("plugin.name"), content, NotificationType.INFORMATION)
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
