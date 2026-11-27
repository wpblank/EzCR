package pub.izumi.ezcr.integration

import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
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
import git4idea.actions.branch.GitBranchActionsDataKeys
import git4idea.repo.GitRepositoryManager
import pub.izumi.ezcr.model.ComparisonMode
import pub.izumi.ezcr.model.LineDiffState
import pub.izumi.ezcr.service.EzCrProjectService
import pub.izumi.ezcr.state.EzCrReviewStateService
import pub.izumi.ezcr.state.EzCrSettingsService
import pub.izumi.ezcr.ui.EzCrColors
import pub.izumi.ezcr.ui.editor.EditorSelectionHelper
import pub.izumi.ezcr.ui.editor.EzCrEditorHighlighterManager
import java.io.File
import java.nio.file.Files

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
        assertEquals(ComparisonMode.MERGE_BASE, settings.currentState.comparisonMode)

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
            runGit(repoDir, "add", "OrderService.java")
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
            File(repoDir, "AuditLog.java").writeText("public class AuditLog {}\n")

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
            val fileEditor = FileEditorManager.getInstance(project).openFile(orderVf, true).first() as TextEditor
            val editor = fileEditor.editor

            val coordinator = EzCrProjectService.getInstance(project)
            EzCrSettingsService.getInstance(project).clearBaseline()
            EzCrEditorHighlighterManager.getInstance(project).install()

            ApplicationManager.getApplication().executeOnPooledThread {
                coordinator.refreshSynchronouslyForTest()
            }.get()
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

            // 4. Before selecting a branch in Git History: NO active baseline & NO highlighters!
            assertFalse(coordinator.getLatestSummary().hasActiveBaseline)
            assertNull(coordinator.getSnapshotForVirtualFile(orderVf))

            // 5. Simulate right-clicking `origin/release-v2` in IDEA Git History -> SetGitBranchAsBaselineAction!
            val setBaselineAction = ActionManager.getInstance().getAction("EzCR.Git.SetBranchAsBaseline")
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

            // 6. Verify active baseline is `origin/release-v2` and all files/lines are tracked accurately
            val summary = coordinator.getLatestSummary()
            assertTrue(summary.hasActiveBaseline)
            assertEquals("origin/release-v2", summary.resolvedTargetBranch)
            assertEquals(2, summary.totalFiles)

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

            // 9. Closing active baseline cleanly exits review highlighting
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
