package pub.izumi.ezcr.coverage

import org.jacoco.core.data.ExecutionDataStore
import org.jacoco.core.data.SessionInfoStore
import org.jacoco.core.runtime.RemoteControlReader
import org.jacoco.core.runtime.RemoteControlWriter
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Path

internal data class JacocoSession(val id: String, val port: Int) {
    @Volatile var executionId: Long = 0
    private val closed = java.util.concurrent.atomic.AtomicBoolean()
    @Volatile var scopes: Map<String, Long> = emptyMap()
    val queued = java.util.concurrent.atomic.AtomicBoolean()
    @Volatile private var channel: Channel? = null
    @Volatile var classPaths: List<Path> = emptyList()
    @Volatile var launchTime: Long = 0
    @Volatile var collectSource: ((com.intellij.openapi.vfs.VirtualFile) -> CoverageSource?)? = null

    fun agentArgument(agent: Path): String =
        "-javaagent:$agent=output=tcpserver,address=127.0.0.1,port=$port,sessionid=$id,dumponexit=true"

    private inner class Channel : AutoCloseable {
        val socket = Socket()
        val reader: RemoteControlReader
        val writer: RemoteControlWriter

        init {
            try {
                socket.connect(InetSocketAddress("127.0.0.1", port), 1500)
                socket.soTimeout = 2000
                writer = RemoteControlWriter(socket.getOutputStream())
                reader = RemoteControlReader(socket.getInputStream())
            } catch (e: IOException) {
                socket.close()
                throw e
            }
        }

        fun read(): ExecutionDataStore {
            val sessions = SessionInfoStore()
            val data = ExecutionDataStore()
            reader.setSessionInfoVisitor(sessions)
            reader.setExecutionDataVisitor(data)
            if (!reader.read() || sessions.infos.singleOrNull()?.id != id) throw IOException("Unexpected JaCoCo session")
            return data
        }

        override fun close() = socket.close()
    }

    // Keep a connection open to receive JaCoCo's final snapshot on an orderly JVM shutdown.
    fun sample(): ExecutionDataStore {
        if (closed.get()) throw IOException("Coverage session closed")
        val connection = channel ?: Channel().also { channel = it }
        if (closed.get()) {
            disconnect()
            throw IOException("Coverage session closed")
        }
        try {
            connection.writer.visitDumpCommand(true, false)
            return connection.read()
        } catch (e: IOException) {
            disconnect()
            throw e
        }
    }

    fun lastSample(): ExecutionDataStore? = try { channel?.read() } catch (_: IOException) { null }

    fun close() {
        closed.set(true)
        disconnect()
    }

    private fun disconnect() {
        val current = channel
        channel = null
        try { current?.close() } catch (_: IOException) { }
    }

    /** Independent one-shot connection, for the transport test. */
    internal fun collect(reset: Boolean): ExecutionDataStore = Channel().use { connection ->
        connection.writer.visitDumpCommand(true, false)
        val data = connection.read()
        if (reset) {
            connection.writer.visitDumpCommand(true, true)
            connection.read()
        }
        data
    }
}
