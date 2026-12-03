package pub.izumi.ezcr.coverage

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.concurrent.TimeUnit

class JacocoSessionTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun recordsHttpBranchesDuringDebugAndResetsStartupTraffic() {
        val folder = temporary.newFolder().toPath()
        val output = Files.createDirectory(folder.resolve("classes"))
        val source = folder.resolve("OrderServer.java")
        val text = """
            package fixture;
            import com.sun.net.httpserver.HttpServer;
            import java.net.InetSocketAddress;
            public class OrderServer {
                public static void main(String[] args) throws Exception {
                    route("/startup");
                    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                    server.createContext("/", request -> {
                        byte[] body = route(request.getRequestURI().getPath()).getBytes();
                        request.sendResponseHeaders(200, body.length);
                        request.getResponseBody().write(body);
                        request.close();
                        if (request.getRequestURI().getPath().equals("/exit")) System.exit(0);
                    });
                    server.start();
                    System.out.println("HTTP:" + server.getAddress().getPort());
                }
                static String route(String path) {
                    if (path.equals("/startup")) {
                        return "boot";
                    }
                    if (path.equals("/hit")) {
                        return Nested.hit();
                    }
                    return "miss";
                }
                static class Nested {
                    static String hit() { return "hit"; }
                }
            }
        """.trimIndent()
        Files.writeString(source, text)
        val jdk = Path.of(System.getProperty("ezcr.fixture.jdk"))
        val suffix = if (System.getProperty("os.name").startsWith("Windows")) ".exe" else ""
        val compiler = ProcessBuilder(jdk.resolve("bin/javac$suffix").toString(),
            "-g", "-d", output.toString(), source.toString()).redirectErrorStream(true).start()
        val compilerLog = compiler.inputStream.bufferedReader().use { it.readText() }
        assertEquals(compilerLog, 0, compiler.waitFor())
        val launchTime = System.currentTimeMillis()
        val spec = CoverageSource("OrderServer.java", "fixture", setOf("OrderServer"), output, 1, 1,
            Files.getLastModifiedTime(source).toMillis())
        val session = JacocoSession("ezcr-fixture", ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort })
        val javaExecutable = jdk.resolve("bin/java$suffix")
        val log = folder.resolve("debug.log")
        val process = ProcessBuilder(javaExecutable.toString(),
            "-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=127.0.0.1:0",
            session.agentArgument(Path.of(System.getProperty("ezcr.jacoco.agent"))),
            "-cp", output.toString(), "fixture.OrderServer"
        ).redirectErrorStream(true).redirectOutput(log.toFile()).start()
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            var port: Int? = null
            while (process.isAlive && System.nanoTime() < deadline && port == null) {
                port = Files.readAllLines(log).firstOrNull { it.startsWith("HTTP:") }?.substringAfter(':')?.toInt()
                if (port == null) Thread.sleep(25)
            }
            assertNotNull(Files.readString(log), port)
            assertTrue(Files.readString(log).contains("Listening for transport dt_socket"))
            fun index(fragment: String) = text.lines().indexOfFirst { it.contains(fragment) }.also { assertTrue(it >= 0) }
            fun coverage() =
                ChangedLineCoverage.analyze(spec, listOf(output), launchTime, session.collect(false))!!

            assertEquals(CoverageLine.EXECUTED, coverage().state(index("return \"boot\"")))
            assertThrows(IOException::class.java) { session.copy(id = "other-session").collect(reset = true) }
            assertEquals(CoverageLine.EXECUTED, coverage().state(index("return \"boot\"")))
            session.collect(reset = true)
            assertEquals(CoverageLine.MISSED, coverage().state(index("return \"boot\"")))

            val response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI("http://127.0.0.1:$port/hit")).timeout(java.time.Duration.ofSeconds(5)).build(),
                HttpResponse.BodyHandlers.ofString()
            )
            assertEquals("hit", response.body())
            val result = coverage()
            assertEquals(CoverageLine.EXECUTED, result.state(index("return Nested.hit()")))
            assertEquals(CoverageLine.EXECUTED, result.state(index("static String hit()")))
            assertEquals(CoverageLine.MISSED, result.state(index("return \"miss\"")))
            assertEquals(CoverageLine.UNKNOWN, result.state(0))
            assertTrue(process.isAlive)

            // A graceful stop must include requests between the last poll and JVM exit.
            val beforeExit = session.sample()
            assertEquals(CoverageLine.MISSED,
                ChangedLineCoverage.analyze(spec, listOf(output), launchTime, beforeExit)!!.state(index("return \"miss\"")))
            for (path in listOf("/miss", "/exit")) {
                HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI("http://127.0.0.1:$port$path"))
                    .timeout(java.time.Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.discarding())
            }
            assertTrue(process.waitFor(5, TimeUnit.SECONDS))
            val data = session.lastSample()!!
            assertEquals(CoverageLine.EXECUTED,
                ChangedLineCoverage.analyze(spec, listOf(output), launchTime, data)!!.state(index("return \"miss\"")))
            assertNull(ChangedLineCoverage.analyze(spec.copy(diskTimestamp = launchTime + 1000), listOf(output), launchTime, data))
            assertNull(ChangedLineCoverage.analyze(spec, emptyList(), launchTime, data))
            Files.setLastModifiedTime(output.resolve("fixture/OrderServer.class"), FileTime.fromMillis(launchTime + 1000))
            assertNull(ChangedLineCoverage.analyze(spec, listOf(output), launchTime, data))
        } finally {
            session.close()
            process.destroyForcibly()
            process.waitFor(5, TimeUnit.SECONDS)
        }
    }
}
