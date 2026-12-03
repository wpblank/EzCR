package pub.izumi.ezcr.integration

import com.intellij.DynamicBundle
import com.intellij.dvcs.repo.VcsRepositoryManager
import com.intellij.icons.AllIcons
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.keymap.impl.ui.ActionsTreeUtil
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.util.io.FileUtil
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.intellij.util.xmlb.XmlSerializer
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vcs.VcsDirectoryMapping
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.SimpleColoredComponent
import com.intellij.vcs.log.CommitId
import com.intellij.vcs.log.VcsCommitMetadata
import com.intellij.vcs.log.VcsFullCommitDetails
import com.intellij.vcs.log.VcsLogCommitSelection
import com.intellij.vcs.log.VcsLogDataKeys
import com.intellij.vcs.log.impl.HashImpl
import git4idea.GitVcs
import git4idea.GitReference
import git4idea.actions.branch.GitBranchActionsDataKeys
import git4idea.repo.GitRepositoryManager
import org.jdom.Element
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.git.EzCrGitService
import pub.izumi.ezcr.model.ReviewBaseline
import pub.izumi.ezcr.model.BaselineRefreshProgress
import pub.izumi.ezcr.model.FileListViewMode
import pub.izumi.ezcr.model.FileChangeType
import pub.izumi.ezcr.model.FileReviewSnapshot
import pub.izumi.ezcr.model.LineDiffState
import pub.izumi.ezcr.model.UiLanguage
import pub.izumi.ezcr.coverage.EzCrCoverageService
import pub.izumi.ezcr.coverage.EzCrDisplayMode
import pub.izumi.ezcr.service.EzCrProjectService
import pub.izumi.ezcr.state.EzCrChangeListener
import pub.izumi.ezcr.state.EzCrRefreshListener
import pub.izumi.ezcr.state.EzCrReviewStateService
import pub.izumi.ezcr.state.EzCrPreferences
import pub.izumi.ezcr.state.EzCrSettingsService
import pub.izumi.ezcr.state.ReviewProject
import pub.izumi.ezcr.ui.ReviewProjectUi
import pub.izumi.ezcr.ui.EzCrColors
import pub.izumi.ezcr.diff.LineReviewDiffEngine
import pub.izumi.ezcr.ui.editor.EzCrHunkPopup
import pub.izumi.ezcr.ui.editor.EditorSelectionHelper
import pub.izumi.ezcr.ui.editor.EzCrEditorHighlighterManager
import pub.izumi.ezcr.ui.settings.EzCrSettingsConfigurable
import pub.izumi.ezcr.ui.toolwindow.EzCrToolWindowPanel
import pub.izumi.ezcr.ui.toolwindow.EzCrTreeNodeData
import com.intellij.openapi.util.Disposer
import java.awt.Container
import java.io.File
import java.nio.file.Files
import java.util.Locale
import javax.swing.JCheckBox
import javax.swing.JComboBox
import java.util.function.Consumer
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.JProgressBar
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.TreePath

class EditorSelectionAndPlatformIntegrationTest : BasePlatformTestCase() {

