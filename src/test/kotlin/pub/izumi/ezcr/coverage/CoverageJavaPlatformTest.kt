package pub.izumi.ezcr.coverage

import com.intellij.execution.RunConfigurationExtension
import com.intellij.execution.ExecutionManager
import com.intellij.execution.ExecutionListener
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.ui.RunContentManager
import com.intellij.execution.RunManager
import com.intellij.execution.application.ApplicationConfigurationType
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vcs.VcsDirectoryMapping
import com.intellij.testFramework.IndexingTestUtil
import git4idea.GitVcs
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.model.ReviewBaseline
import pub.izumi.ezcr.model.LineDiffState
import pub.izumi.ezcr.service.EzCrProjectService
import pub.izumi.ezcr.state.EzCrSettingsService
import pub.izumi.ezcr.ui.toolwindow.EzCrToolWindowPanel
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.roots.CompilerModuleExtension
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.xdebugger.XDebuggerManager
import com.intellij.openapi.application.ApplicationManager
import java.util.concurrent.TimeUnit
import com.intellij.execution.application.ApplicationConfiguration
import com.intellij.execution.configurations.JavaParameters
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.components.JBList
import com.intellij.util.ui.UIUtil
import pub.izumi.ezcr.ui.toolwindow.EzCrCoveragePanel
import java.nio.file.Files
import java.nio.file.Path

