package pub.izumi.ezcr.integration

import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vcs.VcsDirectoryMapping
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import git4idea.GitVcs
import git4idea.GitReference
import git4idea.actions.branch.GitBranchActionsDataKeys
import git4idea.repo.GitRepositoryManager
import pub.izumi.ezcr.git.EzCrGitService
import pub.izumi.ezcr.model.BaselineRefreshProgress
import pub.izumi.ezcr.model.FileListViewMode
import pub.izumi.ezcr.model.LineDiffState
import pub.izumi.ezcr.service.EzCrProjectService
import pub.izumi.ezcr.state.EzCrRefreshListener
import pub.izumi.ezcr.state.EzCrReviewStateService
import pub.izumi.ezcr.state.EzCrSettingsService
import pub.izumi.ezcr.ui.EzCrColors
import pub.izumi.ezcr.ui.editor.EditorSelectionHelper
import pub.izumi.ezcr.ui.editor.EzCrEditorHighlighterManager
import pub.izumi.ezcr.ui.toolwindow.EzCrToolWindowPanel
import pub.izumi.ezcr.ui.toolwindow.EzCrTreeNodeData
import com.intellij.openapi.util.Disposer
import java.io.File
import java.nio.file.Files
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.TreePath

class EditorSelectionAndPlatformIntegrationTest : BasePlatformTestCase() {

    fun testPluginIdActionsAndServicesAreRegistered() {
        val pluginDescriptor = PluginManagerCore.getPlugin(PluginId.getId("pub.izumi.ezcr"))
        assertNotNull("Plugin pub.izumi.ezcr should be loaded", pluginDescriptor)

        val am = ActionManager.getInstance()
        val expectedActionIds = listOf(
            "EzCR.Git.SetBranchAsBaseline",
            "EzCR.Git.LogContextMenuGroup",
            "EzCR.ClearBaseline",
            "EzCR.MarkLinesReviewed",
            "EzCR.ReleaseLinesReview",
            "EzCR.ToggleLinesReview",
            "EzCR.NextUnreviewedChange",
            "EzCR.PrevUnreviewedChange",
            "EzCR.MarkCurrentFileReviewed",
            "EzCR.ReleaseCurrentFileReview",
            "EzCR.CompareFileWithBase",
            "EzCR.ToggleReviewHighlighting"
        )
        for (id in expectedActionIds) {
            assertNotNull("Expected action $id to be registered in plugin.xml", am.getAction(id))
        }

        val settings = EzCrSettingsService.getInstance(project)
        assertNotNull(settings)
        // Fresh project must NOT assume master; no baseline is active until user selects one in Git History
        assertFalse(settings.hasActiveBaseline)
        assertEquals("", settings.currentState.targetBranch)

        assertNotNull(EzCrReviewStateService.getInstance(project))
        assertNotNull(EzCrProjectService.getInstance(project))
    }

    fun testEditorSelectionHelperHandlesSingleLineMultiLineAndColumnZeroTrailingLine() {
        myFixture.configureByText(
            "Sample.java",
            """
            public class Sample {
                public int one() { return 1; }
                public int two() { return 2; }
                public int three() { return 3; }
                public int four() { return 4; }
            }
            """.trimIndent() + "\n"
        )

        val editor = myFixture.editor
        val doc = editor.document

        editor.selectionModel.removeSelection()
        editor.caretModel.moveToOffset(doc.getLineStartOffset(1) + 4)
        assertEquals(setOf(1), EditorSelectionHelper.getSelectedLines(editor))

        editor.selectionModel.setSelection(
            doc.getLineStartOffset(1) + 2,
            doc.getLineStartOffset(3) + 5
        )
        assertEquals(setOf(1, 2, 3), EditorSelectionHelper.getSelectedLines(editor))

        editor.selectionModel.setSelection(
            doc.getLineStartOffset(1),
            doc.getLineStartOffset(3)
        )
        assertEquals(setOf(1, 2), EditorSelectionHelper.getSelectedLines(editor))
    }

