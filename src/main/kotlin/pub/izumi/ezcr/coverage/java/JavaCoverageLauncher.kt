package pub.izumi.ezcr.coverage.java

import com.intellij.execution.CommonJavaRunConfigurationParameters
import com.intellij.execution.DefaultExecutionTarget
import com.intellij.execution.ExecutionTargetManager
import com.intellij.execution.ExecutionListener
import com.intellij.execution.ProgramRunnerUtil
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.application.ApplicationConfiguration
import com.intellij.execution.configurations.JavaParameters
import com.intellij.execution.configurations.RunConfigurationBase
import com.intellij.execution.configurations.RunnerSettings
import com.intellij.execution.Executor
import com.intellij.execution.RunConfigurationExtension
import com.intellij.execution.ExecutionException
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.execution.runners.ProgramRunner
import com.intellij.execution.ui.RunContentDescriptor
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.CompilerModuleExtension
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiManager
import pub.izumi.ezcr.coverage.CoverageLauncher
import pub.izumi.ezcr.coverage.CoverageSource
import pub.izumi.ezcr.coverage.EzCrCoverageService
import pub.izumi.ezcr.coverage.JacocoSession
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.service.EzCrProjectService
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

internal class JavaCoverageLauncher(private val project: Project) : CoverageLauncher {
    private fun selected(): RunnerAndConfigurationSettings? =
        RunManager.getInstance(project).selectedConfiguration?.takeIf { setting ->
            supportsCoverage(setting.configuration) &&
                ExecutionTargetManager.getActiveTarget(project) == DefaultExecutionTarget.INSTANCE
        }

    override fun canLaunch() = selected() != null

    override fun launch() {
        val setting = selected() ?: return
        val service = EzCrCoverageService.getInstance(project)
        if (!service.canLaunch()) return
        val session = newSession() ?: run {
            EzCrProjectService.getInstance(project).notifyInfo(EzCrBundle.msg("coverage.phase.error"))
            return
        }
        if (!service.prepare(session)) return
        try {
            // Launch an unsaved copy. Leave normal Debug and the user's run settings unchanged.
            val temporary = setting.createFactory().create()
            temporary.name = "${setting.name} · ${EzCrBundle.msg("coverage.debug")}"
            val configuration = temporary.configuration as RunConfigurationBase<*>
            configuration.beforeRunTasks = (setting.configuration as RunConfigurationBase<*>).beforeRunTasks
            configuration.putUserData(SESSION_KEY, session)
            val executor = DefaultDebugExecutor.getDebugExecutorInstance()
            val environment = ExecutionEnvironmentBuilder.create(executor, temporary)
                .target(DefaultExecutionTarget.INSTANCE)
                .build()
            ProgramRunnerUtil.executeConfigurationAsync(environment, true, true, object : ProgramRunner.Callback {
                override fun processStarted(descriptor: RunContentDescriptor?) {
                    val handler = descriptor?.processHandler
                    if (handler == null) {
                        service.launchFailed(session)
                        return
                    }
                    handler.addProcessListener(object : ProcessListener {
                        override fun processTerminated(event: ProcessEvent) = service.launchStopped(session)
                    })
                    if (handler.isProcessTerminated) service.launchStopped(session) else service.launchReady(session)
                }

                @Suppress("OVERRIDE_DEPRECATION")
                override fun processNotStarted() = service.launchFailed(session)
                override fun processNotStarted(error: Throwable?) = service.launchFailed(session)
            })
        } catch (e: Exception) {
            LOG.warn("Cannot launch Java Debug with EzCR coverage", e)
            service.launchFailed(session)
        }
    }

    companion object {
        private val LOG = logger<JavaCoverageLauncher>()
        internal fun newSession(): JacocoSession? = try {
            val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
            JacocoSession(UUID.randomUUID().toString(), port)
        } catch (e: java.io.IOException) {
            LOG.warn("Cannot choose a loopback port for JaCoCo", e)
            null
        }

        internal fun supportsCoverage(configuration: com.intellij.execution.configurations.RunConfiguration): Boolean =
        configuration is ApplicationConfiguration ||
            (configuration is RunConfigurationBase<*> && configuration is CommonJavaRunConfigurationParameters &&
                configuration.type.id == "SpringBootApplicationConfigurationType")

        internal val AUTO_KEY = Key.create<JacocoSession>("pub.izumi.ezcr.coverage.automatic")
        internal val SESSION_KEY = Key.create<JacocoSession>("pub.izumi.ezcr.coverage.launch")
    }
}

/** Adds the agent to eligible automatic and explicitly requested Debug launches. */
internal class EzCrJavaRunExtension : RunConfigurationExtension() {
    override fun isApplicableFor(configuration: RunConfigurationBase<*>) =
        configuration.getUserData(JavaCoverageLauncher.SESSION_KEY) != null ||
            configuration.getUserData(JavaCoverageLauncher.AUTO_KEY) != null

    override fun <T : RunConfigurationBase<*>> updateJavaParameters(
        configuration: T, params: JavaParameters, runnerSettings: RunnerSettings?
    ) = Unit