    fun testToolWindowFileMenuPutsReviewActionsBeforeOpenActions() {
        val snapshot = FileReviewSnapshot(
            repoRootPath = "/repo",
            relativePath = "first.txt",
            changeType = FileChangeType.MODIFIED,
            baseline = ReviewBaseline("main"),
            baseRevision = "",
            baseBlobHash = "",
            hunks = emptyList(),
            lineStates = mapOf(0 to LineDiffState.CHANGED_UNREVIEWED),
            deletedHunkReviewed = emptyMap()
        )
        val panel = EzCrToolWindowPanel(project)
        try {
            // IntelliJ removes mnemonic markers (such as &) from presentation text.
            fun menuText(key: String): String? = Presentation().apply { text = EzCrBundle.msg(key) }.text
            val reviewActions = listOf(menuText("tw.markSelectedFiles"), menuText("tw.releaseSelectedFiles"))
            fun menuEntries(single: FileReviewSnapshot?, selected: List<FileReviewSnapshot>): List<String?> =
                panel.snapshotPopupGroup(single, selected).getChildren(null).map {
                    if (it is Separator) null else it.templatePresentation.text
                }

            assertEquals(
                reviewActions + listOf(null, menuText("tw.jumpFirstUnreviewed"), menuText("tw.openDiff")),
                menuEntries(snapshot, listOf(snapshot))
            )
            assertEquals(reviewActions, menuEntries(null, listOf(snapshot, snapshot.copy(relativePath = "second.txt"))))
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun testPluginIdActionsAndServicesAreRegistered() {
        val pluginDescriptor = PluginManagerCore.getPlugin(PluginId.getId("pub.izumi.ezcr"))
        assertNotNull("Plugin pub.izumi.ezcr should be loaded", pluginDescriptor)

        val am = ActionManager.getInstance()
        assertNull(am.getAction("EzCR.ClearBaseline"))
        val expectedActionIds = listOf(
            "EzCR.Git.SetBranchAsBaseline",
            "EzCR.Git.LogContextMenuGroup",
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
        assertTrue(settings.currentState.reviewProjects.isEmpty())

        assertNotNull(EzCrReviewStateService.getInstance(project))
        assertNotNull(EzCrProjectService.getInstance(project))
    }

    fun testLanguageFollowsTheIdeAndCanBeOverriddenInSettings() {
        val preferences = EzCrPreferences.getInstance()
        val original = preferences.currentState
        val configurable = EzCrSettingsConfigurable(project)
        try {
            val savedWithoutLanguage = XmlSerializer.deserialize(
                Element("EzCrPreferences"), EzCrPreferences.StateBean::class.java
            )
            preferences.loadState(savedWithoutLanguage)
            assertEquals(UiLanguage.AUTO, preferences.currentState.language)

            val ideLanguage = EzCrBundle.languageForIde(DynamicBundle.getLocale())
            val systemLocale = Locale.getDefault()
            try {
                Locale.setDefault(if (ideLanguage == UiLanguage.ZH_CN) Locale.ENGLISH else Locale.SIMPLIFIED_CHINESE)
                assertEquals(EzCrBundle.msg(ideLanguage, "projects.select"), EzCrBundle.msg("projects.select"))
            } finally {
                Locale.setDefault(systemLocale)
            }

            val keymapAction = ActionsTreeUtil.getTemplatePresentation("EzCR.MarkLinesReviewed", null)!!
            val component = configurable.createComponent()
            val comboBox = UIUtil.findComponentsOfType(component, JComboBox::class.java)
                .single { it.getItemAt(0).toString() == EzCrBundle.msg("lang.auto") }
            var languageChanges = 0
            ApplicationManager.getApplication().messageBus.connect(testRootDisposable)
                .subscribe(EzCrChangeListener.TOPIC, object : EzCrChangeListener {
                    override fun onLanguageChanged() { languageChanges++ }
                    override fun onSettingsChanged() { fail("Changing the language must use the language change event") }
                })

            for ((language, index) in listOf(UiLanguage.ZH_CN to 1, UiLanguage.EN to 2, UiLanguage.AUTO to 0)) {
                comboBox.selectedIndex = index
                assertTrue(configurable.isModified)
                configurable.apply()
                assertFalse(configurable.isModified)
                assertEquals(language, preferences.currentState.language)
                assertEquals(language, XmlSerializer.deserialize(
                    XmlSerializer.serialize(preferences.getState()), EzCrPreferences.StateBean::class.java
                ).language)
                val displayedLanguage = if (language == UiLanguage.AUTO) ideLanguage else language
                val pinned = BaselineRefreshProgress(ReviewBaseline.commit("a".repeat(40)))
                assertEquals(EzCrBundle.msg(displayedLanguage, "baseline.commit", "aaaaaaa"), EzCrBundle.baselineLabel(pinned))
                assertEquals(EzCrBundle.msg(displayedLanguage, "action.markReviewed.text"), keymapAction.text)
                assertEquals(EzCrBundle.msg(displayedLanguage, "action.markReviewed.desc"), keymapAction.description)
                val labels = UIUtil.findComponentsOfType(component, JCheckBox::class.java).map { it.text }
                assertContainsElements(labels, EzCrBundle.msg(displayedLanguage, "settings.includeUntracked"))
            }
            assertEquals(3, languageChanges)
        } finally {
            configurable.disposeUIResources()
            preferences.loadState(original)
        }
    }

    fun testNamedProjectsSurviveSerialization() {
        val settings = EzCrSettingsService.getInstance(project)
        val progress = EzCrReviewStateService.getInstance(project)
        try {
            val root = "/repo"
            assertTrue(settings.createProject(root, "feature/live", ReviewBaseline("origin/release")))
            val active = settings.projectFor(root, "feature/live")!!
            assertEquals(EzCrBundle.msg("projects.default"), active.displayName())
            assertTrue(settings.createProject(root, "feature/old", ReviewBaseline("origin/release"), "Feature/Old"))
            assertTrue(settings.createProject("/other", "feature/live", ReviewBaseline("origin/release")))
            assertNull(settings.projectFor(root, "feature/new"))
            assertFalse(settings.createProject(root, "feature/new", ReviewBaseline("main")))
            assertFalse(settings.createProject(root, "feature/new", ReviewBaseline("main"), "  "))
            assertFalse(settings.createProject(root, "feature/new", ReviewBaseline("main"), "Feature/Old"))
            val pinned = ReviewBaseline.commit("a".repeat(40))
            assertTrue(settings.createProject(root, "feature/new", pinned, "Payments"))
            assertFalse(settings.renameProject(active, "payments"))
            assertTrue(settings.renameProject(active, "Orders"))
            assertFalse(settings.createProject(root, "feature/live", ReviewBaseline("other-base")))
            assertFalse(settings.createProject(root, "feature/new", ReviewBaseline(pinned.ref)))
            val before = settings.currentState.reviewProjects
            val xml = XmlSerializer.serialize(settings.currentState)
            settings.loadState(XmlSerializer.deserialize(xml, EzCrSettingsService.StateBean::class.java))
            assertEquals(before, settings.currentState.reviewProjects)
            assertEquals("Orders", settings.projectFor(root, "feature/live")!!.name)
            assertEquals("origin/release", settings.projectFor(root, "feature/live")!!.baseline.ref)
            assertEquals(pinned, settings.projectFor(root, "feature/new")!!.baseline)
            assertEquals("origin/release", settings.projectFor("/other", "feature/live")!!.baseline.ref)
            assertNull(settings.projectFor(root, "feature/unbound"))
        } finally {
            settings.loadState(EzCrSettingsService.StateBean())
            progress.loadState(EzCrReviewStateService.RootState())
        }
    }

    fun testPreviouslyClosedBranchProjectKeepsItsBaseline() {
        val xml = JDOMUtil.load("""<ReviewProject>
            <option name="repoRoot" value="/repo"/>
            <option name="localBranch" value="dev"/>
            <option name="targetBranch" value="origin/main"/>
            <option name="enabled" value="false"/>
        </ReviewProject>""")
        val entry = XmlSerializer.deserialize(xml, ReviewProject::class.java)
        assertEquals(ReviewBaseline("origin/main"), entry.baseline)
        assertEquals("origin/main", entry.baseline.scopeKey())
    }

    fun testPreferencesSharedAcrossProjectsAndProjectReviewDataSavedTogether() {
        val dir = Files.createTempDirectory("ezcr-project-storage")
        val disposable = Disposer.newDisposable()
        val preferences = EzCrPreferences.getInstance()
        val initialMode = preferences.currentState.fileListViewMode
        try {
            val ideaDir = Files.createDirectory(dir.resolve(".idea"))
            Files.writeString(ideaDir.resolve("misc.xml"), """<project version="4"/>""")
            runGit(dir.toFile(), "init", "-q")
            val other = PlatformTestUtil.loadAndOpenProject(dir, disposable)
            val firstPanel = EzCrToolWindowPanel(project)
            Disposer.register(disposable, firstPanel)
            val otherPanel = EzCrToolWindowPanel(other)
            Disposer.register(disposable, otherPanel)
            val newMode = if (initialMode == FileListViewMode.LIST) FileListViewMode.TREE else FileListViewMode.LIST
            firstPanel.switchViewMode(newMode)
            assertEquals(newMode, otherPanel.currentViewMode)

            val root = dir.toString()
            val bindings = EzCrSettingsService.getInstance(other)
            val progress = EzCrReviewStateService.getInstance(other)
            assertTrue(bindings.createProject(root, "feature", ReviewBaseline("main")))
            val scope = progress.buildScopeId(root, "feature", "main")
            progress.updateKeys(scope, "Main.kt", "blob", lineKeysToAdd = listOf("reviewed-line"))
            assertNull(EzCrSettingsService.getInstance(project).projectFor(root, "feature"))
            assertTrue(EzCrReviewStateService.getInstance(project).getFileRecord(scope, "Main.kt").reviewedLineKeys.isEmpty())
            PlatformTestUtil.saveProject(other, true)

            val saved = Files.readString(ideaDir.resolve("ezcr.xml"))
            assertTrue(saved.contains("EzCrSettingsState") && saved.contains("feature"))
            assertTrue(saved.contains("EzCrReviewProgressState") && saved.contains("reviewed-line"))
            assertFalse(saved.contains("fileListViewMode"))

            val repoRoot = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir)!!
            val excluded = ApplicationManager.getApplication().executeOnPooledThread<Set<String>> {
                EzCrGitService.getInstance(other).findExcludedReviewPaths(repoRoot, setOf(".idea/ezcr.xml", "src/ezcr.xml"))
            }.get()
            assertEquals(setOf(".idea/ezcr.xml"), excluded)
        } finally {
            preferences.setFileListViewMode(initialMode)
            Disposer.dispose(disposable)
            FileUtil.delete(dir.toFile())
        }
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
        val originalPreferences = EzCrPreferences.getInstance().currentState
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
            ActionUtil.performDumbAwareUpdate(setBaselineAction, singleRefEvent, false)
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
            ActionUtil.performActionDumbAwareWithCallbacks(setBaselineAction, actionEvent)

            ApplicationManager.getApplication().executeOnPooledThread {
                coordinator.refreshSynchronouslyForTest()
            }.get()
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

            // 6. Default scope matches Git, including staged additions and unsaved edits to tracked files.
            val summary = coordinator.getLatestSummary()
            assertTrue(summary.hasActiveBaseline)
            assertEquals("origin/release-v2", summary.baselineLabel)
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

            val expectedProgress = BaselineRefreshProgress(ReviewBaseline(remoteReleaseBranch.fullName))
            assertTrue(updates.contains(expectedProgress))
            assertTrue(updates.contains(expectedProgress.copy(totalFiles = 4)))
            assertTrue(updates.contains(expectedProgress.copy(processedFiles = 4, totalFiles = 4)))
            assertNull(coordinator.refreshProgress)

            // 6b. Verify Tool Window List <-> Tree switching, persistence, selection transfer, and folder selection
            val toolWindowPanel = EzCrToolWindowPanel(project)
            try {
                assertEquals(FileListViewMode.LIST, toolWindowPanel.currentViewMode)
                assertEquals(4, toolWindowPanel.fileList.model.size)
                assertEquals("${EzCrBundle.msg("projects.default")} ▾", toolWindowPanel.projectButton.text)
                assertEquals("feat/vip-discount → origin/release-v2", toolWindowPanel.branchPairLabel.text)

                val header = toolWindowPanel.projectButton.parent
                val toolbar = header.components.single { it is ActionToolbar } as ActionToolbar
                val toolbarActions = toolbar.actionGroup.getChildren(null)
                val locateAction = toolbarActions.single { it.templatePresentation.icon == AllIcons.General.Locate }
                val eyeAction = ActionManager.getInstance().getAction("EzCR.ToggleReviewHighlighting") as ToggleAction
                assertTrue(eyeAction in toolbarActions)
                val toolbarDataContext = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project).build()
                fun updateToolbarAction(action: AnAction): AnActionEvent = AnActionEvent.createEvent(
                    action, toolbarDataContext, null, "EzCR.ToolWindowToolbar", ActionUiKind.TOOLBAR, null
                ).also(action::update)

                val editorManager = FileEditorManager.getInstance(project)
                val listLocateEvent = updateToolbarAction(locateAction)
                assertTrue(listLocateEvent.presentation.isEnabled)
                locateAction.actionPerformed(listLocateEvent)
                assertEquals(listOf(orderFile.name), toolWindowPanel.getSelectedSnapshots().map { it.relativePath })

                fun reviewHighlights() = editor.markupModel.allHighlighters.filter {
                    it.getTextAttributes(editor.colorsScheme)?.backgroundColor == EzCrColors.unreviewedLineBackground()
                }
                val visibleHighlights = reviewHighlights()
                assertTrue(visibleHighlights.any { it.lineMarkerRenderer != null })
                val summaryBeforeToggle = coordinator.getLatestSummary()
                val hideMarks = updateToolbarAction(eyeAction)
                assertTrue(eyeAction.isSelected(hideMarks))
                eyeAction.actionPerformed(hideMarks)
                PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
                assertTrue(reviewHighlights().isEmpty())
                assertTrue(visibleHighlights.none { it.isValid })
                assertTrue(coordinator.isComparisonCurrent())
                assertSame(summaryBeforeToggle, coordinator.getLatestSummary())
                assertEquals(listOf(orderFile.name), toolWindowPanel.getSelectedSnapshots().map { it.relativePath })

                val showMarks = updateToolbarAction(eyeAction)
                assertFalse(eyeAction.isSelected(showMarks))
                assertEquals(EzCrBundle.msg("tw.editorMarks.show"), showMarks.presentation.text)
                eyeAction.actionPerformed(showMarks)
                PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
                assertTrue(reviewHighlights().any { it.lineMarkerRenderer != null })

                val preferences = EzCrPreferences.getInstance()
                val savedLanguage = preferences.currentState.language
                val stripe = reviewHighlights().first { it.errorStripeTooltip != null }
                try {
                    for ((language, name) in listOf(UiLanguage.ZH_CN to "默认项目", UiLanguage.EN to "Default Project")) {
                        preferences.setLanguage(language)
                        assertEquals("$name ▾", toolWindowPanel.projectButton.text)
                        assertTrue(coordinator.isComparisonCurrent())
                        PlatformTestUtil.waitWithEventsDispatching("Review summary and editor tooltip did not switch languages", {
                            coordinator.getLatestSummary().projectLabel.startsWith("$name ·") &&
                                stripe.errorStripeTooltip == EzCrBundle.msg("state.unreviewed")
                        }, 30)
                        assertTrue(stripe.isValid)
                        assertSame(summary.files.first(), coordinator.getLatestSummary().files.first())
                    }
                } finally {
                    preferences.setLanguage(savedLanguage)
                }

                // Select `web/.gitignore` in List mode and switch to Tree mode
                val webIndex = (0 until toolWindowPanel.fileList.model.size).first {
                    toolWindowPanel.fileList.model.getElementAt(it).relativePath == "web/.gitignore"
                }
                toolWindowPanel.fileList.selectedIndex = webIndex

                assertFalse(header.components.any { it is JProgressBar })
                val labels = header.components.filterIsInstance<JLabel>()
                val summaryText = EzCrBundle.msg("tw.summary.progress", 0, summary.totalUnits, 0, summary.totalFiles)
                val reviewLabel = labels.single { it.text == summaryText }
                val refresh = project.messageBus.syncPublisher(EzCrRefreshListener.TOPIC)
                val projectButton = toolWindowPanel.projectButton
                val branchPairLabel = toolWindowPanel.branchPairLabel
                for ((width, height) in listOf(1280 to 200, 320 to 800, 1280 to 200)) {
                    toolWindowPanel.setSize(JBUI.size(width, height))
                    layoutChildren(toolWindowPanel)
                    val stacked = width == 320
                    assertEquals(stacked, toolbar.component.y >= projectButton.bounds.maxY)
                    assertEquals(projectButton.bounds.centerY, branchPairLabel.bounds.centerY, 1.0)
                    assertTrue(projectButton.bounds.maxX <= branchPairLabel.x)
                    for (control in header.components.filter { it.isVisible }) {
                        assertTrue(control.width > 0 && control.x >= 0 && control.bounds.maxX <= header.width)
                    }
                    assertTrue(reviewLabel.isVisible)
                    refresh.onRefreshProgressChanged(expectedProgress)
                    val scanning = EzCrBundle.msg("tw.refresh.scanning", summary.baselineLabel)
                    val loading = labels.single { it.isVisible && it.text == scanning }
                    assertNotNull(loading.icon)
                    assertFalse(reviewLabel.isVisible)
                    refresh.onRefreshProgressChanged(expectedProgress.copy(processedFiles = 2, totalFiles = 4))
                    layoutChildren(toolWindowPanel)
                    assertEquals(EzCrBundle.msg("tw.refresh.files", 2, 4), loading.text)
                    assertTrue(loading.width > 0 && loading.bounds.maxX <= header.width)
                    refresh.onRefreshProgressChanged(null)
                    assertFalse(loading.isVisible)
                    assertTrue(reviewLabel.isVisible)
                    assertEquals(summaryText, reviewLabel.text)
                    assertTrue(toolWindowPanel.fileList.visibleRect.height > 0)
                    assertEquals(webIndex, toolWindowPanel.fileList.selectedIndex)
                }

                toolWindowPanel.switchViewMode(FileListViewMode.TREE)
                assertEquals(FileListViewMode.TREE, toolWindowPanel.currentViewMode)
                assertFalse(reviewLabel.isVisible)
                refresh.onRefreshProgressChanged(expectedProgress.copy(processedFiles = 2, totalFiles = 4))
                assertTrue(labels.any { it.isVisible && it.text == EzCrBundle.msg("tw.refresh.files", 2, 4) })
                refresh.onRefreshProgressChanged(null)
                assertFalse(reviewLabel.isVisible)
                assertEquals(FileListViewMode.TREE, EzCrPreferences.getInstance().currentState.fileListViewMode)
                assertTrue("Switching view mode must not trigger a Git re-diff", coordinator.isComparisonCurrent())

                // Tree root should place `web` directory first, followed by 3 root-level files
                val treeRoot = toolWindowPanel.fileTree.model.root as DefaultMutableTreeNode
                assertEquals(4, treeRoot.childCount)
                val webDirNode = treeRoot.getChildAt(0) as DefaultMutableTreeNode
                val webDirData = webDirNode.userObject as EzCrTreeNodeData.DirectoryNode
                assertEquals("web", webDirData.displayName)
                assertEquals(1, webDirData.totalFiles)
                assertEquals(listOf("web/.gitignore"), toolWindowPanel.getSelectedSnapshots().map { it.relativePath })

                // The directory and its file use the same compact count in Tree mode.
                val renderer = toolWindowPanel.fileTree.cellRenderer
                val directoryCell = renderer.getTreeCellRendererComponent(
                    toolWindowPanel.fileTree, webDirNode, false, true, false, 0, false
                ) as SimpleColoredComponent
                assertTrue(directoryCell.getCharSequence(false).contains("○  0/1"))
                val fileCell = renderer.getTreeCellRendererComponent(
                    toolWindowPanel.fileTree,
                    webDirNode.getChildAt(0),
                    true,
                    false,
                    true,
                    1,
                    true
                ) as SimpleColoredComponent
                assertTrue(fileCell.getCharSequence(false).contains("○  0/1"))

                // Collapse & expand all directories
                val webDirPath = TreePath(webDirNode.path)
                assertTrue(toolWindowPanel.fileTree.isExpanded(webDirPath))
                toolWindowPanel.collapseAllTreeDirectories()
                assertFalse(toolWindowPanel.fileTree.isExpanded(webDirPath))
                editorManager.openFile(cleanVf, true)
                assertFalse(updateToolbarAction(locateAction).presentation.isEnabled)
                val webFile = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(File(web, ".gitignore"))!!
                editorManager.openFile(webFile, true)
                val treeLocateEvent = updateToolbarAction(locateAction)
                assertTrue(treeLocateEvent.presentation.isEnabled)
                locateAction.actionPerformed(treeLocateEvent)
                assertEquals(webDirPath.pathByAddingChild(webDirNode.getChildAt(0)), toolWindowPanel.fileTree.selectionPath)
                assertTrue(toolWindowPanel.fileTree.isExpanded(webDirPath))
                toolWindowPanel.collapseAllTreeDirectories()
                toolWindowPanel.expandAllTreeDirectories()
                assertTrue(toolWindowPanel.fileTree.isExpanded(webDirPath))

                // Selecting a directory resolves all descendant snapshots and transfers selection back to List mode
                toolWindowPanel.fileTree.selectionPath = webDirPath
                assertEquals(listOf("web/.gitignore"), toolWindowPanel.getSelectedSnapshots().map { it.relativePath })

                toolWindowPanel.switchViewMode(FileListViewMode.LIST)
                assertEquals(FileListViewMode.LIST, toolWindowPanel.currentViewMode)
                assertTrue(reviewLabel.isVisible)
                assertEquals(summaryText, reviewLabel.text)
                assertEquals(FileListViewMode.LIST, EzCrPreferences.getInstance().currentState.fileListViewMode)
                assertEquals(listOf("web/.gitignore"), toolWindowPanel.getSelectedSnapshots().map { it.relativePath })
            } finally {
                EzCrPreferences.getInstance().setHighlightingEnabled(originalPreferences.highlightingEnabled)
                EzCrPreferences.getInstance().setFileListViewMode(FileListViewMode.LIST)
                Disposer.dispose(toolWindowPanel)
            }

            EzCrPreferences.getInstance().updateSettings { it.includeUntrackedFiles = true }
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

            editor.caretModel.moveToOffset(0)
            coordinator.openSnapshotAndJumpToUnreviewed(snap0)
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertEquals(snap0.unreviewedAnchorLines().first(), editor.caretModel.logicalPosition.line)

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
            assertTrue(bgRgbs.contains(EzCrColors.reviewedLineBackground().rgb))
            assertTrue(bgRgbs.contains(EzCrColors.unreviewedLineBackground().rgb))

            val coverage = EzCrCoverageService.getInstance(project)
            coverage.setMode(EzCrDisplayMode.COVERAGE)
            assertFalse(editor.markupModel.allHighlighters.any {
                it.errorStripeTooltip == EzCrBundle.msg("state.unreviewed") ||
                    it.getTextAttributes(editor.colorsScheme)?.backgroundColor?.rgb in bgRgbs
            })
            assertEquals(snap1.lineStates, coordinator.getSnapshotForVirtualFile(orderVf)!!.lineStates)
            coverage.setMode(EzCrDisplayMode.REVIEW)
            assertTrue(editor.markupModel.allHighlighters.any {
                it.getTextAttributes(editor.colorsScheme)?.backgroundColor == EzCrColors.reviewedLineBackground()
            })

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

            // Two branches with identical commits, paths and target refs must still have separate marks.
            val settings = EzCrSettingsService.getInstance(project)
            val original = ReviewProjectUi.active(project, gitRepo)!!
            assertEquals(EzCrBundle.msg("projects.default"), original.displayName())
            assertTrue(coordinator.getLatestSummary().projectLabel.contains("feat/vip-discount"))
            fun checkout(vararg args: String) {
                runGit(repoDir, "checkout", *args)
                ApplicationManager.getApplication().executeOnPooledThread { gitRepo.update() }.get()
            }
            fun awaitProject(label: String?) {
                PlatformTestUtil.waitWithEventsDispatching("Project did not follow checkout: $label", {
                    val current = coordinator.getLatestSummary()
                    coordinator.isComparisonCurrent() && if (label == null) !current.hasActiveBaseline
                    else current.hasActiveBaseline && current.projectLabel.contains(label)
                }, 30)
            }
            fun assertEditorLineColor(line: Int, expectedRgb: Int?) {
                val offset = editor.document.getLineStartOffset(line)
                val reviewColors = setOf(EzCrColors.reviewedLineBackground().rgb, EzCrColors.unreviewedLineBackground().rgb)
                PlatformTestUtil.waitWithEventsDispatching("Unexpected review highlighting on line $line", {
                    val actual = editor.markupModel.allHighlighters.filter { offset in it.startOffset until it.endOffset }
                        .mapNotNull { it.getTextAttributes(editor.colorsScheme)?.backgroundColor?.rgb }
                        .filter { it in reviewColors }.toSet()
                    actual == setOfNotNull(expectedRgb)
                }, 10)
            }
            checkout("-b", "feat/payments")
            awaitProject(null)
            assertNull(coordinator.getSnapshotForVirtualFile(orderVf))
            assertEditorLineColor(2, null)
            val oldInput = TestDialogManager.setTestInputDialog { null }
            try {
                ActionUtil.performActionDumbAwareWithCallbacks(setBaselineAction, actionEvent)
                assertNull(settings.projectFor(repoVf.path, "feat/payments"))
                TestDialogManager.setTestInputDialog { "  支付改造  " }
                ActionUtil.performActionDumbAwareWithCallbacks(setBaselineAction, actionEvent)
            } finally {
                TestDialogManager.setTestInputDialog(oldInput)
            }
            awaitProject("支付改造")
            val savedProject = settings.projectFor(repoVf.path, "feat/payments")!!
            assertEquals("支付改造", savedProject.name)
            assertTrue(settings.renameProject(savedProject, "支付改造 v2"))
            assertTrue("Renaming must keep the published comparison", coordinator.isComparisonCurrent())
            awaitProject("支付改造 v2")
            assertEquals(LineDiffState.CHANGED_UNREVIEWED, coordinator.getSnapshotForVirtualFile(orderVf)!!.stateForLine(2))
            assertEditorLineColor(2, EzCrColors.unreviewedLineBackground().rgb)
            coordinator.setSnapshotsReviewed(listOf(snap2), true)
            coordinator.setLinesReviewed(orderVf, setOf(3), true)
            coordinator.refreshSynchronouslyForTest()
            val payments = coordinator.getSnapshotForVirtualFile(orderVf)!!
            assertEquals(LineDiffState.CHANGED_UNREVIEWED, payments.stateForLine(2))
            assertEquals(LineDiffState.CHANGED_REVIEWED, payments.stateForLine(3))

            // An ordinary action cannot rebind a saved project, even if invoked from an old menu.
            val bound = ReviewProjectUi.active(project, gitRepo)!!
            assertFalse(ReviewProjectUi.createProject(project, gitRepo, bound.localBranch, ReviewBaseline(original.localBranch)))
            ActionUtil.performDumbAwareUpdate(setBaselineAction, actionEvent, false)
            assertFalse(actionEvent.presentation.isEnabled)
            // Selecting the active ref must not reset marks, even if triggered from a stale menu.
            ActionUtil.performActionDumbAwareWithCallbacks(setBaselineAction, actionEvent)
            assertEquals(bound, ReviewProjectUi.active(project, gitRepo))
            assertEquals(LineDiffState.CHANGED_REVIEWED, coordinator.getSnapshotForVirtualFile(orderVf)!!.stateForLine(3))

            checkout("--detach", "HEAD")
            awaitProject(null)
            assertNull(coordinator.getSnapshotForVirtualFile(orderVf))
            checkout(original.localBranch)
            awaitProject(EzCrBundle.msg("projects.default"))
            val restored = coordinator.getSnapshotForVirtualFile(orderVf)!!
            assertEquals(LineDiffState.CHANGED_REVIEWED, restored.stateForLine(2))
            assertEquals(LineDiffState.CHANGED_UNREVIEWED, restored.stateForLine(3))

            checkout("feat/payments")
            awaitProject("支付改造")
            assertEquals(LineDiffState.CHANGED_REVIEWED, coordinator.getSnapshotForVirtualFile(orderVf)!!.stateForLine(3))
            assertEditorLineColor(2, EzCrColors.unreviewedLineBackground().rgb)
            assertEditorLineColor(3, EzCrColors.reviewedLineBackground().rgb)
            checkout(original.localBranch)
            awaitProject(EzCrBundle.msg("projects.default"))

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

            EzCrPreferences.getInstance().updateSettings { it.includeUntrackedFiles = false }
            ApplicationManager.getApplication().executeOnPooledThread {
                coordinator.refreshSynchronouslyForTest()
            }.get()
            assertEquals(trackedChanges, coordinator.getLatestSummary().files.map { it.relativePath }.toSet())

            // Advance the selected branch without changing the feature branch or its working tree.
            val featureTree = runGit(repoDir, "rev-parse", "HEAD^{tree}").trim()
            val releaseTipSha = runGit(repoDir, "commit-tree", featureTree, "-p", releaseBaseSha, "-m", "Advance release-v2").trim()
            runGit(repoDir, "update-ref", "refs/remotes/origin/release-v2", releaseTipSha)
            ApplicationManager.getApplication().executeOnPooledThread { gitRepo.update() }.get()
            PlatformTestUtil.waitWithEventsDispatching("Branch baseline did not follow its new tip", {
                coordinator.getLatestSummary().baseCommitShort == releaseTipSha.take(7)
            }, 30)
            assertEquals(releaseTipSha.take(7), coordinator.getLatestSummary().baseCommitShort)
            assertEquals(trackedChanges, coordinator.getLatestSummary().files.map { it.relativePath }.toSet())
            val updatedOrder = coordinator.getSnapshotForVirtualFile(orderVf)!!
            assertEquals(LineDiffState.BASELINE, updatedOrder.stateForLine(2))
            assertEquals(LineDiffState.CHANGED_UNREVIEWED, updatedOrder.stateForLine(3))
            assertEquals(LineDiffState.CHANGED_UNREVIEWED, updatedOrder.stateForLine(4))

            // Select an inactive project without checking it out. Cancel, then delete all of its baselines.
            val panel = EzCrToolWindowPanel(project)
            val progress = EzCrReviewStateService.getInstance(project)
            val other = settings.projectFor(repoVf.path, "feat/payments")!!
            val currentScope = progress.buildScopeId(other.repoRoot, other.localBranch, other.baseline.scopeKey())
            val keysBefore = progress.getState().scopes.keys.toSet()
            assertTrue(currentScope in keysBefore)
            val dialog = TestDialogManager.setTestDialog { 1 }
            try {
                val select = panel.projectMenu()
                    .getChildren(null).single { it.templatePresentation.text == other.displayName() }
                ActionUtil.performActionDumbAwareWithCallbacks(select, actionEvent)
                assertEquals("${other.displayName()} ▾", panel.projectButton.text)
                assertEquals(other.branchPair(), panel.branchPairLabel.text)
                assertEquals(0, panel.fileList.model.size)
                assertEquals(original.localBranch, gitRepo.currentBranchName)
                coverage.setMode(EzCrDisplayMode.COVERAGE)
                try {
                    val debug = UIUtil.findComponentsOfType(panel, javax.swing.JButton::class.java)
                        .single { it.text == EzCrBundle.msg("coverage.debug") }
                    assertFalse("Debug must not start for a different checkout", debug.isEnabled)
                    assertTrue(UIUtil.findComponentsOfType(panel, JLabel::class.java).any {
                        it.text == EzCrBundle.msg("projects.checkoutHint", other.localBranch) && it.isVisible
                    })
                } finally {
                    coverage.setMode(EzCrDisplayMode.REVIEW)
                }
                val delete = panel.projectMenu()
                    .getChildren(null).single { it.templatePresentation.text == EzCrBundle.msg("projects.delete") }
                ActionUtil.performActionDumbAwareWithCallbacks(delete, actionEvent)
                assertEquals(keysBefore, progress.getState().scopes.keys)
                TestDialogManager.setTestDialog { message ->
                    assertTrue(message.contains(other.displayName()))
                    assertTrue(message.contains(other.repoRoot))
                    0
                }
                ActionUtil.performActionDumbAwareWithCallbacks(delete, actionEvent)
                coordinator.refreshSynchronouslyForTest()
                assertNull(settings.projectFor(other.repoRoot, other.localBranch))
                assertEquals(keysBefore - currentScope, progress.getState().scopes.keys)
                checkout(other.localBranch)
                assertTrue(settings.createProject(other.repoRoot, other.localBranch, other.baseline, other.name))
                awaitProject(other.name)
                assertEquals(LineDiffState.CHANGED_UNREVIEWED, coordinator.getSnapshotForVirtualFile(orderVf)!!.stateForLine(3))
                val clean = coordinator.getSnapshotForVirtualFile(orderVf)!!
                ActionUtil.performActionDumbAwareWithCallbacks(delete, actionEvent)
                coordinator.refreshSynchronouslyForTest()
                assertNotNull(settings.projectFor(other.repoRoot, other.localBranch))

                // A queued mark is purged with the active project. Old popups cannot mark its replacement.
                coordinator.setSnapshotsReviewed(listOf(clean), true)
                val recreated = settings.projectFor(other.repoRoot, other.localBranch)!!
                coordinator.deleteProject(recreated) {}
                coordinator.refreshSynchronouslyForTest()
                assertNull(settings.projectFor(other.repoRoot, other.localBranch))
                assertNull(coordinator.getSnapshotForVirtualFile(orderVf))
                assertFalse(currentScope in progress.getState().scopes)
                assertTrue(settings.createProject(other.repoRoot, other.localBranch, other.baseline, other.name))
                awaitProject(other.name)
                coordinator.setSnapshotsReviewed(listOf(clean), true)
                coordinator.setHunkReviewed(orderVf, clean, clean.hunks.first(), true)
                coordinator.refreshSynchronouslyForTest()
                assertFalse(currentScope in progress.getState().scopes)
                checkout(original.localBranch)
                awaitProject(EzCrBundle.msg("projects.default"))
            } finally {
                TestDialogManager.setTestDialog(dialog)
                Disposer.dispose(panel)
            }

            // 10. Verify 100% Git status isolation
            val gitStatusAfter = runGit(repoDir, "status", "--porcelain=v1")
            assertEquals(gitStatusBefore, gitStatusAfter)
        } finally {
            EzCrPreferences.getInstance().loadState(originalPreferences)
            EzCrSettingsService.getInstance(project).loadState(EzCrSettingsService.StateBean())
            EzCrReviewStateService.getInstance(project).loadState(EzCrReviewStateService.RootState())
            FileEditorManager.getInstance(project).allEditors.forEach { ed ->
                ed.file?.let { FileEditorManager.getInstance(project).closeFile(it) }
            }
            ProjectLevelVcsManager.getInstance(project).directoryMappings = emptyList()
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            FileUtil.delete(repoDir)
        }
    }