    fun testGitHistoryBranchBaselineCreationEditorHighlightersAndZeroGitPollution() {
        val repoDir = Files.createTempDirectory("ezcr-git-e2e").toFile()
        try {
            // 1. Initialize Git repo with a non-master custom release branch (`release/v2.0` & `origin/release-v2`)
            runGit(repoDir, "init", "-b", "release-v2")
            runGit(repoDir, "config", "user.email", "dev@ezcr.test")
            runGit(repoDir, "config", "user.name", "EzCR Test")

            val orderFile = File(repoDir, "OrderService.java")
            orderFile.writeText(
                """
                public class OrderService {
                    public int price() {
                        return 100;
                    }
                }
                """.trimIndent() + "\n"
            )
            File(repoDir, ".gitignore").writeText("/scratch/\n")
            val scratch = File(repoDir, "scratch").apply { mkdir() }
            val ignoredTrackedFile = File(scratch, "Tracked.java").apply { writeText("class Tracked {}\n") }
            val ignoredDeletedFile = File(scratch, "Deleted.java").apply { writeText("class Deleted {}\n") }
            val nested = File(repoDir, "nested").apply { mkdir() }
            File(nested, ".gitignore").writeText("*.tmp\n!保留 temporary.tmp\n")
            val configFile = File(repoDir, "Config [sample].txt").apply { writeText("value=1\n") }
            val cleanFile = File(repoDir, "Clean.java").apply { writeText("class Clean {}\n") }
            File(repoDir, ".gitattributes").writeText("*.txt text eol=crlf\n")
            runGit(repoDir, "add", "OrderService.java", ".gitignore", "nested/.gitignore", ".gitattributes", configFile.name, cleanFile.name)
            runGit(repoDir, "add", "-f", "scratch/Tracked.java", "scratch/Deleted.java")
            runGit(repoDir, "commit", "-m", "Initial release-v2 baseline")
            runGit(repoDir, "remote", "add", "origin", "https://example.com/ezcr-test.git")
            val releaseBaseSha = runGit(repoDir, "rev-parse", "HEAD").trim()
            runGit(repoDir, "update-ref", "refs/remotes/origin/release-v2", releaseBaseSha)

            // 2. Create feature branch off release-v2 with committed + unstaged + untracked changes
            runGit(repoDir, "checkout", "-b", "feat/vip-discount")
            orderFile.writeText(
                """
                public class OrderService {
                    public int price() {
                        int base = 100;
                        return base - 20;
                    }
                }
                """.trimIndent() + "\n"
            )
            runGit(repoDir, "commit", "-am", "Apply discount on feature branch")

            orderFile.writeText(
                """
                public class OrderService {
                    public int price() {
                        int base = 100;
                        int discount = 20;
                        return base - discount;
                    }
                }
                """.trimIndent() + "\n"
            )
            val auditLogFile = File(repoDir, "AuditLog.java").apply { writeText("public class AuditLog {}\n") }
            val stagedFile = File(repoDir, "Staged.java").apply { writeText("class Staged {}\n") }
            runGit(repoDir, "add", stagedFile.name)
            val web = File(repoDir, "web").apply { mkdir() }
            File(web, ".gitignore").writeText("node_modules\n")
            runGit(repoDir, "add", "web/.gitignore")
            val ignoredDependency = File(web, "node_modules/generated.js")
            ignoredDependency.parentFile.mkdirs()
            ignoredDependency.writeText("export const generated = true;\n")
            val untrackedDependency = File(repoDir, "web-new/node_modules/generated.js")
            untrackedDependency.parentFile.mkdirs()
            untrackedDependency.writeText("export const generated = true;\n")
            ignoredTrackedFile.writeText("class Tracked { int cache; }\n")
            assertTrue(ignoredDeletedFile.delete())
            File(scratch, "Untracked.java").writeText("class Untracked {}\n")
            File(nested, "ignored.tmp").writeText("ignored\n")
            File(nested, "保留 temporary.tmp").writeText("included by negation\n")

            val gitStatusBefore = runGit(repoDir, "status", "--porcelain=v1")

            // 3. Register repo in headless IntelliJ project
            val repoVf = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(repoDir)!!
            repoVf.refresh(false, true)

            val vcsManager = ProjectLevelVcsManager.getInstance(project)
            vcsManager.directoryMappings = listOf(VcsDirectoryMapping(repoVf.path, GitVcs.NAME))
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

            val gitRepo = ApplicationManager.getApplication()
                .executeOnPooledThread<git4idea.repo.GitRepository> {
                    val mgr = GitRepositoryManager.getInstance(project)
                    var repo = mgr.getRepositoryForRoot(repoVf)
                    var attempts = 0
                    while (repo == null && attempts < 20) {
                        Thread.sleep(50)
                        repo = mgr.getRepositoryForRoot(repoVf) ?: mgr.getRepositoryForFile(repoVf)
                        attempts++
                    }
                    checkNotNull(repo) { "GitRepository was not registered for ${repoVf.path}" }
                    repo.update()
                    repo
                }.get()
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

            val remoteReleaseBranch = gitRepo.branches.remoteBranches.first {
                it.nameForLocalOperations == "origin/release-v2"
            }

            val orderVf = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(orderFile)!!
            val auditLogVf = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(auditLogFile)!!
            val auditEditor = FileEditorManager.getInstance(project).openFile(auditLogVf, false).first() as TextEditor
            WriteAction.run<RuntimeException> { auditEditor.editor.document.setText("public class AuditLog { int unsaved; }\n") }
            val ignoredTrackedVf = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(ignoredTrackedFile)!!
            FileEditorManager.getInstance(project).openFile(ignoredTrackedVf, false)
            val cleanVf = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(cleanFile)!!
            FileEditorManager.getInstance(project).openFile(cleanVf, false)
            val configVf = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(configFile)!!
            val configEditor = FileEditorManager.getInstance(project).openFile(configVf, false).first() as TextEditor
            WriteAction.run<RuntimeException> { configEditor.editor.document.setText("value=2\n") }
            val fileEditor = FileEditorManager.getInstance(project).openFile(orderVf, true).first() as TextEditor
            val editor = fileEditor.editor

            val coordinator = EzCrProjectService.getInstance(project)
            EzCrSettingsService.getInstance(project).clearBaseline()
            coordinator.initializeIfNeeded()
            EzCrEditorHighlighterManager.getInstance(project).install()
            val updates = mutableListOf<BaselineRefreshProgress?>()
            project.messageBus.connect(testRootDisposable)
                .subscribe(EzCrRefreshListener.TOPIC, EzCrRefreshListener { updates.add(it) })

            ApplicationManager.getApplication().executeOnPooledThread {
                coordinator.refreshSynchronouslyForTest()
            }.get()
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

            // 4. Before selecting a branch in Git History: NO active baseline & NO highlighters!
            assertFalse(coordinator.getLatestSummary().hasActiveBaseline)
            assertNull(coordinator.getSnapshotForVirtualFile(orderVf))

            // 5. Simulate right-clicking `origin/release-v2` in IDEA Git History -> SetGitBranchAsBaselineAction!
            val setBaselineAction = ActionManager.getInstance().getAction("EzCR.Git.SetBranchAsBaseline")
            val singleRefContext = SimpleDataContext.builder()
                .add(CommonDataKeys.PROJECT, project)
                .add(DataKey.create<GitReference>("Git.Selected.Ref"), remoteReleaseBranch)
                .build()
            val singleRefEvent = AnActionEvent.createEvent(
                setBaselineAction, singleRefContext, null, ActionPlaces.VCS_LOG_BRANCHES_PLACE,
                com.intellij.openapi.actionSystem.ActionUiKind.NONE, null
            )
            setBaselineAction.update(singleRefEvent)
            assertTrue(singleRefEvent.presentation.isEnabledAndVisible)
            assertTrue(singleRefEvent.presentation.text.orEmpty().contains("origin/release-v2"))
            val dataContext = SimpleDataContext.builder()
                .add(CommonDataKeys.PROJECT, project)
                .add(GitBranchActionsDataKeys.BRANCHES, listOf(remoteReleaseBranch))
                .build()
            val actionEvent = AnActionEvent.createEvent(
                setBaselineAction,
                dataContext,
                null,
                ActionPlaces.VCS_LOG_BRANCHES_PLACE,
                com.intellij.openapi.actionSystem.ActionUiKind.NONE,
                null
            )
            setBaselineAction.actionPerformed(actionEvent)

            ApplicationManager.getApplication().executeOnPooledThread {
                coordinator.refreshSynchronouslyForTest()
            }.get()
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

            // 6. Default scope matches Git, including staged additions and unsaved edits to tracked files.
            val summary = coordinator.getLatestSummary()
            assertTrue(summary.hasActiveBaseline)
            assertEquals("origin/release-v2", summary.resolvedTargetBranch)
            assertEquals(releaseBaseSha.take(7), summary.baseCommitShort)
            val trackedChanges = setOf("OrderService.java", "Staged.java", "web/.gitignore", configFile.name)
            assertEquals(trackedChanges, summary.files.map { it.relativePath }.toSet())
            assertNull(coordinator.getSnapshotForVirtualFile(auditLogVf))
            val trackedEditorPaths = ApplicationManager.getApplication().executeOnPooledThread<Set<String>> {
                EzCrGitService.getInstance(project).findTrackedPaths(repoVf, setOf(configFile.name, "web"))
            }.get()
            assertEquals(setOf(configFile.name), trackedEditorPaths)
            ApplicationManager.getApplication().executeOnPooledThread {
                coordinator.refreshSynchronouslyForTest(auditLogVf)
            }.get()
            assertNull(coordinator.getSnapshotForVirtualFile(auditLogVf))
            assertEquals(trackedChanges, coordinator.getLatestSummary().files.map { it.relativePath }.toSet())

            assertTrue(updates.contains(BaselineRefreshProgress("origin/release-v2")))
            assertTrue(updates.contains(BaselineRefreshProgress("origin/release-v2", totalFiles = 4)))
            assertTrue(updates.contains(BaselineRefreshProgress("origin/release-v2", processedFiles = 4, totalFiles = 4)))
            assertNull(coordinator.refreshProgress)

            // 6b. Verify Tool Window List <-> Tree switching, persistence, selection transfer, and folder selection
            val toolWindowPanel = EzCrToolWindowPanel(project)
            try {
                assertEquals(FileListViewMode.LIST, toolWindowPanel.currentViewMode)
                assertEquals(4, toolWindowPanel.fileList.model.size)

                // Select `web/.gitignore` in List mode and switch to Tree mode
                val webIndex = (0 until toolWindowPanel.fileList.model.size).first {
                    toolWindowPanel.fileList.model.getElementAt(it).relativePath == "web/.gitignore"
                }
                toolWindowPanel.fileList.selectedIndex = webIndex

                toolWindowPanel.switchViewMode(FileListViewMode.TREE)
                assertEquals(FileListViewMode.TREE, toolWindowPanel.currentViewMode)
                assertEquals(FileListViewMode.TREE, EzCrSettingsService.getInstance(project).currentState.fileListViewMode)
                assertTrue("Switching view mode must not trigger a Git re-diff", coordinator.isComparisonCurrent())

                // Tree root should place `web` directory first, followed by 3 root-level files
                val treeRoot = toolWindowPanel.fileTree.model.root as DefaultMutableTreeNode
                assertEquals(4, treeRoot.childCount)
                val webDirNode = treeRoot.getChildAt(0) as DefaultMutableTreeNode
                val webDirData = webDirNode.userObject as EzCrTreeNodeData.DirectoryNode
                assertEquals("web", webDirData.displayName)
                assertEquals(1, webDirData.totalFiles)
                assertEquals(listOf("web/.gitignore"), toolWindowPanel.getSelectedSnapshots().map { it.relativePath })

                // Tree cell renderer renders both DirectoryNode and FileNode cleanly
                val renderer = toolWindowPanel.fileTree.cellRenderer
                renderer.getTreeCellRendererComponent(toolWindowPanel.fileTree, webDirNode, false, true, false, 0, false)
                renderer.getTreeCellRendererComponent(
                    toolWindowPanel.fileTree,
                    webDirNode.getChildAt(0),
                    true,
                    false,
                    true,
                    1,
                    true
                )

                // Collapse & expand all directories
                val webDirPath = TreePath(webDirNode.path)
                assertTrue(toolWindowPanel.fileTree.isExpanded(webDirPath))
                toolWindowPanel.collapseAllTreeDirectories()
                assertFalse(toolWindowPanel.fileTree.isExpanded(webDirPath))
                toolWindowPanel.expandAllTreeDirectories()
                assertTrue(toolWindowPanel.fileTree.isExpanded(webDirPath))

                // Selecting a directory resolves all descendant snapshots and transfers selection back to List mode
                toolWindowPanel.fileTree.selectionPath = webDirPath
                assertEquals(listOf("web/.gitignore"), toolWindowPanel.getSelectedSnapshots().map { it.relativePath })

                toolWindowPanel.switchViewMode(FileListViewMode.LIST)
                assertEquals(FileListViewMode.LIST, toolWindowPanel.currentViewMode)
                assertEquals(FileListViewMode.LIST, EzCrSettingsService.getInstance(project).currentState.fileListViewMode)
                assertEquals(listOf("web/.gitignore"), toolWindowPanel.getSelectedSnapshots().map { it.relativePath })
            } finally {
                EzCrSettingsService.getInstance(project).setFileListViewMode(FileListViewMode.LIST)
                Disposer.dispose(toolWindowPanel)
            }

            EzCrSettingsService.getInstance(project).updateSettings { it.includeUntrackedFiles = true }
            ApplicationManager.getApplication().executeOnPooledThread {
                coordinator.refreshSynchronouslyForTest()
            }.get()
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertEquals(
                trackedChanges + setOf("AuditLog.java", "nested/保留 temporary.tmp", "web-new/node_modules/generated.js"),
                coordinator.getLatestSummary().files.map { it.relativePath }.toSet()
            )
            assertNull(coordinator.getSnapshotForVirtualFile(ignoredTrackedVf))
            assertNull(coordinator.getSnapshotForVirtualFile(cleanVf))
            assertNotNull(coordinator.getSnapshotForVirtualFile(configVf))
            val filteredConfig = EzCrGitService.getInstance(project).getBaseFileContent(repoVf, releaseBaseSha, configFile.name)
            assertEquals(EzCrGitService.BaseBlobResult.Text("value=1\r\n"), filteredConfig)

            val snap0 = coordinator.getSnapshotForVirtualFile(orderVf)!!
            assertEquals(LineDiffState.BASELINE, snap0.stateForLine(0))
            assertEquals(LineDiffState.BASELINE, snap0.stateForLine(1))
            assertEquals(LineDiffState.CHANGED_UNREVIEWED, snap0.stateForLine(2))
            assertEquals(LineDiffState.CHANGED_UNREVIEWED, snap0.stateForLine(3))
            assertEquals(LineDiffState.CHANGED_UNREVIEWED, snap0.stateForLine(4))
            assertEquals(LineDiffState.BASELINE, snap0.stateForLine(5))

            // 7. Mark lines 2 and 3 as Reviewed -> verify green & amber highlighters
            coordinator.setLinesReviewed(orderVf, setOf(2, 3), reviewed = true)
            ApplicationManager.getApplication().executeOnPooledThread {
                Thread.sleep(150)
                coordinator.refreshSynchronouslyForTest()
            }.get()
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

            val snap1 = coordinator.getSnapshotForVirtualFile(orderVf)!!
            assertEquals(LineDiffState.CHANGED_REVIEWED, snap1.stateForLine(2))
            assertEquals(LineDiffState.CHANGED_REVIEWED, snap1.stateForLine(3))
            assertEquals(LineDiffState.CHANGED_UNREVIEWED, snap1.stateForLine(4))

            val bgRgbs = editor.markupModel.allHighlighters
                .mapNotNull { it.getTextAttributes(editor.colorsScheme)?.backgroundColor?.rgb }
                .toSet()
            assertTrue(bgRgbs.contains(EzCrColors.reviewedLineBackground(project).rgb))
            assertTrue(bgRgbs.contains(EzCrColors.unreviewedLineBackground(project).rgb))

            // 8. Release review on line 3 -> line 2 stays Reviewed, line 3 returns to Unreviewed
            coordinator.setLinesReviewed(orderVf, setOf(3), reviewed = false)
            ApplicationManager.getApplication().executeOnPooledThread {
                Thread.sleep(150)
                coordinator.refreshSynchronouslyForTest()
            }.get()
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

            val snap2 = coordinator.getSnapshotForVirtualFile(orderVf)!!
            assertEquals(LineDiffState.CHANGED_REVIEWED, snap2.stateForLine(2))
            assertEquals(LineDiffState.CHANGED_UNREVIEWED, snap2.stateForLine(3))

            // A single-file refresh also removes a cached snapshot after the ignore rules change.
            val localExclude = File(repoDir, ".git/info/exclude")
            val originalExclude = localExclude.readBytes()
            try {
                assertNotNull(coordinator.getSnapshotForVirtualFile(auditLogVf))
                localExclude.appendText("\n/AuditLog.java\n")
                ApplicationManager.getApplication().executeOnPooledThread {
                    coordinator.refreshSynchronouslyForTest(auditLogVf)
                }.get()
                assertNull(coordinator.getSnapshotForVirtualFile(auditLogVf))
                assertFalse(coordinator.getLatestSummary().files.any { it.relativePath == "AuditLog.java" })
            } finally {
                localExclude.writeBytes(originalExclude)
            }

            EzCrSettingsService.getInstance(project).updateSettings { it.includeUntrackedFiles = false }
            ApplicationManager.getApplication().executeOnPooledThread {
                coordinator.refreshSynchronouslyForTest()
            }.get()
            assertEquals(trackedChanges, coordinator.getLatestSummary().files.map { it.relativePath }.toSet())

            // Advance the selected branch without changing the feature branch or its working tree.
            val featureTree = runGit(repoDir, "rev-parse", "HEAD^{tree}").trim()
            val releaseTipSha = runGit(repoDir, "commit-tree", featureTree, "-p", releaseBaseSha, "-m", "Advance release-v2").trim()
            runGit(repoDir, "update-ref", "refs/remotes/origin/release-v2", releaseTipSha)
            ApplicationManager.getApplication().executeOnPooledThread {
                coordinator.refreshSynchronouslyForTest()
            }.get()
            assertEquals(releaseTipSha.take(7), coordinator.getLatestSummary().baseCommitShort)
            assertEquals(trackedChanges, coordinator.getLatestSummary().files.map { it.relativePath }.toSet())
            val updatedOrder = coordinator.getSnapshotForVirtualFile(orderVf)!!
            assertEquals(LineDiffState.BASELINE, updatedOrder.stateForLine(2))
            assertEquals(LineDiffState.CHANGED_UNREVIEWED, updatedOrder.stateForLine(3))
            assertEquals(LineDiffState.CHANGED_UNREVIEWED, updatedOrder.stateForLine(4))

            // Closing the baseline exits review highlighting.
            coordinator.closeActiveBaseline()
            ApplicationManager.getApplication().executeOnPooledThread {
                coordinator.refreshSynchronouslyForTest()
            }.get()
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

            assertFalse(coordinator.getLatestSummary().hasActiveBaseline)
            assertNull(coordinator.getSnapshotForVirtualFile(orderVf))

            // 10. Verify 100% Git status isolation
            val gitStatusAfter = runGit(repoDir, "status", "--porcelain=v1")
            assertEquals(gitStatusBefore, gitStatusAfter)
        } finally {
            EzCrSettingsService.getInstance(project).updateSettings { it.includeUntrackedFiles = false }
            EzCrSettingsService.getInstance(project).clearBaseline()
            FileEditorManager.getInstance(project).allEditors.forEach { ed ->
                ed.file?.let { FileEditorManager.getInstance(project).closeFile(it) }
            }
            ProjectLevelVcsManager.getInstance(project).directoryMappings = emptyList()
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            FileUtil.delete(repoDir)
        }
    }

    private fun runGit(workDir: File, vararg args: String): String {
        val cmd = listOf("git") + args.toList()
        val proc = ProcessBuilder(cmd)
            .directory(workDir)
            .redirectErrorStream(true)
            .start()
        val output = proc.inputStream.bufferedReader().readText()
        val code = proc.waitFor()
        assertEquals("Git command failed ($cmd): $output", 0, code)
        return output
    }
}