    override fun <T : RunConfigurationBase<*>> updateJavaParameters(
        configuration: T, params: JavaParameters, runnerSettings: RunnerSettings?, executor: Executor
    ) {
        if (executor.id != DefaultDebugExecutor.EXECUTOR_ID) return
        val explicitSession = configuration.getUserData(JavaCoverageLauncher.SESSION_KEY)
        val session = explicitSession ?: configuration.getUserData(JavaCoverageLauncher.AUTO_KEY) ?: return
        val service = EzCrCoverageService.getInstance(configuration.project)
        if (!service.isLaunching(session)) return

        fun skipCoverage(reason: String) {
            if (explicitSession == null) configuration.putUserData(JavaCoverageLauncher.AUTO_KEY, null)
            service.launchFailed(session, reason)
            if (explicitSession != null) throw ExecutionException(EzCrBundle.msg(reason))
        }

        val jdkHome = params.jdk?.homePath?.replace('\\', '/')?.lowercase().orEmpty()
        if (jdkHome.startsWith("//wsl$/") || jdkHome.startsWith("//wsl.localhost/")) {
            return skipCoverage("coverage.error.wsl")
        }
        val installPath = PluginManagerCore.getPlugin(PluginId.getId("pub.izumi.ezcr"))?.pluginPath
        val agent = installPath?.resolve("coverage/jacocoagent.jar")
        if (agent == null || !Files.isRegularFile(agent) || agent.toString().contains('=')) {
            return skipCoverage("coverage.error.agent")
        }
        if (params.vmParametersList.list.any { it.startsWith("-javaagent:") && it.contains("jacoco", ignoreCase = true) }) {
            return skipCoverage("coverage.error.duplicate")
        }
        params.vmParametersList.add(session.agentArgument(agent))
        session.classPaths = params.classPath.pathList.mapNotNull {
            runCatching { Path.of(it).toAbsolutePath().normalize() }.getOrNull()
        }.filter(Files::isDirectory).distinct()
        session.launchTime = System.currentTimeMillis()
        session.collectSource = { sourceFor(configuration.project, it) }
    }

    private fun sourceFor(project: Project, file: VirtualFile): CoverageSource? {
        if (file.extension != "java" || !file.isInLocalFileSystem || file.length > 2 * 1024 * 1024L) return null
        val index = ProjectFileIndex.getInstance(project)
        if (!index.isInSourceContent(file) || index.isInTestSourceContent(file)) return null
        val documentManager = FileDocumentManager.getInstance()
        if (documentManager.getCachedDocument(file)?.let(documentManager::isDocumentUnsaved) == true) return null
        val module = index.getModuleForFile(file) ?: return null
        val output = CompilerModuleExtension.getInstance(module)?.compilerOutputPath ?: return null
        val java = PsiManager.getInstance(project).findFile(file) as? PsiJavaFile ?: return null
        val names = java.classes.mapNotNull { it.name }.toSet()
        if (names.isEmpty()) return null
        return CoverageSource(
            file.name, java.packageName.replace('.', '/'), names,
            output.toNioPath().toAbsolutePath().normalize(),
            file.modificationStamp, file.timeStamp, Files.getLastModifiedTime(file.toNioPath()).toMillis()
        )
    }
}

/** Ordinary IDEA Debug collects automatically for already-open Review projects. */
internal class CoverageExecutionListener : ExecutionListener {
    private val processKey = Key.create<JacocoSession>("pub.izumi.ezcr.coverage.process")

    override fun processStartScheduled(executorId: String, env: ExecutionEnvironment) {
        if (executorId != DefaultDebugExecutor.EXECUTOR_ID || env.executionTarget != DefaultExecutionTarget.INSTANCE) return
        val config = env.runProfile as? RunConfigurationBase<*> ?: return
        if (config.getUserData(JavaCoverageLauncher.SESSION_KEY) != null ||
            !JavaCoverageLauncher.supportsCoverage(config)
        ) return
        val service = EzCrCoverageService.getInstance(env.project)
        if (!service.canLaunch()) return
        val session = JavaCoverageLauncher.newSession() ?: return
        session.executionId = env.executionId
        if (service.prepare(session)) config.putUserData(JavaCoverageLauncher.AUTO_KEY, session)
    }

    override fun processStarted(executorId: String, env: ExecutionEnvironment, handler: ProcessHandler) {
        val config = env.runProfile as? RunConfigurationBase<*> ?: return
        val session = config.getUserData(JavaCoverageLauncher.AUTO_KEY) ?: return
        val service = EzCrCoverageService.getInstance(env.project)
        if (executorId != DefaultDebugExecutor.EXECUTOR_ID ||
            session.executionId != env.executionId || !service.isLaunching(session)
        ) return
        handler.putUserData(processKey, session)
        service.launchReady(session)
        if (handler.isProcessTerminated) service.launchStopped(session)
    }

    override fun processTerminated(executorId: String, env: ExecutionEnvironment, handler: ProcessHandler, exitCode: Int) {
        val session = handler.getUserData(processKey) ?: return
        val config = env.runProfile as? RunConfigurationBase<*>
        if (config?.getUserData(JavaCoverageLauncher.AUTO_KEY) === session) config.putUserData(JavaCoverageLauncher.AUTO_KEY, null)
        EzCrCoverageService.getInstance(env.project).launchStopped(session)
    }

    override fun processNotStarted(executorId: String, env: ExecutionEnvironment, cause: Throwable?) {
        if (executorId != DefaultDebugExecutor.EXECUTOR_ID) return
        val config = env.runProfile as? RunConfigurationBase<*> ?: return
        val session = config.getUserData(JavaCoverageLauncher.AUTO_KEY) ?: return
        val service = EzCrCoverageService.getInstance(env.project)
        if (session.executionId != env.executionId || !service.isLaunching(session)) return
        config.putUserData(JavaCoverageLauncher.AUTO_KEY, null)
        service.launchFailed(session)
    }
}