    fun testGitLogPinsUnlabelledCommitInSingleBranchRepository() {
        val dir = Files.createTempDirectory("ezcr-pinned-commit").toFile()
        val vcs = ProjectLevelVcsManager.getInstance(project)
        val settings = EzCrSettingsService.getInstance(project)
        try {
            runGit(dir, "init", "-b", "main")
            val file = File(dir, "example.txt")
            fun commit(text: String) {
                file.writeText(text + "\n")
                runGit(dir, "add", file.name)
                runGit(dir, "-c", "user.name=Test", "-c", "user.email=test@example.org", "commit", "-m", text)
            }
            commit("first")
            val original = runGit(dir, "rev-parse", "HEAD").trim()
            commit("second")
            val root = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(dir)!!
            root.refresh(false, true)
            vcs.directoryMappings = listOf(VcsDirectoryMapping(root.path, GitVcs.NAME))
            val repo = ApplicationManager.getApplication().executeOnPooledThread<git4idea.repo.GitRepository> {
                GitRepositoryManager.getInstance(project).getRepositoryForRoot(root)!!.also { it.update() }
            }.get()
            val service = EzCrProjectService.getInstance(project)
            service.initializeIfNeeded()
            assertEquals(ReviewBaseline.commit(original), ReviewProjectUi.resolveCommitInput(project, repo, original.take(10)))
            val git = EzCrGitService.getInstance(project)
            val tree = runGit(dir, "rev-parse", "HEAD^{tree}").trim()
            ApplicationManager.getApplication().executeOnPooledThread {
                assertNull(git.resolveCommit(root, tree))
                assertNull(git.resolveCommit(root, "HEAD"))
                assertNull(git.resolveBaseline(repo, ReviewBaseline.commit("0".repeat(40))))
            }.get()

            val selection = object : VcsLogCommitSelection {
                override val commits = listOf(CommitId(HashImpl.build(original), root))
                override val rows = intArrayOf(0)
                override val ids = listOf(0)
                override val cachedMetadata = emptyList<VcsCommitMetadata>()
                override val cachedFullDetails = emptyList<VcsFullCommitDetails>()
                override fun requestFullDetails(consumer: Consumer<in List<VcsFullCommitDetails>>) = error("Unexpected details request")
            }
            val context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project)
                .add(VcsLogDataKeys.VCS_LOG_COMMIT_SELECTION, selection).build()
            val group = ActionManager.getInstance().getAction("EzCR.Git.LogContextMenuGroup") as ActionGroup
            val event = AnActionEvent.createEvent(group, context, null, ActionPlaces.VCS_LOG_BRANCHES_PLACE,
                com.intellij.openapi.actionSystem.ActionUiKind.NONE, null)
            val action = group.getChildren(event).single { it !is Separator }
            ActionUtil.performActionDumbAwareWithCallbacks(action, event)
            assertEquals(ReviewBaseline.commit(original), settings.projectFor(root.path, "main")!!.baseline)
            service.refreshSynchronouslyForTest()
            assertEquals(listOf("second"), service.getLatestSummary().files.single().hunks.single().currentLines)

            commit("third")
            root.refresh(false, true)
            ApplicationManager.getApplication().executeOnPooledThread { repo.update() }.get()
            PlatformTestUtil.waitWithEventsDispatching("Pinned comparison did not pick up the new working tree", {
                val snapshot = service.getLatestSummary().files.singleOrNull()
                snapshot?.baseRevision == original && snapshot.hunks.singleOrNull()?.currentLines == listOf("third")
            }, 30)
            assertEquals(original.take(7), service.getLatestSummary().baseCommitShort)

            vcs.directoryMappings = emptyList()
            PlatformTestUtil.waitWithEventsDispatching("Removing the Git mapping must clear the comparison", {
                service.isComparisonCurrent() && !service.getLatestSummary().hasGitRepo
            }, 10)
            assertTrue(service.getLatestSummary().files.isEmpty())
        } finally {
            settings.loadState(EzCrSettingsService.StateBean())
            EzCrReviewStateService.getInstance(project).loadState(EzCrReviewStateService.RootState())
            vcs.directoryMappings = emptyList()
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            FileUtil.delete(dir)
        }
    }

    fun testFileListKeepsProgressVisibleBesideLongPaths() {
        val panel = EzCrToolWindowPanel(project)
        try {
            val path = "src/main/services/CheckoutConfigurationValidatorWithAVeryLongName.java"
            val original = "src/OldValidator.java"
            val snapshot = LineReviewDiffEngine.buildSnapshot(
                repoRootPath = "/repo", relativePath = path, oldRelativePath = original,
                changeType = FileChangeType.RENAMED, baseline = ReviewBaseline("main"), baseRevision = "a1",
                baseText = "old", currentText = "new", reviewedLineKeys = emptySet(), reviewedDeletionKeys = emptySet()
            )
            val list = panel.fileList
            assertTrue(list.scrollableTracksViewportWidth)
            for (width in listOf(320, 620)) {
                for (selected in listOf(false, true)) {
                    val row = list.cellRenderer.getListCellRendererComponent(list, snapshot, 0, selected, false) as JPanel
                    row.setSize(JBUI.scale(width), row.preferredSize.height)
                    layoutChildren(row)
                    val labels = UIUtil.findComponentsOfType(row, JLabel::class.java)
                    val name = labels.single { it.text == path.substringAfterLast('/') }
                    val count = labels.single { it.text == "○  0/1" }
                    val diff = labels.single { it.text == "+1  −1" }
                    val progressBounds = SwingUtilities.convertRectangle(count.parent, count.bounds, row)
                    val nameBounds = SwingUtilities.convertRectangle(name.parent, name.bounds, row)
                    assertTrue(nameBounds.width > 0 && nameBounds.maxX < progressBounds.x)
                    assertTrue(progressBounds.maxX <= row.width && count.width >= count.preferredSize.width)
                    assertEquals(count.width, diff.width)
                    if (selected) assertEquals(name.foreground, count.foreground)
                    assertTrue(row.toolTipText.contains(path) && row.toolTipText.contains(original))
                    assertTrue(row.accessibleContext.accessibleName.contains(EzCrBundle.msg("tw.file.progress", 0, 1)))
                }
            }
        } finally {
            Disposer.dispose(panel)
        }
    }

    fun testGutterPreviewShowsNumberedBaselineTextAndBoundsLargeChanges() {
        fun preview(vararg deletedLines: String): EzCrHunkPopup.BaselinePreview {
            val base = (listOf("keep") + deletedLines).joinToString("\n")
            return EzCrHunkPopup.baselinePreview(LineReviewDiffEngine.computeHunks(base, "keep").single())
        }
        val short = preview("one", "two")
        assertEquals("2 | one\n3 | two", short.text)
        assertFalse(short.truncated)

        val many = preview(*Array(1000) { "old-$it" })
        assertTrue(many.truncated)
        assertEquals(80, many.text.lines().size)
        assertTrue(many.text.endsWith("81 | old-79"))
        val long = preview("x".repeat(499) + "😀" + "y".repeat(1000), "next")
        assertTrue(long.truncated)
        assertEquals("2 | " + "x".repeat(499) + "…\n3 | next", long.text)
    }

    fun testMultiCaretReviewAndDeletedFileFollowTheSelectedBaseline() {
        val dir = Files.createTempDirectory("ezcr-deletion-review").toFile()
        val vcs = ProjectLevelVcsManager.getInstance(project)
        val settings = EzCrSettingsService.getInstance(project)
        val editors = FileEditorManager.getInstance(project)
        var opened: VirtualFile? = null
        try {
            runGit(dir, "init", "-b", "main")
            fun commit(message: String) = runGit(dir, "-c", "user.name=Test", "-c", "user.email=test@example.org", "commit", "-am", message)
            val file = File(dir, "selection.txt")
            file.writeText("old top\none\ntwo\nremoved\nthree\nfour\nold bottom\n")
            val deleted = File(dir, "deleted.txt").apply { writeText("original\n") }
            runGit(dir, "add", ".")
            commit("Original")
            runGit(dir, "branch", "baseline")
            deleted.appendText("additional baseline content\n")
            commit("Updated deletion")
            runGit(dir, "checkout", "-b", "review", "baseline")
            file.writeText("new top\none\ntwo\nthree\nfour\nnew bottom\n")
            assertTrue(deleted.delete())

            val root = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(dir)!!
            root.refresh(false, true)
            vcs.directoryMappings = listOf(VcsDirectoryMapping(root.path, GitVcs.NAME))
            val repo = ApplicationManager.getApplication().executeOnPooledThread<git4idea.repo.GitRepository> {
                GitRepositoryManager.getInstance(project).getRepositoryForRoot(root)!!.also { it.update() }
            }.get()
            val vf = root.findChild(file.name)!!
            opened = vf
            val editor = (editors.openFile(vf, false).first() as TextEditor).editor
            val service = EzCrProjectService.getInstance(project)
            service.initializeIfNeeded()
            assertTrue(settings.createProject(root.path, "review", ReviewBaseline("refs/heads/baseline")))
            service.refreshSynchronouslyForTest()
            fun snapshot() = service.getSnapshotForVirtualFile(vf)!!
            fun deletedSnapshot() = service.getLatestSummary().files.single { it.relativePath == deleted.name }
            val context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project)
                .add(CommonDataKeys.EDITOR, editor).build()
            fun actionEvent(id: String): AnActionEvent {
                val action = ActionManager.getInstance().getAction(id)
                return AnActionEvent.createEvent(action, context, null, ActionPlaces.EDITOR_POPUP, ActionUiKind.NONE, null)
                    .also { ActionUtil.performDumbAwareUpdate(action, it, false) }
            }
            fun placeCarets(first: Int, second: Int) {
                editor.caretModel.removeSecondaryCarets()
                editor.caretModel.moveToLogicalPosition(LogicalPosition(first, 0))
                assertNotNull(editor.caretModel.addCaret(editor.logicalToVisualPosition(LogicalPosition(second, 0))))
            }

            placeCarets(1, 4)
            for (id in listOf("EzCR.MarkLinesReviewed", "EzCR.ReleaseLinesReview", "EzCR.ToggleLinesReview")) {
                assertFalse(actionEvent(id).presentation.isEnabled)
            }
            placeCarets(0, 5)
            val mark = ActionManager.getInstance().getAction("EzCR.MarkLinesReviewed")
            val event = actionEvent("EzCR.MarkLinesReviewed")
            assertTrue(event.presentation.isEnabled)
            mark.actionPerformed(event)
            service.refreshSynchronouslyForTest(vf)
            assertEquals(2, snapshot().reviewedUnits)
            assertEquals(listOf(false), snapshot().deletedHunkReviewed.values.toList())

            val selection = EditorSelectionHelper.getSelectedLines(editor)
            service.toggleLinesReviewed(vf, selection)
            service.refreshSynchronouslyForTest(vf)
            assertEquals(0, snapshot().reviewedUnits)
            service.setLinesReviewed(vf, setOf(2), reviewed = true)
            service.refreshSynchronouslyForTest(vf)
            service.setLinesReviewed(vf, selection, reviewed = false)
            service.refreshSynchronouslyForTest(vf)
            assertEquals(listOf(true), snapshot().deletedHunkReviewed.values.toList())

            service.setSnapshotsReviewed(listOf(deletedSnapshot()), reviewed = true)
            service.refreshSynchronouslyForTest()
            assertTrue(deletedSnapshot().isFullyReviewed)
            runGit(dir, "branch", "-f", "baseline", "main")
            ApplicationManager.getApplication().executeOnPooledThread { repo.update() }.get()
            service.refreshSynchronouslyForTest()
            assertEquals(2, deletedSnapshot().deletedLinesCount)
            assertFalse(deletedSnapshot().isFullyReviewed)
        } finally {
            opened?.let(editors::closeFile)
            settings.loadState(EzCrSettingsService.StateBean())
            EzCrReviewStateService.getInstance(project).loadState(EzCrReviewStateService.RootState())
            vcs.directoryMappings = emptyList()
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            FileUtil.delete(dir)
        }
    }

    fun testEditsAndSavesKeepUnchangedReviewHighlighters() {
        val dir = Files.createTempDirectory("ezcr-stable-highlights").toFile()
        val vcs = ProjectLevelVcsManager.getInstance(project)
        val settings = EzCrSettingsService.getInstance(project)
        val editorManager = FileEditorManager.getInstance(project)
        val openedFiles = mutableListOf<VirtualFile>()
        try {
            runGit(dir, "init", "-b", "main")
            val first = File(dir, "first.txt").apply { writeText("original\nkeep\nlast\n") }
            val second = File(dir, "second.txt").apply { writeText("original\n") }
            runGit(dir, "add", first.name, second.name)
            runGit(dir, "-c", "user.name=Test", "-c", "user.email=test@example.org", "commit", "-m", "Baseline")
            val baseline = runGit(dir, "rev-parse", "HEAD").trim()
            first.writeText("changed\nkeep\nlast\n")

            val root = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(dir)!!
            root.refresh(false, true)
            vcs.directoryMappings = listOf(VcsDirectoryMapping(root.path, GitVcs.NAME))
            ApplicationManager.getApplication().executeOnPooledThread {
                GitRepositoryManager.getInstance(project).getRepositoryForRoot(root)!!.update()
            }.get()
            val service = EzCrProjectService.getInstance(project)
            service.initializeIfNeeded()
            assertTrue(settings.createProject(root.path, "main", ReviewBaseline.commit(baseline)))
            fun openFile(name: String): Editor {
                val file = root.findChild(name)!!
                openedFiles.add(file)
                return (editorManager.openFile(file, false).first() as TextEditor).editor
            }
            val editor = openFile(first.name)
            val otherEditor = openFile(second.name)
            PlatformTestUtil.waitWithEventsDispatching("Expected the initial Review background", {
                editor.markupModel.allHighlighters.any { it.lineMarkerRenderer != null }
            }, 10)

            val background = EzCrColors.unreviewedLineBackground()
            val original = editor.markupModel.allHighlighters.single {
                it.getTextAttributes(editor.colorsScheme)?.backgroundColor == background
            }
            val originalGutter = original.lineMarkerRenderer
            assertNotNull(originalGutter)

            project.messageBus.syncPublisher(VcsRepositoryManager.VCS_REPOSITORY_MAPPING_UPDATED).mappingChanged()
            assertTrue("An unchanged repository mapping invalidated the comparison", service.isComparisonCurrent())
            assertNotNull(service.getSnapshotForVirtualFile(openedFiles.first()))
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertTrue("An unchanged repository mapping disposed the highlight", original.isValid)

            service.refreshSynchronouslyForTest()
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertTrue("A full comparison disposed the unchanged background", original.isValid)

            WriteCommandAction.runWriteCommandAction(project) {
                val doc = editor.document
                doc.replaceString(doc.getLineStartOffset(2), doc.getLineEndOffset(2), "updated last")
                otherEditor.document.insertString(0, "updated ")
            }
            PlatformTestUtil.waitWithEventsDispatching("Both edited files must receive their own Review markers", {
                editor.markupModel.allHighlighters.any {
                    it.startOffset == editor.document.getLineStartOffset(2) && it.lineMarkerRenderer != null
                } && otherEditor.markupModel.allHighlighters.any { it.lineMarkerRenderer != null }
            }, 10)
            assertTrue("Editing another line disposed the unchanged background", original.isValid)
            assertSame(originalGutter, original.lineMarkerRenderer)

            val progress = mutableListOf<BaselineRefreshProgress>()
            project.messageBus.connect(testRootDisposable).subscribe(EzCrRefreshListener.TOPIC, EzCrRefreshListener {
                if (it != null) progress.add(it)
            })
            val documents = FileDocumentManager.getInstance()
            documents.saveDocument(editor.document)
            documents.saveDocument(otherEditor.document)
            PlatformTestUtil.waitForAlarm(550)
            service.refreshSynchronouslyForTest(openedFiles.first())
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertEquals("changed\nkeep\nupdated last\n", first.readText())
            assertTrue("An editor save triggered a full repository comparison", progress.isEmpty())
            assertTrue("Saving disposed the unchanged background", original.isValid)
        } finally {
            val documents = FileDocumentManager.getInstance()
            openedFiles.forEach { file ->
                documents.getCachedDocument(file)?.let(documents::reloadFromDisk)
                editorManager.closeFile(file)
            }
            settings.loadState(EzCrSettingsService.StateBean())
            EzCrReviewStateService.getInstance(project).loadState(EzCrReviewStateService.RootState())
            vcs.directoryMappings = emptyList()
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            FileUtil.delete(dir)
        }
    }

    private fun layoutChildren(container: Container) {
        container.doLayout()
        container.components.filterIsInstance<Container>().filter { it.isVisible }.forEach(::layoutChildren)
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