class CoverageJavaPlatformTest : BasePlatformTestCase() {
    @Suppress("DEPRECATION")
    fun testOptionalJavaExtensionOnlyInstrumentsEzCrDebug() {
        assertNotNull(CoverageLauncher.getInstance(project))
        val extension = RunConfigurationExtension.EP_NAME.extensionList.single {
            it.javaClass.name == "pub.izumi.ezcr.coverage.java.EzCrJavaRunExtension"
        }
        val config = ApplicationConfiguration("Fixture", project)
        val java = JavaParameters().apply { classPath.add(System.getProperty("java.io.tmpdir")) }
        val debug = DefaultDebugExecutor.getDebugExecutorInstance()
        assertFalse(extension.isApplicableFor(config))
        extension.updateJavaParameters(config, java, null, debug)
        assertTrue(java.vmParametersList.list.isEmpty())

    }
    fun testDebugAccumulatesWhileReviewIsVisibleAndAcrossRealLaunches() {
        val root = Files.createTempDirectory("ezcr coverage 目录 ")
        val src = Files.createDirectories(root.resolve("java sources"))
        val out = Files.createDirectories(root.resolve("compiled classes"))
        val file = src.resolve("FixtureServer.java")
        val modified = """
            import com.sun.net.httpserver.HttpServer;
            import java.net.InetSocketAddress;
            public class FixtureServer {
                public static void main(String[] args) throws Exception {
                    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                    server.createContext("/", request -> {
                        request.sendResponseHeaders(status(request.getRequestURI().getPath()), -1);
                        request.close();
                    });
                    server.start();
                    var endpoint = java.nio.file.Path.of(args[0]);
                    var pending = endpoint.resolveSibling("port.pending");
                    java.nio.file.Files.writeString(pending, "" + server.getAddress().getPort());
                    java.nio.file.Files.move(pending, endpoint, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                }
                static int status(String path) {
                    if (path.equals("/hit")) {
                        return 204;
                    }
                    return 202;
                }
            }
        """.trimIndent() + "\n"
        fun git(vararg args: String): String {
            val process = ProcessBuilder(listOf("git", "-C", root.toString()) + args).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            assertEquals(output, 0, process.waitFor())
            return output.trim()
        }
        git("init", "-b", "coverage-fixture")
        Files.writeString(file, modified.replace("return 204;", "return 200;").replace("return 202;", "return 201;"))
        git("add", "--", "java sources/FixtureServer.java")
        git("-c", "user.name=Fixture", "-c", "user.email=fixture@ezcr.test", "commit", "-m", "Baseline")
        val baseline = git("rev-parse", "HEAD")
        Files.writeString(file, modified)
        val hitLine = modified.lines().indexOfFirst { "return 204;" in it }
        val missedLine = modified.lines().indexOfFirst { "return 202;" in it }
        val jdk = Path.of(System.getProperty("ezcr.fixture.jdk"))
        val suffix = if (System.getProperty("os.name").startsWith("Windows")) ".exe" else ""
        val compiler = ProcessBuilder(jdk.resolve("bin/javac$suffix").toString(), "-g", "-d", out.toString(), file.toString())
            .redirectErrorStream(true).start()
        val compileMessage = compiler.inputStream.bufferedReader().use { it.readText() }
        assertTrue(compiler.waitFor(20, TimeUnit.SECONDS))
        assertEquals(compileMessage, 0, compiler.exitValue())

        val directory = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root)!!
        directory.refresh(false, true)
        val sourceRoot = directory.findChild(src.fileName.toString())!!
        val outputRoot = directory.findChild(out.fileName.toString())!!
        val sdk = JavaSdk.getInstance().createJdk("EzCR Fixture 21", jdk.toString(), false)
        val runManager = RunManager.getInstance(project)
        val original = runManager.selectedConfiguration
        val coverage = EzCrCoverageService.getInstance(project)
        val reviewService = EzCrProjectService.getInstance(project)
        val sourceFile = sourceRoot.findChild("FixtureServer.java")!!
        val vcs = ProjectLevelVcsManager.getInstance(project)
        val previousMappings = vcs.directoryMappings
        val coveragePhases = mutableListOf<CoveragePhase>()
        val sessionOutput = java.util.concurrent.CopyOnWriteArrayList<String>()
        project.messageBus.connect(testRootDisposable).subscribe(CoverageListener.TOPIC, CoverageListener {
            coveragePhases += coverage.phase
        })
        val handlers = java.util.concurrent.CopyOnWriteArrayList<ProcessHandler>()
        project.messageBus.connect(testRootDisposable).subscribe(ExecutionManager.EXECUTION_TOPIC, object : ExecutionListener {
            override fun processStarted(executorId: String, env: ExecutionEnvironment, handler: ProcessHandler) {
                handlers.add(handler)
                handler.addProcessListener(object : com.intellij.execution.process.ProcessListener {
                    override fun onTextAvailable(event: com.intellij.execution.process.ProcessEvent, outputType: com.intellij.openapi.util.Key<*>) {
                        sessionOutput.add(event.text)
                    }
                })
            }
        })
        val setting = runManager.createConfiguration("EzCR HTTP fixture", ApplicationConfigurationType.getInstance().configurationFactories.single())
        val config = setting.configuration as ApplicationConfiguration
        val endpoint = root.resolve("port.txt")
        val editorFactory = EditorFactory.getInstance()
        val existingEditors = editorFactory.allEditors.toSet()
        try {
            WriteAction.run<RuntimeException> { ProjectJdkTable.getInstance().addJdk(sdk, testRootDisposable) }
            ModuleRootModificationUtil.updateModel(module) { model ->
                model.sdk = sdk
                model.addContentEntry(directory).addSourceFolder(sourceRoot, false)
                model.getModuleExtension(CompilerModuleExtension::class.java).apply {
                    inheritCompilerOutputPath(false)
                    setCompilerOutputPath(outputRoot)
                }
            }
            vcs.directoryMappings = listOf(VcsDirectoryMapping(directory.path, GitVcs.NAME))
            IndexingTestUtil.waitUntilIndexesAreReady(project)
            val settings = EzCrSettingsService.getInstance(project)
            assertTrue(settings.createProject(directory.path, "coverage-fixture", ReviewBaseline.commit(baseline)))
            reviewService.initializeIfNeeded()
            PlatformTestUtil.waitWithEventsDispatching("Fixture Git diff did not become available", {
                reviewService.getSnapshotForVirtualFile(sourceFile)?.lineStates?.keys == setOf(hitLine, missedLine)
            }, 15)
            val fileEditor = FileEditorManager.getInstance(project).openFile(sourceFile, true).first() as TextEditor
            val panel = EzCrToolWindowPanel(project)
            Disposer.register(testRootDisposable, panel)
            val editor = fileEditor.editor

            config.setModule(module)
            config.setMainClassName("FixtureServer")
            config.programParameters = "\"${endpoint}\""
            config.workingDirectory = root.toString()
            config.beforeRunTasks = emptyList()
            runManager.addConfiguration(setting)
            runManager.selectedConfiguration = setting

            val launcher = CoverageLauncher.getInstance(project)!!
            assertTrue(launcher.canLaunch())
            assertTrue("Previous test must release its session", coverage.canLaunch())
            fun buttons(component: java.awt.Component): Sequence<javax.swing.AbstractButton> = when (component) {
                is javax.swing.AbstractButton -> sequenceOf(component)
                is java.awt.Container -> component.components.asSequence().flatMap(::buttons)
                else -> emptySequence()
            }
            fun click(key: String) {
                val button = buttons(panel).single { it.text == EzCrBundle.msg(key) }
                assertTrue("Expected enabled control: $key", button.isEnabled)
                button.doClick(0)
            }
            fun waitLaunched() {
                try {
                    PlatformTestUtil.waitWithEventsDispatching("Coverage Debug did not launch", {
                        coverage.phase == CoveragePhase.ERROR ||
                            (coverage.phase == CoveragePhase.RECORDING && Files.exists(endpoint))
                    }, 20)
                } catch (e: AssertionError) {
                    throw AssertionError("Coverage phases: $coveragePhases; process output: $sessionOutput", e)
                }
                assertEquals("Phases: $coveragePhases; process output: $sessionOutput", CoveragePhase.RECORDING, coverage.phase)
            }
            fun call(path: String): Int {
                val port = Files.readString(endpoint).toInt()
                return ApplicationManager.getApplication().executeOnPooledThread<Int> {
                    val request = java.net.URI("http://127.0.0.1:$port$path").toURL().openConnection() as java.net.HttpURLConnection
                    try {
                        request.connectTimeout = 2500
                        request.readTimeout = 2500
                        request.responseCode
                    } finally { request.disconnect() }
                }.get(8, TimeUnit.SECONDS)
            }
            val entry = settings.projectFor(directory.path, "coverage-fixture")!!
            val scope = CoverageHistory.scopeOf(entry)
            val history = CoverageHistory.getInstance(project)
            click("coverage.mode.traffic")
            val coveragePanel = UIUtil.findComponentsOfType(panel, EzCrCoveragePanel::class.java).single()
            val files = UIUtil.findComponentsOfType(coveragePanel, JBList::class.java).single()
            click("coverage.onlyMissed")
            assertEquals(0, files.model.size)
            assertEquals(EzCrBundle.msg("coverage.empty.unknown"), files.emptyText.text)

            // Ordinary Debug must still run with the user's own agent and release EzCR's session slot.
            val ownAgent = "-javaagent:\"${System.getProperty("ezcr.jacoco.agent")}\"=output=none"
            config.vmParameters = ownAgent
            com.intellij.execution.ProgramRunnerUtil.executeConfiguration(setting, DefaultDebugExecutor.getDebugExecutorInstance())
            PlatformTestUtil.waitWithEventsDispatching("Ordinary Debug with an existing agent did not start", {
                Files.exists(endpoint) && coverage.problemKey == "coverage.error.duplicate"
            }, 20)
            assertEquals(204, call("/hit"))
            assertEquals(ownAgent, config.vmParameters)
            assertFalse(history.hasData(scope))
            assertTrue(coverage.canLaunch())
            handlers.single().destroyProcess()
            PlatformTestUtil.waitWithEventsDispatching("Ordinary Debug did not stop", { handlers.single().isProcessTerminated }, 10)
            Files.delete(endpoint)
            config.vmParameters = null

            click("coverage.debug")
            waitLaunched()
            assertTrue(config.vmParameters.isNullOrEmpty())
            assertSame(setting, runManager.selectedConfiguration)
            click("coverage.mode.review")
            assertEquals(204, call("/hit"))
            PlatformTestUtil.waitWithEventsDispatching("No background coverage while Review is displayed", {
                history.hasData(scope)
            }, 10)
            click("coverage.mode.traffic")
            PlatformTestUtil.waitWithEventsDispatching("First Debug hit never appeared", {
                coverage.reportFor(sourceFile)?.state(hitLine) == CoverageLine.EXECUTED
            }, 12)
            assertEquals(CoverageLine.MISSED, coverage.reportFor(sourceFile)?.state(missedLine))
            assertEquals(1, files.model.size)
            files.selectedIndex = 0
            files.actionMap.get("ezcr.openCoverageFile").actionPerformed(null)
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertEquals(missedLine, editor.caretModel.logicalPosition.line)
            assertTrue(editor.markupModel.allHighlighters.any { it.errorStripeTooltip == EzCrBundle.msg("coverage.missed") })
            assertEquals(LineDiffState.CHANGED_UNREVIEWED, reviewService.getSnapshotForVirtualFile(sourceFile)?.stateForLine(hitLine))
            handlers.filter { !it.isProcessTerminated }.forEach { it.destroyProcess() }
            PlatformTestUtil.waitWithEventsDispatching("First Debug did not stop", {
                coverage.phase == CoveragePhase.STOPPED
            }, 10)
            Files.deleteIfExists(endpoint)
            com.intellij.execution.ProgramRunnerUtil.executeConfiguration(setting, DefaultDebugExecutor.getDebugExecutorInstance())
            waitLaunched()
            assertEquals(202, call("/miss"))
            PlatformTestUtil.waitWithEventsDispatching("Second Debug result never appeared", {
                coverage.reportFor(sourceFile)?.state(missedLine) == CoverageLine.EXECUTED
            }, 12)
            assertEquals(CoverageLine.EXECUTED, coverage.reportFor(sourceFile)?.state(hitLine))
            assertEquals(0, files.model.size)
            assertEquals(EzCrBundle.msg("coverage.empty.executed"), files.emptyText.text)
            coverage.clear(entry)
            PlatformTestUtil.waitWithEventsDispatching("Manual clear did not remove editor results", {
                coverage.reportFor(sourceFile) == null
            }, 8)
            assertTrue(history.isPaused(scope))
            assertFalse(history.hasData(scope))
            assertEquals(204, call("/hit"))
            coverage.refreshNow()
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertFalse(history.hasData(scope))
        } finally {
            coverage.setMode(EzCrDisplayMode.REVIEW)
            val processes = handlers.toList()
            val content = RunContentManager.getInstance(project)
            val sessions = XDebuggerManager.getInstance(project).debugSessions.filter {
                it.runContentDescriptor.processHandler in processes
            }
            val descriptors = (sessions.map { it.runContentDescriptor } +
                content.allDescriptors.filter { it.processHandler in processes }).distinct()
            sessions.forEach { it.stop() }
            processes.forEach { if (!it.isProcessTerminated) it.destroyProcess() }
            PlatformTestUtil.waitWithEventsDispatching("Debug process did not stop", {
                processes.all { it.isProcessTerminated }
            }, 10)
            descriptors.forEach {
                if (!Disposer.isDisposed(it) &&
                    !content.removeRunContent(DefaultDebugExecutor.getDebugExecutorInstance(), it)
                ) Disposer.dispose(it)
            }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            // The headless fixture does not mount a Debug tool window to own orphan console editors.
            editorFactory.allEditors.filter { it !in existingEditors && it.editorKind == EditorKind.CONSOLE }
                .forEach { if (!it.isDisposed) editorFactory.releaseEditor(it) }
            runManager.removeConfiguration(setting)
            runManager.selectedConfiguration = original
            FileEditorManager.getInstance(project).closeFile(sourceFile)
            vcs.directoryMappings = previousMappings
            EzCrSettingsService.getInstance(project).loadState(EzCrSettingsService.StateBean())
            CoverageHistory.getInstance(project).loadState(CoverageHistory.Data())
            com.intellij.openapi.util.io.FileUtil.delete(root.toFile())
        }
    }

}
